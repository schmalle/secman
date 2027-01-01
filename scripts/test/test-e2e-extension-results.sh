#!/usr/bin/env bash
#
# E2E: complete extension results, recurring checks and MCP parity
# (docs/superpowers/specs/2027-01-01-extension-results-design.md).
#
#   ./scripts/test/run-isolated-e2e.sh -- ./scripts/test/test-e2e-extension-results.sh
#
# Synthetic data only. The real clients talk to the isolated backend through a loopback TLS proxy
# with a throwaway certificate; neither client is changed. secman_source trusts it through
# SSL_CERT_FILE, secman_web_check through a stand-in truststore module. The keychain is not touched.
#
# Exit codes: 0 all passed, 1 a check failed, 2 not in the isolated runner, 4 passed but parts NOT RUN.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
source "$SCRIPT_DIR/lib/isolated-target.sh"
secman_test_require_isolated || exit 2
source "$SCRIPT_DIR/lib/mcp-rpc.sh"

WORK="$(mktemp -d "${TMPDIR:-/tmp}/secman-extension-e2e.XXXXXXXX")"
PIDS=()
cleanup() {
    (( ${#PIDS[@]} == 0 )) || kill "${PIDS[@]}" 2>/dev/null || true
    mcp_rpc_cleanup
    find "$WORK" -delete 2>/dev/null || true
}
trap cleanup EXIT
mcp_rpc_init "$BASE_URL"

TAG="ext$(openssl rand -hex 4)"
PASSWORD="$(openssl rand -hex 16)"
PASSED=0
FAILED=0
NOT_RUN=()
PNG='iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=='

check() { # check <description> <command...>
    local what="$1"; shift
    if "$@" >/dev/null 2>&1; then PASSED=$((PASSED + 1)); echo "  PASS  $what"
    else FAILED=$((FAILED + 1)); echo "  FAIL  $what (HTTP ${STATUS:-?}: $(head -c 400 "$WORK/body" 2>/dev/null))"; fi
}
not_run() { NOT_RUN+=("$1"); echo "  NOT RUN  $1"; }
is() { [[ "$1" == "$2" ]]; }
is_not() { [[ "$1" != "$2" ]]; }
body_has() { jq -e "$@" "$WORK/body"; }
sql() { MYSQL_PWD="$DB_PASS" mariadb --batch --skip-column-names -h 127.0.0.1 -u "$DB_USER" "$DB_NAME" -e "$1"; }
login() { # login <username> <password> -> token
    curl -sS -o /dev/null -c "$WORK/cookie" -H 'Content-Type: application/json' -X POST "$BASE_URL/api/auth/login" \
        --data "$(jq -nc --arg u "$1" --arg p "$2" '{username:$u,password:$p}')"
    awk '$6 == "secman_auth" {print $7}' "$WORK/cookie"
    : > "$WORK/cookie"
}
api() { # api <token> <method> <path> [json] -> STATUS, $WORK/body
    local data=()
    [[ -z "${4:-}" ]] || data=(-H 'Content-Type: application/json' --data "$4")
    STATUS="$(printf 'Authorization: Bearer %s' "$1" | curl -sS --max-time 90 -o "$WORK/body" -w '%{http_code}' \
        -H @- -X "$2" "$BASE_URL$3" ${data[@]+"${data[@]}"})"
}
create_user() { # create_user <username> <role...> -> id
    local name="$1"; shift
    api "$ADMIN" POST /api/users "$(jq -nc --arg u "$name" --arg p "$PASSWORD" \
        '{username:$u,email:"\($u)@e2e.test",password:$p,roles:$ARGS.positional}' --args "$@")"
    jq -er '.id' "$WORK/body"
}
create_asset() { # create_asset <name> <url> -> id
    api "$ADMIN" POST /api/assets "$(jq -nc --arg n "$1" --arg u "$2" '{name:$n,type:"SERVER",owner:"e2e",uri:$u}')"
    jq -er '.id // .asset.id' "$WORK/body"
}
# run_body <mode> <url> <status> [jq filter] -> direct-run request
run_body() {
    local now
    now="$(jq -nr 'now - 60 | floor | todate')"
    jq -nc --arg mode "$1" --arg url "$2" --arg status "$3" --arg at "$now" --arg key "$TAG-$(openssl rand -hex 8)" \
        '{mode:$mode,targetUrl:$url,runKey:"secman-e2e:\($key)",status:$status,completeCoverage:false,
          startedAt:$at,completedAt:$at,findings:[]}' | jq -c "${4:-.}"
}
direct() { api "$ADMIN" POST /api/integrations/v1/direct-runs "$(run_body "$@")"; }
finding() { jq -nc --arg id "$1" '[{externalId:$id,severity:"LOW",title:"Synthetic finding",
    ruleId:"E2E-RULE",cwe:"CWE-79",owasp:"A03",validation:"CONFIRMED",suppressed:false,detectedBy:["e2e"]}]'; }

ADMIN="$(login "$SECMAN_ADMIN_NAME" "$SECMAN_ADMIN_PASS")"
[[ -n "$ADMIN" ]] || { echo "Admin login failed" >&2; exit 1; }
PLAIN="$TAG-plain"; VULN="$TAG-vuln"
create_user "$PLAIN" USER >/dev/null
VULN_ID="$(create_user "$VULN" USER VULN)"
PLAIN_TOKEN="$(login "$PLAIN" "$PASSWORD")"
VULN_TOKEN="$(login "$VULN" "$PASSWORD")"

# ---- real web checker (first, so that it sees no other synthetic asset except the excluded ones)
real_web_check() {
    local web="$REPO_ROOT/extensions/secman_web_check" port asset
    [[ -x "$web/scripts/scan-recurring.sh" ]] || { not_run "web checker: repository not checked out"; return 0; }
    command -v uv >/dev/null || { not_run "web checker: uv is not installed"; return 0; }
    # The client trusts the system store, which on macOS ignores SSL_CERT_FILE. This stand-in for its
    # truststore import trusts only the throwaway CA; names and chains are still verified.
    mkdir -p "$WORK/trust"
    cat > "$WORK/trust/truststore.py" <<'PY'
import os, ssl
def SSLContext(protocol):
    context = ssl.SSLContext(protocol)
    context.load_verify_locations(os.environ["SSL_CERT_FILE"])
    return context
PY
    port="$PROXY_PORT"
    asset="$(create_asset "$TAG-local.example.test" "https://localhost:$port/")"
    printf '*.example.test\n' > "$WORK/exclude"
    : > "$WORK/pass.env"
    # Stands in for pass-cli: the credentials are already in the environment.
    printf '#!/usr/bin/env bash\nwhile [[ $# -gt 0 && $1 != -- ]]; do shift; done\nshift\nexec "$@"\n' > "$WORK/pass-stub"
    chmod 700 "$WORK/pass-stub"
    web_scan() {
        env SECMAN_URL="https://localhost:$port" SECMAN_USERNAME="$SECMAN_ADMIN_NAME" \
            SECMAN_PASSWORD="$SECMAN_ADMIN_PASS" SSL_CERT_FILE="$CA" PYTHONPATH="$WORK/trust" NO_PROXY=localhost,127.0.0.1 \
            SECMAN_PASS_CLI="$WORK/pass-stub" SECMAN_WEB_CHECK_LOCK="$WORK/lock" \
            SECMAN_WEB_CHECK_OUTBOX="$WORK/web-outbox" \
            "$web/scripts/scan-recurring.sh" --env-file "$WORK/pass.env" --exclude-hosts-file "$WORK/exclude" \
            --output-dir "$WORK/web-out" "$@"
    }
    state_of() { api "$ADMIN" GET "/api/integrations/v1/scan-targets?mode=pqc&size=100"; jq -r --argjson id "$asset" '.content[] | select(.assetId==$id) | .state' "$WORK/body"; }
    check "web checker runs without --allow-private-targets" web_scan
    check "a refused private address is uploaded as SKIPPED" is "$(state_of)" SKIPPED
    # Loopback is refused even with --allow-private-targets, so a conclusive probe needs a live scan.
    sleep 1.1
    check "web checker runs with --allow-private-targets" web_scan -- --allow-private-targets
    check "loopback stays refused with --allow-private-targets" is "$(state_of)" SKIPPED
    check "both recurring runs reached SecMan" is "$(sql "SELECT COUNT(*) FROM integration_run r JOIN integration_subject s ON s.id=r.subject_id WHERE s.asset_id=$asset")" 2
}

# ---- loopback TLS proxy in front of the isolated backend
start_proxy() {
    if [[ -n "${E2E_TLS_CERT:-}" ]]; then
        CERT="$E2E_TLS_CERT"; KEY="${E2E_TLS_KEY:?E2E_TLS_KEY is required with E2E_TLS_CERT}"; CA="${E2E_TLS_CA:-$CERT}"
    else
        CERT="$WORK/leaf.pem"; KEY="$WORK/leaf.key"; CA="$WORK/ca.pem"
        openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj '/CN=secman-e2e-ca' -keyout "$WORK/ca.key" -out "$CA" \
            -addext 'basicConstraints=critical,CA:TRUE' -addext 'keyUsage=critical,keyCertSign' 2>/dev/null
        openssl req -newkey rsa:2048 -nodes -subj '/CN=localhost' -keyout "$KEY" -out "$WORK/leaf.csr" 2>/dev/null
        printf 'subjectAltName=DNS:localhost,IP:127.0.0.1\nextendedKeyUsage=serverAuth\nauthorityKeyIdentifier=keyid\n' > "$WORK/leaf.ext"
        openssl x509 -req -days 1 -in "$WORK/leaf.csr" -CA "$CA" -CAkey "$WORK/ca.key" -CAcreateserial \
            -extfile "$WORK/leaf.ext" -out "$CERT" 2>/dev/null
    fi
    cat > "$WORK/proxy.py" <<'PY'
import http.client, http.server, ssl, sys
cert, key, port_file = sys.argv[1:4]
class Proxy(http.server.BaseHTTPRequestHandler):
    def forward(self):
        body = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        upstream = http.client.HTTPConnection("127.0.0.1", 18080, timeout=60)
        headers = {k: v for k, v in self.headers.items() if k.lower() not in ("host", "connection")}
        upstream.request(self.command, self.path, body, headers)
        answer = upstream.getresponse()
        data = answer.read()
        self.send_response(answer.status)
        for name, value in answer.getheaders():
            if name.lower() not in ("connection", "transfer-encoding", "content-length"):
                self.send_header(name, value)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)
    do_GET = do_POST = do_PUT = do_DELETE = do_HEAD = forward
    def log_message(self, *args):
        pass
server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Proxy)
context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
context.load_cert_chain(cert, key)
server.socket = context.wrap_socket(server.socket, server_side=True)
with open(port_file, "w") as out:
    out.write(str(server.server_address[1]))
