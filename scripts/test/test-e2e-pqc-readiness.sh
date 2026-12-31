#!/usr/bin/env bash
#
# E2E: post-quantum readiness per asset, server import and owner mail (docs/PQC_READINESS.md).
#
#   ./scripts/test/run-isolated-e2e.sh -- ./scripts/test/test-e2e-pqc-readiness.sh
#
# Synthetic hosts only: the probe results are posted to the direct-run endpoint, nothing is scanned.
# Mail goes to the runner's loopback sink, which discards bodies, so delivery is checked through
# the API response and notification_log.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
source "$SCRIPT_DIR/lib/isolated-target.sh"
secman_test_require_isolated || exit 2
source "$SCRIPT_DIR/lib/mcp-rpc.sh"

WORK="$(mktemp -d "${TMPDIR:-/tmp}/secman-pqc-e2e.XXXXXXXX")"
trap 'mcp_rpc_cleanup; rm -rf "$WORK"' EXIT
mcp_rpc_init "$BASE_URL"

TAG="pqc$(openssl rand -hex 4)"
PASSWORD="$(openssl rand -hex 16)"
BASE_EPOCH=$(($(date -u +%s) - 3600))
TICK=0
PASSED=0
FAILED=0

# Counts one assertion and keeps going, so a run reports every failure.
check() { # check <description> <command...>
    local what="$1"; shift
    if "$@" >/dev/null 2>&1; then PASSED=$((PASSED + 1)); echo "  PASS  $what"
    else FAILED=$((FAILED + 1)); echo "  FAIL  $what (HTTP ${STATUS:-?}: $(head -c 400 "$WORK/body" 2>/dev/null))"; fi
}
is() { [[ "$1" == "$2" ]]; }
body_has() { jq -e "$@" "$WORK/body"; }
sql() { MYSQL_PWD="$DB_PASS" mariadb --batch --skip-column-names -h 127.0.0.1 -u "$DB_USER" "$DB_NAME" -e "$1"; }

# Returns the JWT from the auth cookie, to be used as a bearer token.
login() { # login <username> <password> -> token
    curl -sS -o /dev/null -c "$WORK/cookie" -H 'Content-Type: application/json' -X POST "$BASE_URL/api/auth/login" \
        --data "$(jq -nc --arg u "$1" --arg p "$2" '{username:$u,password:$p}')"
    awk '$6 == "secman_auth" {print $7}' "$WORK/cookie"
    rm -f "$WORK/cookie"
}
# One REST call; the token travels on stdin, never on the command line.
api() { # api <token> <method> <path> [json] -> STATUS, $WORK/body
    local data=()
    [[ -z "${4:-}" ]] || data=(-H 'Content-Type: application/json' --data "$4")
    STATUS="$(printf 'Authorization: Bearer %s' "$1" | curl -sS --max-time 90 -o "$WORK/body" -w '%{http_code}' \
        -H @- -X "$2" "$BASE_URL$3" ${data[@]+"${data[@]}"})"
}

# import <host> <port> <pqc status> [jq filter applied to the request]
import() {
    local at run
    TICK=$((TICK + 1))
    at="$(jq -nr --argjson t $((BASE_EPOCH + TICK)) '$t | todate')"
    run="$(jq -nc --arg host "$1" --arg port "$2" --arg status "$3" --arg at "$at" --arg key "$TAG-$TICK" \
        '{mode:"pqc", targetUrl:"https://\($host)/", runKey:"secman-web-check-direct-v1:\($key)", status:"SUCCESS",
          completeCoverage:false, startedAt:$at, completedAt:$at, findings:[],
          pqc:{endpoint:"https://\($host):\($port)/", status:$status}}' | jq -c "${4:-.}")"
    api "$ADMIN" POST /api/integrations/v1/direct-runs "$run"
    [[ "$STATUS" == 200 ]] || { check "import $1:$2 $3" false; return 0; }
}
with_owner() { jq -nc --arg o "$1" '$o' | sed 's/^/.owner=/'; }
asset_id() { sql "SELECT id FROM asset WHERE name='$1'"; }
owner_of() { sql "SELECT owner FROM asset WHERE name='$1'"; }
stored() { sql "SELECT $3 FROM pqc_observation p JOIN asset a ON a.id=p.asset_id WHERE a.name='$1' AND p.port=$2"; }
mail_rows() { sql "SELECT COUNT(*) FROM notification_log WHERE notification_type='PQC_STATUS' ${1:-}"; }
send() { api "$ADMIN" POST /api/pqc/notifications/send "$1"; }

