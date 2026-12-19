#!/usr/bin/env bash
# Every GitHub MCP tool over real MCP/JSON-RPC: once as a user who is allowed to call it, once as one who is
# not (RBAC), write tools against disposable fixtures, then cleanup. submit_github_dependabot_snapshot is
# checked for its guard only (its happy path needs a registered collector and is covered by
# test-e2e-github-collector.sh); creating a connection and setting secrets have no MCP tool by design.
#
# NOT RUN HERE: written where pass-cli, MariaDB and the isolated runner do not exist, so it has only been
# syntax-checked (bash -n, shellcheck when present). Expect small fixes on its first real run.
#
# The tools that talk to GitHub (test, import, discovery) use the fake GitHub of github-api-stub.py, which
# needs the same two-step set-up as test-e2e-github-dependabot.sh (certificate, trust store, allowed hosts,
# port 443); read the header of that script. Short form:
#
#   ./scripts/test/test-e2e-mcp-github-dependabot.sh --prepare
#   SECMAN_GITHUB_ALLOWED_API_HOSTS=localhost SECMAN_GITHUB_PRIVATE_API_HOSTS=localhost \
#   JAVA_TOOL_OPTIONS="-Djavax.net.ssl.trustStore=<dir>/truststore.p12 -Djavax.net.ssl.trustStorePassword=changeit" \
#     ./scripts/test/run-isolated-e2e.sh -- ./scripts/test/test-e2e-mcp-github-dependabot.sh --stub-dir <dir>
#
# The script creates its own MCP key (delegation limited to its four fixture users) with the permissions
# VULNERABILITIES_READ, INTEGRATIONS_READ, INTEGRATIONS_WRITE and NOTIFICATIONS_SEND.
#
# Options: --prepare [DIR], --stub-dir DIR, --stub-port N (default 443), --verbose.
# Exit codes: 0 all assertions passed, 1 setup/runtime error, 2 usage or not isolated, 3 assertion failed.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/../.." && pwd)"
STUB_DIR="$ROOT_DIR/.e2e-logs/github-stub"
STUB_PORT=443
PREPARE=false
VERBOSE=false
while (( $# > 0 )); do
    case "$1" in
        --help|-h) sed -n '2,24p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 0 ;;
        --prepare) PREPARE=true; if [[ "${2:-}" != "" && "${2:0:1}" != "-" ]]; then STUB_DIR="$2"; shift; fi ;;
        --stub-dir) STUB_DIR="${2:?--stub-dir needs a directory}"; shift ;;
        --stub-port) STUB_PORT="${2:?--stub-port needs a number}"; shift ;;
        --verbose|-v) VERBOSE=true ;;
        *) echo "Unknown option: $1" >&2; exit 2 ;;
    esac
    shift
done
[[ "$STUB_PORT" =~ ^[0-9]+$ ]] || { echo "--stub-port must be a number" >&2; exit 2; }

# shellcheck source=lib/github-stub.sh
source "$SCRIPT_DIR/lib/github-stub.sh"
if [[ "$PREPARE" == true ]]; then github_stub_prepare "$STUB_DIR" "$STUB_PORT" "$(basename "${BASH_SOURCE[0]}")"; exit $?; fi

for tool in curl jq openssl python3; do
    command -v "$tool" >/dev/null || { echo "Required command not found: $tool" >&2; exit 1; }
done
BASE_URL="${SECMAN_E2E_BACKEND_URL:-}"
# shellcheck source=lib/isolated-target.sh
source "$SCRIPT_DIR/lib/isolated-target.sh"
# shellcheck source=lib/mcp-rpc.sh
source "$SCRIPT_DIR/lib/mcp-rpc.sh"
secman_test_require_isolated || exit 2
: "${SECMAN_E2E_ADMIN_NAME:?not set by the isolated runner}" "${SECMAN_E2E_ADMIN_PASS:?not set by the isolated runner}"
github_stub_require "$STUB_DIR" || exit 2