server.serve_forever()
PY
    python3 -I "$WORK/proxy.py" "$CERT" "$KEY" "$WORK/port" &
    PIDS+=("$!")
    for _ in $(seq 50); do [[ -s "$WORK/port" ]] && break; sleep 0.1; done
    PROXY_PORT="$(cat "$WORK/port")"
}

echo "== Real web checker"
start_proxy
real_web_check

echo "== Scan-target states"
NEVER="$(create_asset "$TAG-never.example.test" "https://$TAG-never.example.test/?q=secret")"
OK="$(create_asset "$TAG-ok.example.test" "https://$TAG-ok.example.test/")"
FAIL_ID="$(create_asset "$TAG-fail.example.test" "https://$TAG-fail.example.test/")"
SKIP="$(create_asset "$TAG-skip.example.test" "https://$TAG-skip.example.test/")"
HTTP="$(create_asset "$TAG-http.example.test" "http://$TAG-http.example.test/")"
LATE="$(create_asset "$TAG-late.example.test" "https://$TAG-late.example.test/")"
pqc_run() { # pqc_run <assetId> <host> <run status>
    direct pqc "https://$2/" "$3" ".assetId=$1 | .pqc={endpoint:\"https://$2:443/\",status:\"CLASSICAL_ONLY\"}"
}
pqc_run "$OK" "$TAG-ok.example.test" SUCCESS
check "direct run by assetId" body_has --argjson id "$OK" '.assetId == $id and .assetCreated == false'
direct pqc "https://$TAG-fail.example.test/" FAILED ".assetId=$FAIL_ID"
direct pqc "https://$TAG-skip.example.test/" SKIPPED ".assetId=$SKIP"
pqc_run "$HTTP" "$TAG-http.example.test" SUCCESS
pqc_run "$LATE" "$TAG-late.example.test" SUCCESS
sql "UPDATE integration_subject SET last_scan_at = UTC_TIMESTAMP(6) - INTERVAL 30 DAY, last_successful_scan_at = UTC_TIMESTAMP(6) - INTERVAL 30 DAY WHERE asset_id=$LATE"
api "$ADMIN" GET "/api/integrations/v1/scan-targets?mode=pqc&size=100"
for pair in "$NEVER:NEVER" "$OK:OK" "$FAIL_ID:FAILING" "$SKIP:SKIPPED" "$HTTP:OK" "$LATE:OVERDUE"; do
    check "scan target ${pair%%:*} is ${pair#*:}" body_has --argjson id "${pair%%:*}" --arg s "${pair#*:}" \
        'any(.content[]; .assetId == $id and .state == $s)'
