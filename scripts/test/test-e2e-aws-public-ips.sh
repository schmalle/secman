#!/usr/bin/env bash
#
# E2E: AWS public IP register, import over REST, MCP and shell, and scan targets (docs/AWS_PUBLIC_IPS.md).
#
#   ./scripts/test/run-isolated-e2e.sh -- ./scripts/test/test-e2e-aws-public-ips.sh
#
# Made-up accounts and addresses only. Probe results are posted to the direct-run endpoint;
# nothing is contacted or scanned.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
source "$SCRIPT_DIR/lib/isolated-target.sh"
secman_test_require_isolated || exit 2
source "$SCRIPT_DIR/lib/mcp-rpc.sh"

WORK="$(mktemp -d "${TMPDIR:-/tmp}/secman-awsip-e2e.XXXXXXXX")"
trap 'mcp_rpc_cleanup; find "$WORK" -delete 2>/dev/null || true' EXIT
mcp_rpc_init "$BASE_URL"

TAG="awsip$(openssl rand -hex 4)"
PASSWORD="$(openssl rand -hex 16)"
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
register() { sql "SELECT $2 FROM aws_public_ip r JOIN asset a ON a.id=r.asset_id WHERE r.ip='$1' ${3:-}"; }

# Returns the JWT from the auth cookie, to be used as a bearer token.
login() { # login <username> <password> -> token
    curl -sS -o /dev/null -c "$WORK/cookie" -H 'Content-Type: application/json' -X POST "$BASE_URL/api/auth/login" \
        --data "$(jq -nc --arg u "$1" --arg p "$2" '{username:$u,password:$p}')"
    awk '$6 == "secman_auth" {print $7}' "$WORK/cookie"
    : > "$WORK/cookie"
}
# One REST call; the token travels on stdin, never on the command line.
api() { # api <token> <method> <path> [json] -> STATUS, $WORK/body
    local data=()
    [[ -z "${4:-}" ]] || data=(-H 'Content-Type: application/json' --data "$4")
    STATUS="$(printf 'Authorization: Bearer %s' "$1" | curl -sS --max-time 90 -o "$WORK/body" -w '%{http_code}' \
        -H @- -X "$2" "$BASE_URL$3" ${data[@]+"${data[@]}"})"
}
# upload <token> <file> [query] -> STATUS, $WORK/body
upload() {
    STATUS="$(printf 'Authorization: Bearer %s' "$1" | curl -sS --max-time 120 -o "$WORK/body" -w '%{http_code}' \
        -H @- -F "csvFile=@$2;type=text/csv" "$BASE_URL/api/aws-public-ips/import${3:+?$3}")"
}
apply() { upload "$ADMIN" "$1" "dryRun=false${2:+&$2}"; }
# A synthetic user for the role checks.
create_user() { # create_user <username> <role...> -> id
    local name="$1"; shift
    api "$ADMIN" POST /api/users "$(jq -nc --arg u "$name" --arg p "$PASSWORD" \
        '{username:$u,email:"\($u)@e2e.test",password:$p,roles:$ARGS.positional}' --args "$@")"
    jq -er '.id' "$WORK/body"
}
# A server as an operator would create it, before any import.
create_asset() { # create_asset <name> <ip> -> id
    api "$ADMIN" POST /api/assets "$(jq -nc --arg n "$1" --arg ip "$2" '{name:$n,type:"SERVER",owner:"e2e",ip:$ip}')"
    jq -er '.id // .asset.id' "$WORK/body"
}
stamp() { jq -nr --argjson ago "$1" 'now - $ago | floor | strftime("%Y-%m-%d-%H:%M:%S")'; }
# csv <name> <row...> -> path of a file with the four columns
csv() {
    local file="$WORK/$1.csv"; shift
    { echo 'Timestamp;Account ID;Elastic IP;Account Owner'; printf '%s\n' "$@"; } > "$file"
    echo "$file"
}
targets() { api "$ADMIN" GET "/api/integrations/v1/scan-targets?size=100&$1"; }

ADMIN="$(login "$SECMAN_ADMIN_NAME" "$SECMAN_ADMIN_PASS")"
[[ -n "$ADMIN" ]] || { echo "Admin login failed" >&2; exit 1; }
PLAIN="$TAG-plain"; VULN="$TAG-vuln"
create_user "$PLAIN" USER >/dev/null
VULN_ID="$(create_user "$VULN" USER VULN)"
PLAIN_TOKEN="$(login "$PLAIN" "$PASSWORD")"
VULN_TOKEN="$(login "$VULN" "$PASSWORD")"