# A synthetic user on the disposable schema, needed for owner resolution and RBAC.
create_user() { # create_user <username> <role...> -> id
    local name="$1"; shift
    api "$ADMIN" POST /api/users "$(jq -nc --arg u "$name" --arg p "$PASSWORD" \
        '{username:$u,email:"\($u)@e2e.test",password:$p,roles:$ARGS.positional}' --args "$@")"
    jq -er '.id' "$WORK/body"
}

ADMIN="$(login "$SECMAN_ADMIN_NAME" "$SECMAN_ADMIN_PASS")"
[[ -n "$ADMIN" ]] || { echo "Admin login failed" >&2; exit 1; }

OWNER="$TAG-owner"; OWNER_MAIL="$OWNER@e2e.test"
PLAIN="$TAG-plain"; VULN="$TAG-vuln"
create_user "$OWNER" USER >/dev/null
create_user "$PLAIN" USER >/dev/null
VULN_ID="$(create_user "$VULN" USER VULN)"
PLAIN_TOKEN="$(login "$PLAIN" "$PASSWORD")"
VULN_TOKEN="$(login "$VULN" "$PASSWORD")"

NOTREADY="$TAG-a.example.test"; PARTLY="$TAG-b.example.test"; UNKNOWN="$TAG-c.example.test"
READY="$TAG-d.example.test"; NOBODY="$TAG-e.example.test"; CLOUD="$TAG-f.example.test"

echo "== Import and owner rules"
import "$NOTREADY" 443 CLASSICAL_ONLY "$(with_owner "$OWNER_MAIL")"
check "admin import with owner creates the asset" body_has '.assetCreated == true'
import "$NOTREADY" 443 CLASSICAL_ONLY "$(with_owner "other@e2e.test")"
check "second import does not overwrite a set owner" is "$(owner_of "$NOTREADY")" "$OWNER_MAIL"
import "$PARTLY" 443 PQ_SUPPORTED
check "asset without owner gets CLI-IMPORT" is "$(owner_of "$PARTLY")" CLI-IMPORT
import "$PARTLY" 443 PQ_SUPPORTED "$(with_owner "$OWNER_MAIL")"
check "placeholder owner is replaced later" is "$(owner_of "$PARTLY")" "$OWNER_MAIL"
import "$UNKNOWN" 443 INCONCLUSIVE "$(with_owner '=HYPERLINK(1)')"
import "$READY" 443 PQ_PREFERRED "$(with_owner "$OWNER_MAIL")"
import "$NOBODY" 443 NO_TLS13
import "$CLOUD" 443 CLASSICAL_ONLY "$(with_owner "$OWNER_MAIL") | .awsAccountNumber=\"999999999999\""
# Worst endpoint wins: each of these assets also has better endpoints.
import "$NOTREADY" 8443 PQ_PREFERRED
import "$PARTLY" 8443 PQ_PREFERRED
import "$PARTLY" 9443 INCONCLUSIVE

api "$ADMIN" GET /api/assets
check "imported servers are in the asset list with their owner (D1)" body_has --arg n "$NOTREADY" --arg o "$OWNER_MAIL" \
    'any(.[]; .name == $n and .owner == $o)'
check "a ready server is in the asset list too (D1)" body_has --arg n "$READY" 'any(.[]; .name == $n)'

echo "== Verdicts"
api "$ADMIN" GET "/api/pqc/assets?size=100"
for pair in "$NOTREADY:NOT_READY" "$PARTLY:PARTIAL" "$UNKNOWN:UNKNOWN" "$READY:READY" "$NOBODY:NOT_READY"; do
    check "verdict ${pair#*:} for ${pair%%:*}" body_has --arg n "${pair%%:*}" --arg v "${pair#*:}" \
        'any(.content[]; .assetName == $n and .verdict == $v)'
done
check "endpoint counts of the partly ready asset" body_has --arg n "$PARTLY" \
    'any(.content[]; .assetName == $n and .endpointCount == 3 and .affectedEndpointCount == 1)'