done
check "state counts are returned" body_has '.counts | has("NEVER") and has("SKIPPED")'
check "query text is stripped from target URLs" body_has 'all(.content[]; .url | contains("?") | not)'

direct pqc "https://$TAG-ok.example.test/" SUCCESS ".assetId=999999999"
check "a foreign assetId gives 404" is "$STATUS" 404
direct pqc "https://$TAG-ok.example.test/" SUCCESS ".assetId=$NEVER"
check "a mismatched assetId gives 400" is "$STATUS" 400
api "$VULN_TOKEN" POST /api/integrations/v1/direct-runs "$(run_body pqc "https://$TAG-ok.example.test/" SUCCESS ".assetId=$OK")"
check "VULN cannot write to an asset outside its scope" is "$STATUS" 404

echo "== Two URLs on one asset"
A="https://$TAG-ok.example.test/a"; B="https://$TAG-ok.example.test/b"
direct security "$A" SUCCESS ".assetId=$OK | .completeCoverage=true | .findings=$(finding "E2E-A:$TAG") | .screenshots=[{fileName:\"a.png\",contentType:\"image/png\",base64:\"$PNG\"}] | .diagnostics={errors:[\"synthetic error\"]}"
RUN_A="$(jq -r '.runId' "$WORK/body")"; SUBJECT_A="$(jq -r '.subjectId' "$WORK/body")"
direct security "$B" SUCCESS ".assetId=$OK | .completeCoverage=true | .findings=$(finding "E2E-B:$TAG")"
SUBJECT_B="$(jq -r '.subjectId' "$WORK/body")"
check "each URL has its own subject" is_not "$SUBJECT_A" "$SUBJECT_B"
sleep 1.1 # a snapshot must be newer than the previous one of its URL
direct security "$A" SUCCESS ".assetId=$OK | .completeCoverage=true"
check "a clean run resolves its own URL" is "$(sql "SELECT state FROM integration_finding WHERE external_id='E2E-A:$TAG'")" RESOLVED
check "and leaves the other URL open" is "$(sql "SELECT state FROM integration_finding WHERE external_id='E2E-B:$TAG'")" OPEN
api "$ADMIN" GET "/api/integrations/v1/findings?assetId=$OK&cwe=CWE-79&ruleId=E2E-RULE&validation=CONFIRMED&includeHistorical=true"
check "finding filters" body_has '.totalElements >= 1'
for filter in cwe=CWE-80 ruleId=E2E-OTHER validation=CANDIDATE suppressed=true; do
    api "$ADMIN" GET "/api/integrations/v1/findings?assetId=$OK&includeHistorical=true&$filter"
    check "finding filter $filter matches nothing" body_has '.totalElements == 0'