TAG="$(openssl rand -hex 4)"
WORK="$(umask 077 && mktemp -d)"
COOKIES="$WORK/cookies"
PASSWORD="$(openssl rand -hex 12)Aa1!"          # generated per run, never printed
ADMIN="gh-admin-$TAG@example.test"; VULN="gh-vuln-$TAG@example.test"
CHAMP="gh-champ-$TAG@example.test"; PLAIN="gh-plain-$TAG@example.test"
USER_IDS=() CONNECTION_ID="" SPARE_CONNECTION_ID="" EMAIL_CONFIG_ID="" LINK_ID="" EXCEPTION_ID="" MAPPING_ID=""
FAILURES=0; PASSES=0

pass() { PASSES=$((PASSES + 1)); echo "ok   - $1"; }
fail() { FAILURES=$((FAILURES + 1)); echo "FAIL - $1" >&2; }
expect_eq() { if [[ "$2" == "$3" ]]; then pass "$1"; else fail "$1 (expected '$3', got '$2')"; fi; }

API_STATUS=""; API_BODY=""
# Admin REST call: api METHOD PATH [json]. Call it directly, never inside $(...).
api() {
    local out; out="$(mktemp -p "$WORK")"
    local args=(-sS -o "$out" -w '%{http_code}' -b "$COOKIES" -X "$1" "$BASE_URL$2")
    [[ -n "${3:-}" ]] && args+=(-H 'Content-Type: application/json' --data "$3")
    API_STATUS="$(curl "${args[@]}")"; API_BODY="$(cat "$out")"; rm -f "$out"
}

# EXIT trap: removes the fixtures the tools did not remove, stops the stub, turns assertion failures into exit 3.
teardown() {
    local rc=$?
    trap - EXIT
    set +e
    [[ -n "$LINK_ID" ]] && api DELETE "/api/github/identity-links/$LINK_ID"
    [[ -n "$EXCEPTION_ID" ]] && api DELETE "/api/github/repo-alert-exceptions/$EXCEPTION_ID"
    [[ -n "$MAPPING_ID" ]] && api DELETE "/api/github/owner-email-mappings/$MAPPING_ID"
    for id in "$CONNECTION_ID" "$SPARE_CONNECTION_ID"; do [[ -n "$id" ]] && api DELETE "/api/github-config/$id"; done
    for id in "${USER_IDS[@]:-}"; do [[ -n "$id" ]] && api DELETE "/api/users/$id"; done
    [[ -n "$EMAIL_CONFIG_ID" ]] && api DELETE "/api/email-config/$EMAIL_CONFIG_ID"
    [[ -n "$STUB_PID" ]] && kill "$STUB_PID" 2>/dev/null
    rm -rf "$WORK"; mcp_rpc_cleanup
    if (( FAILURES > 0 )); then echo "$FAILURES assertion(s) failed, $PASSES passed" >&2; exit 3; fi
    (( rc == 0 )) && echo "all $PASSES assertions passed"
    exit "$rc"
}
trap teardown EXIT

OUT=""
# allowed USER TOOL ARGS: the call must succeed; the payload is left in OUT.
allowed() {
    if OUT="$(mcp_tool_as "$1" "$2" "$3" 2>"$WORK/err")"; then pass "$2 as ${1%%-*}"; else fail "$2 as ${1%%-*}: $(head -c 200 "$WORK/err")"; OUT="{}"; fi
}
# denied USER TOOL ARGS: the call must fail with a role or permission message and no data.
denied() {
    if OUT="$(mcp_tool_as "$1" "$2" "$3" 2>"$WORK/err")"; then fail "$2 as ${1%%-*} was NOT refused"; return; fi
    if grep -Eqi 'role|permission|forbidden|required|not allowed' "$WORK/err"; then pass "$2 refused for ${1%%-*}"; else fail "$2 refused for ${1%%-*} with an unclear message: $(head -c 200 "$WORK/err")"; fi
}
j() { jq -nc "$@"; }

# ---- setup -----------------------------------------------------------------------------------------------
status="$(curl -sS -o /dev/null -w '%{http_code}' -c "$COOKIES" -H 'Content-Type: application/json' \
    -X POST "$BASE_URL/api/auth/login" \
    --data "$(j --arg u "$SECMAN_E2E_ADMIN_NAME" --arg p "$SECMAN_E2E_ADMIN_PASS" '{username:$u,password:$p}')")"