check "rows are ordered worst first" body_has '[.content[].verdict] == ["NOT_READY","NOT_READY","NOT_READY","PARTIAL","UNKNOWN","READY"]'
api "$ADMIN" GET "/api/pqc/assets?verdict=PARTIAL"
check "verdict filter" body_has --arg n "$PARTLY" '.totalElements == 1 and .content[0].assetName == $n'
api "$ADMIN" GET "/api/pqc/assets?size=2&page=1"
check "paging" body_has '.totalElements == 6 and .totalPages == 3 and (.content | length) == 2'
for query in size=0 size=101 page=-1 verdict=BOGUS; do
    api "$ADMIN" GET "/api/pqc/assets?$query"
    check "$query is rejected with 400" is "$STATUS" 400
done
api "$ADMIN" GET /api/pqc/summary
check "summary.assetsByVerdict" body_has '.assetsByVerdict == {"NOT_READY":3,"PARTIAL":1,"UNKNOWN":1,"READY":1}'

echo "== Certificates and inconclusive probes"
import "$READY" 443 PQ_PREFERRED '.mode="security" | .pqc += {certificateKey:"RSA-2048",certificateSignature:"sha256WithRSAEncryption",certificateQuantumVulnerable:true}'
import "$READY" 443 PQ_PREFERRED
check "a run without certificate fields keeps them (D3)" is "$(stored "$READY" 443 "CONCAT(certificate_key,'/',certificate_quantum_vulnerable)")" "RSA-2048/1"
import "$NOTREADY" 443 INCONCLUSIVE
check "INCONCLUSIVE keeps the known status (D4)" is "$(stored "$NOTREADY" 443 status)" CLASSICAL_ONLY
import "$NOTREADY" 443 INCONCLUSIVE '.status="PARTIAL"'
check "a PARTIAL inconclusive run keeps the known status (D4)" is "$(stored "$NOTREADY" 443 status)" CLASSICAL_ONLY

echo "== Resolution"
FINDING="WEB-TLS-PQC-KEX-MISSING:https://$NOTREADY/"
state() { sql "SELECT CONCAT(state, '/', IF(vulnerability_id IS NULL, 'none', 'open')) FROM integration_finding WHERE external_id='$FINDING'"; }
import "$NOTREADY" 443 CLASSICAL_ONLY ".completeCoverage=true | .findings=[{externalId:\"$FINDING\",severity:\"MEDIUM\",title:\"TLS key exchange is not post-quantum ready\"}]"
check "the finding is open" is "$(state)" OPEN/open
import "$NOTREADY" 443 PQ_PREFERRED '.completeCoverage=true'
check "a complete ready result resolves the finding (D2)" is "$(state)" RESOLVED/none
import "$NOTREADY" 443 CLASSICAL_ONLY
check "the regression run is accepted" is "$STATUS" 200
sleep 3 # the chat dispatcher is asynchronous
check "the after-commit listener published the chat event" grep -q "PQC degradation notification published: assetId=$(asset_id "$NOTREADY")" "$BACKEND_LOG"
check "the backend log has no listener or request error" bash -c '! grep -E "Unhandled exception|Session/EntityManager is closed|PQC degradation notification failed|Failed to dispatch chat" "$BACKEND_LOG"'

echo "== Export"
STATUS="$(printf 'Authorization: Bearer %s' "$ADMIN" | curl -sS -o "$WORK/export.xlsx" -w '%{http_code}' -H @- "$BASE_URL/api/pqc/assets/export")"
check "export is a valid xlsx" unzip -tq "$WORK/export.xlsx"
unzip -p "$WORK/export.xlsx" 'xl/*.xml' > "$WORK/sheet.xml" 2>/dev/null || true
check "export has a header and all six assets" is "$(grep -o '<row ' "$WORK/sheet.xml" | wc -l | tr -d ' ')" 7
check "formula-like owner is neutralised" grep -Eq "(&apos;|&#39;|')=HYPERLINK" "$WORK/sheet.xml"
check "export has no formula cells" bash -c "! grep -q '<f>' '$WORK/sheet.xml'"

echo "== Access control"
for path in /api/pqc/summary /api/pqc/assets /api/pqc/observations /api/pqc/assets/export; do
    api "$PLAIN_TOKEN" GET "$path"
    check "plain user gets 403 on $path" is "$STATUS" 403