done
api "$ADMIN" GET "/api/integrations/v1/runs/$RUN_A"
check "run detail has diagnostics and a screenshot" body_has '.diagnostics.errors[0] == "synthetic error" and (.screenshots | length) == 1'
SHOT="$(jq -r '.screenshots[0].id // 0' "$WORK/body")"
api "$ADMIN" GET "/api/integrations/v1/runs/$RUN_A/screenshots/$SHOT"
check "screenshot download" is "$STATUS" 200
direct security "$A" SUCCESS ".assetId=$OK | .findings=$(finding "x:PDP-EMAIL")"
check "a personal-data finding is rejected with 400" is "$STATUS" 400

echo "== Real source checker"
REPO_URL="https://github.example.com/example-org/$TAG"
real_source() {
    local source="$REPO_ROOT/extensions/secman_source" python
    python="$source/.venv/bin/python"; [[ -x "$python" ]] || python="$(command -v python3)"
    [[ -f "$source/src/secman/integration.py" ]] || { not_run "source checker: repository not checked out"; return 0; }
    jq -nc --arg r "example-org/$TAG" '
        def f($p;$rule): {fingerprint:$p,title:"Synthetic",description:"Synthetic",severity:"high",
            validation:{state:"confirmed"},file:"src/zz_pii_location.py",line:1,rule_id:$rule,cwe:"CWE-89",
            owasp:"A03",scanners:["e2e"],suppression:null};
        (now - 60 | floor | todate) as $at |
        {schema_version:"2.0",findings:[f("e2e1";"E2E-SQL"), (f("e2e2";"PDP-EMAIL") | .severity="info")],
         scan:{status:"COMPLETE",started_at:$at,finished_at:$at,git:{revision:("a"*40)},
           source:{type:"github",repository:$r,repository_id:42,host:"github.example.com",default_branch:"main"},
           personal_data:{potential_processing:true,traces:1,tables:["zz_synthetic_customers"],
             categories:{"contact":["src/zz_pii_location.py"]},special_categories:false,
             lifecycle_evidence:false,data_in_repository:false}}}' > "$WORK/report.json"
    check "secman_source uploads a saved report with --direct" env PYTHONPATH="$source/src" PYTHONDONTWRITEBYTECODE=1 \
        SECMAN_URL="https://localhost:$PROXY_PORT" SECMAN_USERNAME="$SECMAN_ADMIN_NAME" SECMAN_PASSWORD="$SECMAN_ADMIN_PASS" \
        SSL_CERT_FILE="$CA" NO_PROXY=localhost,127.0.0.1 SECMAN_SOURCE_OUTBOX="$WORK/source-outbox" \
        "$python" -m secman.integration upload --direct --report "$WORK/report.json"
}
# SECMAN_TOKEN would override the synthetic login of the clients.
unset SECMAN_TOKEN
real_source
SOURCE_ASSET="$(sql "SELECT id FROM asset WHERE uri='$REPO_URL'")"
if [[ -z "$SOURCE_ASSET" ]]; then
    # Without the client the REST path still has to be covered.
    direct source "$REPO_URL" SUCCESS ".personalData={potentialProcessing:true,traces:1,tableCount:1,categories:{\"contact\":1}}"
    SOURCE_ASSET="$(jq -r '.assetId' "$WORK/body")"