# Made-up accounts; C has 11 digits on purpose.
ACC_A="$(printf '9%011d' $((RANDOM * RANDOM)))"; ACC_B="$(printf '8%011d' $((RANDOM * RANDOM)))"
ACC_C="$(printf '7%010d' $((RANDOM * RANDOM)))"; ACC_D="$(printf '6%011d' $((RANDOM * RANDOM)))"
ACC_E="$(printf '5%011d' $((RANDOM * RANDOM)))"; ACC_F="$(printf '4%011d' $((RANDOM * RANDOM)))"
ACC_G="$(printf '3%011d' $((RANDOM * RANDOM)))"
NET="5.$((RANDOM % 200 + 20)).$((RANDOM % 250 + 1))"
V6_IN="2A00:5678:0:0:0:0:0:$(printf '%X' $((RANDOM % 60000 + 10)))"
V6="2a00:5678::$(printf '%s' "${V6_IN##*:}" | tr 'A-F' 'a-f')"
ONE="$NET.1"; NAT="$NET.2"; OTHER="$NET.30"; MOVER="$NET.40"; DISPUTED="$NET.50"
OWNER_MAIL="$TAG-owner@e2e.test"
OWNER_IN="$(printf '%s' "$OWNER_MAIL" | tr 'a-z' 'A-Z')"
B_LIST="$(for i in $(seq 10 24); do printf '%s.%s|' "$NET" "$i"; done)"

# ONE is adopted by its import; MOVER also belongs to an unrelated server.
ADOPTED="$(create_asset "$ONE" "$ONE")"
SERVER="$(create_asset "$TAG-server.example.test" "$MOVER")"

T_OLD="$(stamp 18000)"; T1="$(stamp 10800)"
FIRST="$(csv first \
    "$T1;$ACC_A;$ONE|$NAT (NAT Gateway)|$V6_IN;$OWNER_IN" \
    "$T1;$ACC_B;$B_LIST;$OWNER_MAIL" \
    "$T1;$ACC_C;$OTHER|10.0.0.1;Not found" \
    "$T1;$ACC_D;$MOVER;$OWNER_MAIL")"

echo "== Preview and apply over REST"
upload "$ADMIN" "$FIRST"
check "the default is a preview" body_has '.dryRun == true and .applied == false and .blocked == false'
check "preview counts" body_has '.counts.created == 20 and .counts.rejected == 1 and .counts.notScannable == 1 and .counts.warnings >= 2'
check "the private address is an error with its line" body_has 'any(.issues[]; .level == "ERROR" and .line == 4)'
check "a preview writes nothing" is "$(sql 'SELECT COUNT(*) FROM aws_public_ip')" 0
apply "$FIRST"
check "apply writes" body_has '.applied == true and .counts.created == 20'
check "one register row per address" is "$(sql 'SELECT COUNT(*) FROM aws_public_ip')" 20
check "the existing asset named like the address is adopted" is "$(register "$ONE" r.asset_id)" "$ADOPTED"
check "the IPv6 address is canonical" is "$(register "$V6" "a.uri")" "https://[$V6]/"
check "a new asset is an external Public IP" is "$(register "$NAT" "CONCAT(a.type,'/',a.network_zone,'/',a.uri)")" "Public IP/EXTERNAL/https://$NAT/"
check "an import is not an observation" is "$(sql "SELECT COUNT(*) FROM aws_public_ip r JOIN asset a ON a.id=r.asset_id WHERE a.last_seen IS NOT NULL OR a.verified_observed_at IS NOT NULL")" 0
check "the short account id is padded" is "$(register "$OTHER" r.account_id)" "0$ACC_C"
check "the owner is stored lower-case" is "$(register "$NAT" a.owner)" "$OWNER_MAIL"
check "a placeholder owner" is "$(register "$OTHER" a.owner)" CLI-IMPORT
check "the NAT gateway is not scannable" is "$(register "$NAT" r.scannable)" 0
apply "$FIRST"
check "the same file again changes nothing" body_has '.counts.created == 0 and .counts.updated == 0 and .counts.unchanged == 20 and .changesTotal == 0'

echo "== Register"
api "$ADMIN" GET "/api/aws-public-ips?size=100"
check "counts" body_has '.counts == {"active":20,"scannable":19,"notScannable":1,"retired":0}'
check "timestamps are ISO-8601 text" body_has '.content[0].firstImportedAt | test("^[0-9]{4}-[0-9]{2}-[0-9]{2}T")'
check "the other server with the address is linked" body_has --arg ip "$MOVER" --argjson id "$SERVER" \
    'any(.content[]; .ip == $ip and .serverAssetId == $id)'
check "unobserved assets are reported as not current" body_has --arg ip "$MOVER" \
    'all(.content[]; .assetCurrent == false) and any(.content[]; .ip == $ip and .serverCurrent == false)'
api "$ADMIN" GET "/api/aws-public-ips?scannable=false"
check "scannable filter" body_has --arg ip "$NAT" '.totalElements == 1 and .content[0].ip == $ip'
api "$ADMIN" GET "/api/aws-public-ips?accountId=$ACC_B&size=10&page=1"
check "account filter and paging" body_has '.totalElements == 15 and .totalPages == 2 and (.content | length) == 5'
api "$ADMIN" GET "/api/aws-public-ips?size=101"
check "the page size is bounded" is "$STATUS" 400
api "$ADMIN" GET /api/assets
check "an imported address is not in the current inventory" body_has --arg n "$NAT" 'all(.[]; .name != $n)'

echo "== Scan targets"
targets "mode=pqc"
check "PQC includes the addresses, without the NAT gateway" body_has --arg nat "https://$NAT/" \
    '([.content[] | select(.kind == "AWS_IP")] | length) == 19 and all(.content[]; .url != $nat)'
targets "mode=pqc&awsIps=only&includeUnscannable=true"
check "only the addresses, NAT included" body_has '(.content | length) == 20 and all(.content[]; .kind == "AWS_IP")'
check "the counts follow the filters" body_has '([.counts[]] | add) == 20'
targets "mode=pqc&awsIps=exclude"
check "excluded on request" body_has 'all(.content[]; .kind == "WEB")'
targets "mode=security"
check "other modes leave them out" body_has 'all(.content[]; .kind == "WEB")'
targets "mode=security&awsIps=include"
check "other modes include them on request" body_has '([.content[] | select(.kind == "AWS_IP")] | length) == 19'
targets "mode=pqc&awsIps=bogus"
check "an unknown awsIps value is rejected" is "$STATUS" 400

# probe <assetId> <url> -> posts one made-up PQC result
probe() {
    local at
    at="$(jq -nr 'now - 60 | floor | todate')"
    api "$ADMIN" POST /api/integrations/v1/direct-runs "$(jq -nc --argjson id "$1" --arg url "$2" --arg at "$at" \
        --arg key "$TAG-$(openssl rand -hex 8)" \
        '{mode:"pqc",assetId:$id,targetUrl:$url,runKey:"secman-e2e:\($key)",status:"SUCCESS",completeCoverage:false,
          startedAt:$at,completedAt:$at,findings:[],pqc:{endpoint:"\($url | rtrimstr("/")):443/",status:"PQ_PREFERRED"}}')"
}
probe "$ADOPTED" "https://$ONE/"
check "a probe result for an address is accepted" is "$STATUS" 200
api "$ADMIN" GET "/api/aws-public-ips?search=$ONE&accountId=$ACC_A"
check "the register shows the verdict" body_has --arg ip "$ONE" 'any(.content[]; .ip == $ip and .pqcVerdict == "READY" and .scanState == "OK")'