done
api "$VULN_TOKEN" POST /api/pqc/notifications/send '{}'
check "VULN gets 403 on send" is "$STATUS" 403
api "$ADMIN" POST /api/workgroups "$(jq -nc --arg n "$TAG-group" '{name:$n}')"
GROUP="$(jq -er '.id' "$WORK/body")"
api "$ADMIN" POST "/api/workgroups/$GROUP/users" "{\"userIds\":[$VULN_ID]}"
api "$ADMIN" POST "/api/workgroups/$GROUP/assets" "{\"assetIds\":[$(asset_id "$PARTLY")]}"
api "$VULN_TOKEN" GET "/api/pqc/assets?size=100"
check "VULN sees only its own asset" body_has --arg n "$PARTLY" '[.content[].assetName] == [$n]'

echo "== Owner mail"
send "{\"onlyEmail\":\"$OWNER_MAIL\"}"
check "preview lists one recipient with several assets" body_has '.dryRun == true and .recipientsResolved == 1 and .recipients[0].assetCount == 3 and .emailsSent == 0'
check "an asset without recipient is listed as unmapped" body_has --arg n "$NOBODY" '.unmappedAssets | index($n) != null'
check "preview writes no log row" is "$(mail_rows)" 0
# Due: PARTLY, NOTREADY (regressed again above) and CLOUD, whose account maps to nobody.
send '{}'
check "an empty body is a dry run" body_has '.dryRun == true and .emailsSent == 0'
send "{\"dryRun\":false,\"onlyEmail\":\"$OWNER_MAIL\"}"
check "a run sends one mail to the owner" body_has --arg a "$OWNER_MAIL" \
    '.status == "SUCCESS" and .emailsSent == 1 and .emailsFailed == 0 and .recipients[0].email == $a'
SENT="$(jq -r '.recipients[0].assetCount // 0' "$WORK/body")"
check "the mail covers not ready, partly ready and account-fallback assets" is "$SENT" 3
check "notification_log has one SENT row per asset" is "$(mail_rows "AND status='SENT' AND owner_email='$OWNER_MAIL'")" 3
send "{\"dryRun\":false,\"onlyEmail\":\"$OWNER_MAIL\"}"
check "a repeat sends nothing" body_has '.emailsSent == 0 and .recipientsResolved == 0'
send "{\"dryRun\":false,\"onlyEmail\":\"$OWNER_MAIL\",\"force\":true}"
check "force sends again" body_has '.emailsSent == 1'
sql "UPDATE pqc_observation SET observed_at = UTC_TIMESTAMP(6) - INTERVAL 90 DAY WHERE asset_id=$(asset_id "$PARTLY") AND port=443"
send "{\"onlyEmail\":\"$OWNER_MAIL\",\"force\":true}"
check "a stale bad endpoint causes no mail although other endpoints are fresh" body_has '.recipients[0].assetCount == 2'

echo "== MCP"
api "$ADMIN" POST /api/mcp/admin/api-keys "$(jq -nc --arg n "$TAG-vuln" --argjson id "$VULN_ID" \
    '{name:$n,delegationEnabled:true,allowedDelegationDomains:"@e2e.test",allowedDelegateUserIds:[$id],
      permissions:["INTEGRATIONS_READ"]}')"
VULN_KEY="$(jq -er '.apiKey' "$WORK/body")"
if OUT="$(mcp_tool_as "$SECMAN_ADMIN_EMAIL" list_pqc_assets '{"size":100}' 2>"$WORK/body")"; then printf '%s' "$OUT" > "$WORK/body"; fi
check "list_pqc_assets returns all assets" body_has '.totalElements == 6 and (.content[0].lastObservedAt | type) == "string"'
if OUT="$(mcp_tool_as "$SECMAN_ADMIN_EMAIL" list_pqc_assets '{"verdict":"UNKNOWN"}' 2>"$WORK/body")"; then printf '%s' "$OUT" > "$WORK/body"; fi
check "list_pqc_assets with a verdict filter" body_has --arg n "$UNKNOWN" '[.content[].assetName] == [$n]'
if OUT="$(SECMAN_MCP_KEY="$VULN_KEY"; mcp_tool_as "$VULN@e2e.test" list_pqc_assets '{}' 2>"$WORK/body")"; then printf '%s' "$OUT" > "$WORK/body"; fi
check "list_pqc_assets keeps the delegated user's scope" body_has --arg n "$PARTLY" '[.content[].assetName] == [$n]'

echo
echo "PQC readiness E2E: $PASSED passed, $FAILED failed"
[[ "$FAILED" -eq 0 ]]