[[ "$status" == 200 ]] || { echo "admin login failed (HTTP $status)" >&2; exit 1; }

api GET /api/email-config/active
if [[ "$API_STATUS" == 200 ]] && [[ "$(jq -r '.smtpHost // empty' <<<"$API_BODY")" != 127.0.0.1 ]]; then
    echo "an active email configuration points at '$(jq -r '.smtpHost' <<<"$API_BODY")', not the loopback sink; refusing to send mail" >&2; exit 2
fi
if [[ "$API_STATUS" != 200 ]]; then
    api POST /api/email-config "$(j --argjson port "${SMTP_PORT:-1925}" \
        '{name:"e2e-github-sink",smtpHost:"127.0.0.1",smtpPort:$port,smtpTls:false,smtpSsl:false,fromEmail:"secman-e2e@example.test",fromName:"SecMan E2E",isActive:true}')"
    [[ "$API_STATUS" =~ ^20 ]] || { echo "could not create the sink email configuration (HTTP $API_STATUS)" >&2; exit 1; }
    EMAIL_CONFIG_ID="$(jq -er '.id' <<<"$API_BODY")"
fi
for spec in "ADMIN|$ADMIN" "VULN|$VULN" "SECCHAMPION|$CHAMP" "USER|$PLAIN"; do
    IFS='|' read -r role email <<<"$spec"
    api POST /api/users "$(j --arg u "${email%%@*}" --arg e "$email" --arg p "$PASSWORD" --arg r "$role" '{username:$u,email:$e,password:$p,roles:[$r]}')"
    [[ "$API_STATUS" =~ ^20 ]] || { echo "could not create the $role fixture (HTTP $API_STATUS)" >&2; exit 1; }
    USER_IDS+=("$(jq -er '.id' <<<"$API_BODY")")
done
api POST /api/mcp/admin/api-keys "$(j --arg tag "$TAG" --argjson ids "$(printf '%s\n' "${USER_IDS[@]}" | jq -sc .)" \
    '{name:("github-e2e-" + $tag),delegationEnabled:true,allowedDelegationDomains:"@example.test",allowedDelegateUserIds:$ids,
      permissions:["VULNERABILITIES_READ","INTEGRATIONS_READ","INTEGRATIONS_WRITE","NOTIFICATIONS_SEND"]}')"
[[ "$API_STATUS" == 201 ]] || { echo "could not create the MCP key (HTTP $API_STATUS)" >&2; exit 1; }
SECMAN_MCP_KEY="$(jq -er '.apiKey' <<<"$API_BODY")"; export SECMAN_MCP_KEY
mcp_rpc_init "$BASE_URL"

github_stub_start "$STUB_DIR" "$STUB_PORT" "$WORK" || exit 1
openssl genrsa -out "$WORK/app.pem" 2048 2>/dev/null
# create_connection APP_ID NAME: creates a connection to the stub and prints its id.
create_connection() {
    api POST /api/github-config "$(j --rawfile key "$WORK/app.pem" --arg url "$STUB_URL/api/v3" --arg id "$1" --arg n "$2" \
        '{appId:$id,privateKeyPem:$key,installationId:"777001",organization:"acme",apiBaseUrl:$url,displayName:$n,ownerDiscoveryEnabled:true,isActive:true}')"
    [[ "$API_STATUS" == 201 ]] || { echo "could not create a connection (HTTP $API_STATUS)" >&2; return 1; }
    jq -er '.id' <<<"$API_BODY"
}
CONNECTION_ID="$(create_connection 9100002 "e2e-mcp-$TAG")" || exit 1
SPARE_CONNECTION_ID="$(create_connection 9100003 "e2e-mcp-spare-$TAG")" || exit 1

# ---- 1. listing: the tools exist for the delegated admin ---------------------------------------------------
tools="$(mcp_tools_list_as "$ADMIN")"
for t in list_github_connections import_github_repos preview_github_repo_notifications send_github_repo_notifications \
         update_github_owner_email_mapping import_github_owner_email_mappings list_github_collectors; do
    grep -qx "$t" <<<"$tools" && pass "tools/list shows $t" || fail "tools/list does not show $t"
done