echo "== Retire and reactivate"
SECOND="$(csv second "$(stamp 7200);$ACC_A;$NAT (NAT Gateway)|$V6;$OWNER_MAIL")"
upload "$ADMIN" "$SECOND"
check "preview shows the retirement" body_has '.counts.retired == 1 and .applied == false'
check "and retires nothing" is "$(register "$ONE" 'r.retired_at IS NULL')" 1
apply "$SECOND"
check "apply retires the missing address" body_has '.applied == true and .counts.retired == 1'
check "the asset is renamed and leaves the external zone" is "$(register "$ONE" "CONCAT(a.name,'/',a.network_zone)")" "$ONE (retired $ACC_A)/UNKNOWN"
check "its PQC observation is gone" is "$(sql "SELECT COUNT(*) FROM pqc_observation WHERE asset_id=$ADOPTED")" 0
check "its run stays" is "$(sql "SELECT COUNT(*) FROM integration_run r JOIN integration_subject s ON s.id=r.subject_id WHERE s.asset_id=$ADOPTED")" 1
targets "mode=pqc&awsIps=only&includeUnscannable=true"
check "a retired address is never a target" body_has --argjson id "$ADOPTED" 'all(.content[]; .assetId != $id)'
probe "$ADOPTED" "https://$ONE/"
check "a run for a retired address gives 409" is "$STATUS" 409
api "$ADMIN" GET "/api/aws-public-ips?state=RETIRED"
check "the retired list" body_has --arg ip "$ONE" '.totalElements == 1 and .content[0].ip == $ip and .content[0].retiredAt != null'
apply "$(csv older "$T_OLD;$ACC_A;;$OWNER_MAIL")"
check "an older file is skipped" body_has '.counts.skippedOlder == 1 and .counts.retired == 0'
apply "$(csv third "$(stamp 3600);$ACC_A;$ONE|$NAT (NAT Gateway)|$V6;$OWNER_MAIL")"
check "a listed address is reactivated" body_has '.counts.reactivated == 1'
check "with its name and zone" is "$(register "$ONE" "CONCAT(a.name,'/',a.network_zone)")" "$ONE/EXTERNAL"