fi
check "the source run created a REPOSITORY asset" is "$(sql "SELECT type FROM asset WHERE id=$SOURCE_ASSET")" REPOSITORY
api "$ADMIN" GET "/api/integrations/v1/privacy-summaries?assetId=$SOURCE_ASSET&category=contact"
check "personal-data summary is stored" body_has '.content[0].potentialProcessing == true and .content[0].tableCount == 1'
check "summary has no table name or file path" bash -c '! grep -Eq "zz_synthetic_customers|zz_pii_location" "$1"' _ "$WORK/body"
check "no table name in any stored run" is "$(sql "SELECT COUNT(*) FROM integration_run WHERE CONCAT_WS('',metadata_json,diagnostics_json) LIKE '%zz_synthetic_customers%'")" 0
check "no PDP finding is stored" is "$(sql "SELECT COUNT(*) FROM integration_finding WHERE rule_id LIKE 'PDP-%'")" 0
direct source "$REPO_URL" SUCCESS ".completeCoverage=true"
check "source runs cannot claim complete coverage" is_not "$STATUS" 200

echo "== Trend and roles"
api "$ADMIN" GET "/api/pqc/trend?weeks=4"
check "trend has one point per week" body_has '.weeks | length == 4'
api "$ADMIN" GET "/api/pqc/trend?weeks=105"
check "trend weeks are bounded" is "$STATUS" 400
for path in /api/integrations/v1/scan-targets /api/integrations/v1/privacy-summaries /api/pqc/trend; do
    api "$PLAIN_TOKEN" GET "$path"
    check "plain user gets 403 on $path" is "$STATUS" 403