# ---- 2. connections (ADMIN only) -------------------------------------------------------------------------
allowed "$ADMIN" list_github_connections '{}'
expect_eq "both fixture connections are listed" "$(jq -r '.count' <<<"$OUT")" 2
allowed "$ADMIN" get_github_connection "$(j --argjson id "$CONNECTION_ID" '{id:$id}')"
expect_eq "no private key in the connection view" "$(jq -r 'tostring | contains("BEGIN")' <<<"$OUT")" false
allowed "$ADMIN" test_github_connection "$(j --argjson id "$CONNECTION_ID" '{id:$id}')"
expect_eq "test_github_connection reaches the stub" "$(jq -r '.success' <<<"$OUT")" true
allowed "$ADMIN" update_github_connection "$(j --argjson id "$CONNECTION_ID" --arg n "e2e-mcp-$TAG-renamed" '{id:$id,displayName:$n}')"
if mcp_tool_as "$ADMIN" update_github_connection "$(j --argjson id "$CONNECTION_ID" '{id:$id,privateKeyPem:"x"}')" >/dev/null 2>&1; then
    fail "update_github_connection accepted a private key over MCP"; else pass "update_github_connection refuses a private key argument"; fi
allowed "$ADMIN" set_github_connection_enabled "$(j --argjson id "$SPARE_CONNECTION_ID" '{id:$id,enabled:false}')"
denied "$ADMIN" delete_github_connection "$(j --argjson id "$SPARE_CONNECTION_ID" '{id:$id}')"
allowed "$ADMIN" delete_github_connection "$(j --argjson id "$SPARE_CONNECTION_ID" '{id:$id,confirm:true}')"; SPARE_CONNECTION_ID=""
for t in list_github_connections get_github_connection test_github_connection update_github_connection set_github_connection_enabled delete_github_connection; do
    denied "$VULN" "$t" "$(j --argjson id "$CONNECTION_ID" '{id:$id,confirm:true,enabled:true}')"
    denied "$PLAIN" "$t" "$(j --argjson id "$CONNECTION_ID" '{id:$id,confirm:true,enabled:true}')"
done

# ---- 3. import, runs, repositories -----------------------------------------------------------------------
allowed "$VULN" import_github_repos '{"wait":true,"timeoutSeconds":120}'
expect_eq "the import run finished SUCCESS" "$(jq -r '.run.status' <<<"$OUT")" SUCCESS
denied "$PLAIN" import_github_repos '{}'
allowed "$CHAMP" list_github_import_runs '{"page":0,"size":5}'
RUN_ID="$(jq -r '.runs[0].id' <<<"$OUT")"
allowed "$CHAMP" get_github_import_run "$(j --argjson id "$RUN_ID" '{runId:$id}')"
allowed "$CHAMP" get_github_summary '{}'
allowed "$CHAMP" list_github_repositories '{"instance":"localhost","size":50}'
REPO_ID="$(jq -r '.repositories[] | select(.fullName=="acme/payments") | .id' <<<"$OUT")"
ORPHAN_ID="$(jq -r '.repositories[] | select(.fullName=="acme/orphan") | .id' <<<"$OUT")"
[[ -n "$REPO_ID" && -n "$ORPHAN_ID" ]] || { echo "the imported repositories are missing" >&2; exit 1; }
allowed "$CHAMP" get_github_repository "$(j --argjson id "$REPO_ID" '{id:$id}')"
allowed "$CHAMP" list_github_repo_alerts "$(j --argjson id "$REPO_ID" '{repositoryId:$id}')"
expect_eq "payments has three open alerts" "$(jq -r '.count' <<<"$OUT")" 3
for t in list_github_import_runs get_github_import_run get_github_summary list_github_repositories get_github_repository list_github_repo_alerts; do
    denied "$PLAIN" "$t" "$(j --argjson id "$REPO_ID" '{id:$id,repositoryId:$id,runId:$id}')"