echo "== Brake"
PARTIAL="$(csv partial "$(stamp 3000);$ACC_B;$NET.10|$NET.11;$OWNER_MAIL")"
upload "$ADMIN" "$PARTIAL"
check "a preview reports the brake" body_has '.blocked == true and .counts.retired == 13 and (.blockReason | length) > 0'
apply "$PARTIAL"
check "a blocked apply writes nothing" body_has '.applied == false and .blocked == true'
check "all addresses stay active" is "$(sql "SELECT COUNT(*) FROM aws_public_ip WHERE account_id='$ACC_B' AND retired_at IS NULL")" 15
apply "$PARTIAL" allowMassRetire=true
check "allowMassRetire applies it" body_has '.applied == true and .counts.retired == 13'

echo "== Move and conflict"
apply "$(csv move "$(stamp 2400);$ACC_E;$MOVER;$OWNER_MAIL")"
check "the newer account takes the address" body_has --arg old "$ACC_D" '.counts.moved == 1 and .changes[0].previousAccountId == $old'
check "one active row, on the new account" is "$(sql "SELECT account_id FROM aws_public_ip WHERE ip='$MOVER' AND retired_at IS NULL")" "$ACC_E"
T_SAME="$(stamp 1800)"
apply "$(csv conflict "$T_SAME;$ACC_F;$DISPUTED;$OWNER_MAIL" "$T_SAME;$ACC_G;$DISPUTED;$OWNER_MAIL")"
check "equal timestamps are a conflict" body_has '.counts.conflicts == 1 and .counts.created == 0'
check "and nothing is stored for it" is "$(sql "SELECT COUNT(*) FROM aws_public_ip WHERE ip='$DISPUTED'")" 0

echo "== File checks and export"
printf 'Timestamp;Account ID;Elastic IP\n' > "$WORK/columns.csv"
: > "$WORK/empty.csv"
cp "$FIRST" "$WORK/list.txt"
for file in columns.csv empty.csv list.txt; do
    apply "$WORK/$file"
    check "$file is rejected with 400" is "$STATUS" 400
done
STATUS="$(printf 'Authorization: Bearer %s' "$ADMIN" | curl -sS -o "$WORK/export.xlsx" -w '%{http_code}' -H @- "$BASE_URL/api/aws-public-ips/export?state=ALL")"
check "the export is a valid xlsx" unzip -tq "$WORK/export.xlsx"
unzip -p "$WORK/export.xlsx" 'xl/*.xml' > "$WORK/sheet.xml" 2>/dev/null || true
check "the export has no formula cells" bash -c '! grep -q "<f>" "$1"' _ "$WORK/sheet.xml"

echo "== Shell script"
SHELL_FILE="$(csv shell "$(stamp 1200);$ACC_F;$NET.60;$OWNER_MAIL")"
# script_exit <args...> -> exit code of the import script
script_exit() { local rc=0; "$REPO_ROOT/scripts/import-aws-public-ips.sh" "$@" >"$WORK/body" 2>&1 || rc=$?; echo "$rc"; }
STATUS=script
check "the script previews" is "$(script_exit "$SHELL_FILE")" 0
check "a script preview writes nothing" is "$(sql "SELECT COUNT(*) FROM aws_public_ip WHERE ip='$NET.60'")" 0
check "the script applies" is "$(script_exit --apply "$SHELL_FILE")" 0
check "and the address is registered" is "$(sql "SELECT COUNT(*) FROM aws_public_ip WHERE ip='$NET.60'")" 1
check "a rejected row gives exit 3" is "$(script_exit "$(csv bad "$(stamp 900);$ACC_F;10.0.0.9;$OWNER_MAIL")")" 3