done
api "$PLAIN_TOKEN" POST /api/integrations/v1/direct-runs "$(run_body pqc "https://$TAG-ok.example.test/" SUCCESS)"
check "plain user cannot submit a direct run" is "$STATUS" 403

echo "== MCP"
mcp() { # mcp <tool> <args> -> $WORK/body, status of the call
    local out rc=0
    STATUS=MCP
    out="$(mcp_tool_as "$SECMAN_ADMIN_EMAIL" "$1" "$2" 2>"$WORK/body")" || rc=$?
    (( rc != 0 )) || printf '%s' "$out" > "$WORK/body"
    return $rc
}
tool() { check "MCP $1" mcp "$1" "$2"; }
tool get_integration_capabilities '{}'
check "capabilities report contract version 2" body_has '.contractVersion == 2'
tool list_integration_scanners '{}'
tool get_integration_subject "{\"id\":$SUBJECT_A}"
tool list_scan_targets '{"mode":"pqc"}'
tool get_pqc_summary '{}'
tool list_pqc_observations "{\"assetId\":$OK}"
tool get_pqc_trend '{"weeks":4}'
tool list_privacy_summaries '{}'
tool get_integration_run_screenshot "{\"runId\":$RUN_A,\"screenshotId\":$SHOT}"
api "$ADMIN" POST /api/integrations/v1/direct-runs "$(run_body security "$B" SUCCESS ".assetId=$OK | .findings=$(finding "E2E-C:$TAG" | jq -c ".[0].attachments=[{fileName:\"c.png\",contentType:\"image/png\",base64:\"$PNG\"}]")")"
FINDING_ID="$(sql "SELECT id FROM integration_finding WHERE external_id='E2E-C:$TAG'")"
ATTACHMENT_ID="$(sql "SELECT id FROM integration_attachment WHERE finding_id=$FINDING_ID")"
tool get_integration_finding_attachment "{\"findingId\":$FINDING_ID,\"attachmentId\":$ATTACHMENT_ID}"
tool get_integration_binding_target "{\"assetId\":$NEVER}"
tool create_integration_scanner "{\"name\":\"$TAG-scanner\",\"source\":\"WEB_SECURITY\",\"serviceUserId\":$VULN_ID}"
SCANNER="$(sql "SELECT id FROM integration_scanner WHERE name='$TAG-scanner'")"
tool update_integration_scanner "{\"id\":${SCANNER:-0},\"name\":\"$TAG-scanner\",\"source\":\"WEB_SECURITY\",\"serviceUserId\":$VULN_ID,\"staleAfterHours\":48}"
tool bind_integration_subject "{\"scannerId\":${SCANNER:-0},\"assetId\":$NEVER}"
tool submit_direct_integration_run "$(run_body pqc "https://$TAG-ok.example.test/" SUCCESS ".assetId=$OK")"
# refused <email> <expected error> <tool> <args>: the call must fail with exactly that error
refused() {
    STATUS=MCP
    ! mcp_tool_as "$1" "$3" "$4" >"$WORK/body" 2>&1 && grep -qxF -- "$2" "$WORK/body"
}
SOURCE_SUBJECT="$(sql "SELECT id FROM integration_subject WHERE asset_id=$SOURCE_ASSET LIMIT 1")"
check "the source asset has a subject" is_not "$SOURCE_SUBJECT" ""
PRIVACY="$(sql "SELECT CONCAT('{\"scannerId\":',scanner_id,',\"subjectId\":',id,',\"confirm\":false,\"recipients\":[\"privacy@example.com\"],\"inventory\":{\"traces\":1}}') FROM integration_subject WHERE id=${SOURCE_SUBJECT:-0}")"
check "privacy mail without confirm is refused" refused "$SECMAN_ADMIN_EMAIL" \
    "This tool sends mail; repeat the call with confirm: true" send_integration_privacy_notification "$PRIVACY"