done
allowed "$ADMIN" set_github_repo_owner_email "$(j --argjson id "$REPO_ID" '{repositoryId:$id,ownerEmail:"manual.fake@corp.example"}')"
allowed "$VULN" set_github_repo_owner_email "$(j --argjson id "$REPO_ID" '{repositoryId:$id,ownerEmail:null}')"
denied "$CHAMP" set_github_repo_owner_email "$(j --argjson id "$REPO_ID" '{repositoryId:$id,ownerEmail:null}')"
denied "$PLAIN" set_github_repo_owner_email "$(j --argjson id "$REPO_ID" '{repositoryId:$id,ownerEmail:null}')"

# ---- 4. owner resolution ---------------------------------------------------------------------------------
allowed "$VULN" run_github_owner_discovery '{"dryRun":true}'
allowed "$ADMIN" run_github_owner_discovery '{"dryRun":false}'
denied "$CHAMP" run_github_owner_discovery '{"dryRun":true}'
denied "$PLAIN" run_github_owner_discovery '{"dryRun":true}'
allowed "$CHAMP" list_github_repo_contacts "$(j --argjson id "$ORPHAN_ID" '{repositoryId:$id}')"
CONTACT_ID="$(jq -r '.contacts[0].contactId // empty' <<<"$OUT")"
if [[ -n "$CONTACT_ID" ]]; then
    allowed "$CHAMP" confirm_github_repo_contact "$(j --argjson r "$ORPHAN_ID" --argjson c "$CONTACT_ID" '{repositoryId:$r,contactId:$c}')"
    allowed "$VULN" reject_github_repo_contact "$(j --argjson r "$ORPHAN_ID" --argjson c "$CONTACT_ID" '{repositoryId:$r,contactId:$c}')"
else
    fail "discovery produced no candidate contact for acme/orphan"
fi
denied "$PLAIN" list_github_repo_contacts "$(j --argjson id "$ORPHAN_ID" '{repositoryId:$id}')"
denied "$PLAIN" confirm_github_repo_contact '{"repositoryId":1,"contactId":1}'
denied "$PLAIN" reject_github_repo_contact '{"repositoryId":1,"contactId":1}'
allowed "$ADMIN" create_github_identity_link '{"instance":"localhost","login":"carol-fake","email":"carol.fake@corp.example"}'
LINK_ID="$(jq -r '.id' <<<"$OUT")"
allowed "$ADMIN" list_github_identity_links '{"search":"carol-fake"}'
allowed "$ADMIN" import_github_identity_links '{"rows":[{"instance":"localhost","login":"dave-fake","email":"dave.fake@corp.example"}]}'
DAVE_ID="$(mcp_tool_as "$ADMIN" list_github_identity_links '{"search":"dave-fake"}' | jq -r '.links[0].id')"
allowed "$ADMIN" delete_github_identity_link "$(j --argjson id "$DAVE_ID" '{id:$id}')"
allowed "$ADMIN" delete_github_identity_link "$(j --argjson id "$LINK_ID" '{id:$id}')"; LINK_ID=""
for t in create_github_identity_link list_github_identity_links import_github_identity_links delete_github_identity_link; do
    denied "$VULN" "$t" '{"instance":"localhost","login":"x","email":"x@corp.example","rows":[],"id":1}'
    denied "$PLAIN" "$t" '{"instance":"localhost","login":"x","email":"x@corp.example","rows":[],"id":1}'
done

# ---- 5. owner email mappings -----------------------------------------------------------------------------
allowed "$CHAMP" list_github_owner_email_mappings '{}'
allowed "$VULN" create_github_owner_email_mapping '{"owner":"e2e-fake-org","email":"team.fake@corp.example"}'
MAPPING_ID="$(jq -r '.id' <<<"$OUT")"
allowed "$VULN" update_github_owner_email_mapping "$(j --argjson id "$MAPPING_ID" '{id:$id,email:"team.fake2@corp.example"}')"
allowed "$ADMIN" import_github_owner_email_mappings '{"rows":[{"owner":"e2e-fake-org-two","email":"team.two@corp.example"},{"owner":"e2e-fake-org","email":"dup@corp.example"}]}'
expect_eq "import skips the owner that already has a mapping" "$(jq -r '.imported' <<<"$OUT")" 1
TWO_ID="$(mcp_tool_as "$ADMIN" list_github_owner_email_mappings '{}' | jq -r '.mappings[] | select(.owner=="e2e-fake-org-two") | .id')"
allowed "$ADMIN" delete_github_owner_email_mapping "$(j --argjson id "$TWO_ID" '{id:$id}')"
allowed "$VULN" discover_github_owner_email_mappings '{"dryRun":true}'
allowed "$ADMIN" delete_github_owner_email_mapping "$(j --argjson id "$MAPPING_ID" '{id:$id}')"; MAPPING_ID=""
for t in create_github_owner_email_mapping update_github_owner_email_mapping import_github_owner_email_mappings delete_github_owner_email_mapping discover_github_owner_email_mappings; do
    denied "$CHAMP" "$t" '{"owner":"x","email":"x@corp.example","id":1,"rows":[]}'
    denied "$PLAIN" "$t" '{"owner":"x","email":"x@corp.example","id":1,"rows":[]}'