echo "== MCP"
MCP_FILE="$(csv mcp "$(stamp 600);$ACC_G;$NET.70;$OWNER_MAIL")"
# mcp <tool> <args> -> $WORK/body
mcp() {
    local out rc=0
    STATUS=MCP
    out="$(mcp_tool_as "$SECMAN_ADMIN_EMAIL" "$1" "$2" 2>"$WORK/body")" || rc=$?
    (( rc != 0 )) || printf '%s' "$out" > "$WORK/body"
    return $rc
}
check "MCP import previews by default" mcp import_aws_public_ips "$(jq -nc --rawfile csv "$MCP_FILE" '{csv:$csv}')"
check "as a dry run" body_has '.dryRun == true and .applied == false and .counts.created == 1'
check "MCP import with confirm" mcp import_aws_public_ips "$(jq -nc --rawfile csv "$MCP_FILE" '{csv:$csv,confirm:true}')"
check "applies" body_has '.applied == true'
check "MCP list" mcp list_aws_public_ips "{\"accountId\":\"$ACC_G\"}"
check "lists the address with text timestamps" body_has --arg ip "$NET.70" \
    '.content[0].ip == $ip and (.content[0].lastImportedAt | type) == "string"'
check "MCP scan targets" mcp list_scan_targets '{"mode":"pqc","awsIps":"only","size":100}'
check "carry the kind" body_has '(.content | length) > 0 and all(.content[]; .kind == "AWS_IP")'
check "the audit log has no file content" is "$(sql "SELECT COUNT(*) FROM mcp_audit_logs WHERE context_data LIKE '%;$ACC_G;%'")" 0

echo "== Access control"
for path in /api/aws-public-ips /api/aws-public-ips/export; do
    api "$PLAIN_TOKEN" GET "$path"
    check "plain user gets 403 on $path" is "$STATUS" 403
done
for token in "$PLAIN_TOKEN" "$VULN_TOKEN"; do
    upload "$token" "$FIRST"
    check "a non-admin cannot import" is "$STATUS" 403
done
api "$VULN_TOKEN" GET /api/aws-public-ips
check "VULN without a grant sees no address" body_has '.totalElements == 0 and .counts.active == 0'
api "$ADMIN" POST /api/workgroups "$(jq -nc --arg n "$TAG-group" '{name:$n}')"
GROUP="$(jq -er '.id' "$WORK/body")"
api "$ADMIN" POST "/api/workgroups/$GROUP/users" "{\"userIds\":[$VULN_ID]}"
api "$ADMIN" POST "/api/workgroups/$GROUP/assets" "{\"assetIds\":[$ADOPTED]}"
api "$VULN_TOKEN" GET /api/aws-public-ips
check "VULN sees only its own address" body_has --arg ip "$ONE" '.totalElements == 1 and .content[0].ip == $ip'
api "$ADMIN" POST /api/mcp/admin/api-keys "$(jq -nc --arg n "$TAG-vuln" --argjson id "$VULN_ID" \
    '{name:$n,delegationEnabled:true,allowedDelegationDomains:"@e2e.test",allowedDelegateUserIds:[$id],
      permissions:["ASSETS_READ","ASSETS_WRITE"]}')"
VULN_KEY="$(jq -er '.apiKey' "$WORK/body")"
vuln_tool() { (SECMAN_MCP_KEY="$VULN_KEY"; mcp_tool_as "$VULN@e2e.test" "$1" "$2") >"$WORK/body" 2>&1; }
check "the VULN delegate can list over MCP" vuln_tool list_aws_public_ips '{}'
REFUSED="$(jq -nc --rawfile csv "$FIRST" '{csv:$csv,confirm:true}')"
if vuln_tool import_aws_public_ips "$REFUSED"; then check "the MCP import is refused for VULN" false
else check "the MCP import is refused for VULN" true; fi

echo
echo "AWS public IP E2E: $PASSED passed, $FAILED failed"
[[ "$FAILED" -eq 0 ]]