tool send_pqc_owner_notifications '{}'
check "owner mail without confirm is a dry run" body_has '.dryRun == true and .emailsSent == 0'

CHAMPION="$TAG-champion"
CHAMPION_ID="$(create_user "$CHAMPION" USER SECCHAMPION)"
api "$ADMIN" POST /api/mcp/admin/api-keys "$(jq -nc --arg n "$TAG-delegates" --argjson vuln "$VULN_ID" --argjson champion "$CHAMPION_ID" \
    '{name:$n,delegationEnabled:true,allowedDelegationDomains:"@e2e.test",allowedDelegateUserIds:[$vuln,$champion],
      permissions:["INTEGRATIONS_READ","INTEGRATIONS_WRITE","NOTIFICATIONS_SEND"]}')"
DELEGATE_KEY="$(jq -er '.apiKey' "$WORK/body")"
# The positive controls show that each delegate and the key work, so a refusal below is about rights.
allowed() { (SECMAN_MCP_KEY="$DELEGATE_KEY"; mcp_tool_as "$1@e2e.test" list_integration_scanners '{}'); }
denied() { # denied <username> <expected error> <tool> <args>
    (SECMAN_MCP_KEY="$DELEGATE_KEY"; refused "$1@e2e.test" "$2" "$3" "$4")
}
ROLE_ERROR="Insufficient role to use this tool"
check "the VULN delegate can read over MCP" allowed "$VULN"
check "the SECCHAMPION delegate can read over MCP" allowed "$CHAMPION"
check "SECCHAMPION cannot send owner mail over MCP" denied "$CHAMPION" "$ROLE_ERROR" send_pqc_owner_notifications '{}'
check "VULN cannot create a scanner over MCP" denied "$VULN" "$ROLE_ERROR" create_integration_scanner \
    "{\"name\":\"$TAG-x\",\"source\":\"WEB_SECURITY\",\"serviceUserId\":$VULN_ID}"
check "VULN cannot read a foreign subject over MCP" denied "$VULN" "Integration resource not found" \
    get_integration_subject "{\"id\":$SUBJECT_A}"

echo
(( ${#NOT_RUN[@]} == 0 )) || printf 'NOT RUN  %s\n' "${NOT_RUN[@]}"
echo "Extension results E2E: $PASSED passed, $FAILED failed, ${#NOT_RUN[@]} not run"
[[ "$FAILED" -eq 0 ]] || exit 1
(( ${#NOT_RUN[@]} == 0 )) || exit 4