done
denied "$PLAIN" list_github_owner_email_mappings '{}'

# ---- 6. alert exceptions and notifications ---------------------------------------------------------------
allowed "$VULN" create_github_repo_alert_exception "$(j --argjson id "$REPO_ID" '{repositoryId:$id,reason:"e2e fixture"}')"
EXCEPTION_ID="$(jq -r '.id' <<<"$OUT")"
allowed "$CHAMP" list_github_repo_alert_exceptions '{}'
allowed "$VULN" delete_github_repo_alert_exception "$(j --argjson id "$EXCEPTION_ID" '{id:$id}')"; EXCEPTION_ID=""
denied "$CHAMP" create_github_repo_alert_exception "$(j --argjson id "$REPO_ID" '{repositoryId:$id,reason:"no"}')"
denied "$PLAIN" list_github_repo_alert_exceptions '{}'
denied "$PLAIN" delete_github_repo_alert_exception '{"id":1}'
DOMAINS='["corp.example","example.test"]'
allowed "$CHAMP" preview_github_repo_notifications "$(j --argjson d "$DOMAINS" '{policy:"digest",allowedDomains:$d}')"
expect_eq "the preview is a dry run" "$(jq -r '.dryRun' <<<"$OUT")" true
allowed "$CHAMP" list_github_repo_notifications '{"page":0,"size":5}'
denied "$PLAIN" preview_github_repo_notifications '{"policy":"digest"}'
denied "$PLAIN" list_github_repo_notifications '{}'
denied "$VULN" send_github_repo_notifications "$(j --argjson d "$DOMAINS" '{policy:"digest",allowedDomains:$d,confirm:true}')"
denied "$CHAMP" send_github_repo_notifications "$(j --argjson d "$DOMAINS" '{policy:"digest",allowedDomains:$d}')"
allowed "$CHAMP" send_github_repo_notifications "$(j --argjson d "$DOMAINS" '{policy:"digest",allowedDomains:$d,confirm:true}')"
expect_eq "send over MCP mailed into the sink" "$([[ "$(jq -r '.sent' <<<"$OUT")" -ge 1 ]] && echo yes)" yes
allowed "$ADMIN" send_github_repo_alerts '{"dryRun":true}'
denied "$VULN" send_github_repo_alerts '{"dryRun":true}'
denied "$PLAIN" send_github_repo_alerts '{"dryRun":true}'

# ---- 7. webhooks and collectors (ADMIN) ------------------------------------------------------------------
allowed "$ADMIN" get_github_webhook_status '{}'
allowed "$ADMIN" list_github_webhook_deliveries '{"page":0,"size":5}'
allowed "$ADMIN" list_github_collectors '{}'
for t in get_github_webhook_status list_github_webhook_deliveries list_github_collectors; do
    denied "$VULN" "$t" '{}'
    denied "$PLAIN" "$t" '{}'
done
denied "$PLAIN" submit_github_dependabot_snapshot '{}'
if OUT="$(mcp_tool_as "$ADMIN" submit_github_dependabot_snapshot '{}' 2>&1)"; then fail "an empty snapshot was accepted"
elif grep -qi 'ADMIN role required' <<<"$OUT"; then fail "the ADMIN guard refused an ADMIN"
else pass "submit_github_dependabot_snapshot passes the ADMIN guard and rejects the empty page"; fi
