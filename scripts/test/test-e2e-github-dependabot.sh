#!/usr/bin/env bash
# GitHub Dependabot owner notification, end to end against a fake GitHub (scripts/test/github-api-stub.py):
# connection -> import job -> owner discovery -> notification preview -> send into the SMTP sink ->
# owner and oversight mails -> --allowed-domains rejection -> alreadySent on a resend -> GitHub failure scenarios.
#
# NOT RUN HERE: this script was written where pass-cli, MariaDB and the isolated runner do not exist, so it
# has only been syntax-checked (bash -n, shellcheck when present). Expect to fix small things on its first
# real run, and report them.
#
# How the backend reaches the stub without weakening the production policy (GithubApiHostPolicy):
#   * https only and port 443, so the stub listens on 127.0.0.1:443 under the name `localhost`
#     (binding port 443 needs privilege: run as root, or on Linux
#     `sudo sysctl net.ipv4.ip_unprivileged_port_start=443`; macOS lets unprivileged processes bind it)
#   * the host must be allowed and, because it is loopback, also listed as private:
#     SECMAN_GITHUB_ALLOWED_API_HOSTS=localhost  SECMAN_GITHUB_PRIVATE_API_HOSTS=localhost
#   * the stub's self-signed certificate is generated here and trusted through a COPY of the JDK trust store
#     plus that one certificate, handed to every JVM with JAVA_TOOL_OPTIONS (the real CAs stay trusted, so
#     Gradle keeps working). Nothing is installed system-wide and nothing is committed.
# All of that has to exist before the runner starts the backend, so there are two phases:
#
#   1. ./scripts/test/test-e2e-github-dependabot.sh --prepare          (prints the exact command for step 2)
#   2. SECMAN_GITHUB_ALLOWED_API_HOSTS=localhost SECMAN_GITHUB_PRIVATE_API_HOSTS=localhost \
#      JAVA_TOOL_OPTIONS="-Djavax.net.ssl.trustStore=<dir>/truststore.p12 -Djavax.net.ssl.trustStorePassword=changeit" \
#      ./scripts/test/run-isolated-e2e.sh -- ./scripts/test/test-e2e-github-dependabot.sh
#
# Options: --prepare [DIR] (default .e2e-logs/github-stub), --stub-dir DIR, --stub-port N (default 443), --verbose.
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
        --help|-h) sed -n '2,30p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 0 ;;
        --prepare) PREPARE=true; if [[ "${2:-}" != "" && "${2:0:1}" != "-" ]]; then STUB_DIR="$2"; shift; fi ;;
        --stub-dir) STUB_DIR="${2:?--stub-dir needs a directory}"; shift ;;
        --stub-port) STUB_PORT="${2:?--stub-port needs a number}"; shift ;;
        --verbose|-v) VERBOSE=true ;;
        *) echo "Unknown option: $1" >&2; exit 2 ;;
    esac
    shift
done
[[ "$STUB_PORT" =~ ^[0-9]+$ ]] || { echo "--stub-port must be a number" >&2; exit 2; }

# ---- prepare mode: certificate and trust store, outside the runner ---------------------------------------------
# shellcheck source=lib/github-stub.sh
source "$SCRIPT_DIR/lib/github-stub.sh"
if [[ "$PREPARE" == true ]]; then github_stub_prepare "$STUB_DIR" "$STUB_PORT" "$(basename "${BASH_SOURCE[0]}")"; exit $?; fi

# ---- test mode: inside the runner -----------------------------------------------------------------
for tool in curl jq openssl python3; do
    command -v "$tool" >/dev/null || { echo "Required command not found: $tool" >&2; exit 1; }
done
BASE_URL="${SECMAN_E2E_BACKEND_URL:-}"
# shellcheck source=lib/isolated-target.sh
source "$SCRIPT_DIR/lib/isolated-target.sh"
secman_test_require_isolated || exit 2
: "${SECMAN_E2E_ADMIN_NAME:?not set by the isolated runner}" "${SECMAN_E2E_ADMIN_PASS:?not set by the isolated runner}"
: "${SECMAN_E2E_ADMIN_EMAIL:?not set by the isolated runner}"

github_stub_require "$STUB_DIR" || exit 2

TAG="$(openssl rand -hex 4)"
WORK="$(umask 077 && mktemp -d)"
COOKIES="$WORK/cookies"
PASSWORD="$(openssl rand -hex 12)Aa1!"          # generated per run, never printed
CHAMPION_EMAIL="gh-champion-$TAG@example.test"
ADMIN_DOMAIN="${SECMAN_E2E_ADMIN_EMAIL##*@}"
DOMAINS=(corp.example example.test "$ADMIN_DOMAIN")
CONNECTION_ID="" CHAMPION_ID="" EMAIL_CONFIG_ID="" LINK_IDS=()
FAILURES=0; PASSES=0

pass() { PASSES=$((PASSES + 1)); echo "ok   - $1"; }
fail() { FAILURES=$((FAILURES + 1)); echo "FAIL - $1" >&2; }
expect_eq() { if [[ "$2" == "$3" ]]; then pass "$1"; else fail "$1 (expected '$3', got '$2')"; fi; }
expect_ge() { if (( $2 >= $3 )); then pass "$1"; else fail "$1 (expected at least $3, got $2)"; fi; }
debug() { [[ "$VERBOSE" == true ]] && echo "     $*" >&2 || true; }

API_STATUS=""; API_BODY=""
# Admin REST call: api METHOD PATH [json]. Call it directly, never inside $(...).
api() {
    local out; out="$(mktemp -p "$WORK")"
    local args=(-sS -o "$out" -w '%{http_code}' -b "$COOKIES" -X "$1" "$BASE_URL$2")
    [[ -n "${3:-}" ]] && args+=(-H 'Content-Type: application/json' --data "$3")
    API_STATUS="$(curl "${args[@]}")"; API_BODY="$(cat "$out")"; rm -f "$out"
}

stub_control() { github_stub_control "$@"; }

# EXIT trap: removes every fixture, stops the stub and turns assertion failures into exit 3.
teardown() {
    local rc=$?
    trap - EXIT
    set +e
    for id in "${LINK_IDS[@]:-}"; do [[ -n "$id" ]] && api DELETE "/api/github/identity-links/$id"; done
    [[ -n "$CONNECTION_ID" ]] && api DELETE "/api/github-config/$CONNECTION_ID"
    [[ -n "$CHAMPION_ID" ]] && api DELETE "/api/users/$CHAMPION_ID"
    [[ -n "$EMAIL_CONFIG_ID" ]] && api DELETE "/api/email-config/$EMAIL_CONFIG_ID"
    [[ -n "$STUB_PID" ]] && kill "$STUB_PID" 2>/dev/null
    rm -rf "$WORK"
    if (( FAILURES > 0 )); then echo "$FAILURES assertion(s) failed, $PASSES passed" >&2; exit 3; fi
    (( rc == 0 )) && echo "all $PASSES assertions passed"
    exit "$rc"
}
trap teardown EXIT

# waitRun ID: polls the import run until it leaves RUNNING (2 minutes at most); leaves the run JSON in API_BODY.
wait_run() {
    local id="$1" waited=0
    while (( waited < 120 )); do
        api GET "/api/github/import/runs/$id"
        [[ "$(jq -r '.status' <<<"$API_BODY")" != RUNNING ]] && return 0
        sleep 2; waited=$((waited + 2))
    done
    echo "import run $id did not finish in 120 s" >&2; return 1
}

# run_import: starts an import job and waits for it; the finished run is in API_BODY.
run_import() {
    api POST "/api/github/import/jobs?source=cli"
    [[ "$API_STATUS" == 202 ]] || { echo "could not start the import (HTTP $API_STATUS)" >&2; return 1; }
    wait_run "$(jq -er '.runId' <<<"$API_BODY")"
}

# repo_field NAME FIELD: one field of an imported repository of the stub instance.
repo_field() {
    api GET "/api/github/repositories?instance=localhost&size=100&includeRemoved=true"
    jq -r --arg n "acme/$1" --arg f "$2" '.content[] | select(.fullName==$n) | .[$f]' <<<"$API_BODY"
}
repo_id() { repo_field "$1" id; }

# notify POLICY DOMAINS_JSON ENDPOINT [extra-json]: preview or send; the result is in API_BODY.
notify() {
    local extra="${4:-}"; [[ -n "$extra" ]] || extra='{}'
    api POST "/api/github/notifications/$3" "$(jq -nc --arg p "$1" --argjson d "$2" --argjson x "$extra" '{policy:$p,allowedDomains:$d} + $x')"
}

# ---- setup: login, mail sink, oversight user, stub -------------------------------------------------------
status="$(curl -sS -o /dev/null -w '%{http_code}' -c "$COOKIES" -H 'Content-Type: application/json' \
    -X POST "$BASE_URL/api/auth/login" \
    --data "$(jq -nc --arg u "$SECMAN_E2E_ADMIN_NAME" --arg p "$SECMAN_E2E_ADMIN_PASS" '{username:$u,password:$p}')")"
[[ "$status" == 200 ]] || { echo "admin login failed (HTTP $status)" >&2; exit 1; }

api GET /api/email-config/active
if [[ "$API_STATUS" == 200 ]] && [[ "$(jq -r '.smtpHost // empty' <<<"$API_BODY")" != 127.0.0.1 ]]; then
    echo "an active email configuration points at '$(jq -r '.smtpHost' <<<"$API_BODY")', not the loopback sink; refusing to send mail" >&2; exit 2
fi
if [[ "$API_STATUS" != 200 ]]; then
    api POST /api/email-config "$(jq -nc --argjson port "${SMTP_PORT:-1925}" \
        '{name:"e2e-github-sink",smtpHost:"127.0.0.1",smtpPort:$port,smtpTls:false,smtpSsl:false,fromEmail:"secman-e2e@example.test",fromName:"SecMan E2E",isActive:true}')"
    [[ "$API_STATUS" =~ ^20 ]] || { echo "could not create the sink email configuration (HTTP $API_STATUS)" >&2; exit 1; }
    EMAIL_CONFIG_ID="$(jq -er '.id' <<<"$API_BODY")"
fi

api POST /api/users "$(jq -nc --arg u "gh-champion-$TAG" --arg e "$CHAMPION_EMAIL" --arg p "$PASSWORD" '{username:$u,email:$e,password:$p,roles:["SECCHAMPION"]}')"
[[ "$API_STATUS" =~ ^20 ]] || { echo "could not create the SECCHAMPION fixture (HTTP $API_STATUS)" >&2; exit 1; }
CHAMPION_ID="$(jq -er '.id' <<<"$API_BODY")"

github_stub_start "$STUB_DIR" "$STUB_PORT" "$WORK" || exit 1

openssl genrsa -out "$WORK/app.pem" 2048 2>/dev/null     # throwaway App key; the stub accepts any JWT
api POST /api/github-config "$(jq -nc --rawfile key "$WORK/app.pem" --arg url "$STUB_URL/api/v3" --arg n "e2e-dependabot-$TAG" \
    '{appId:"9100001",privateKeyPem:$key,installationId:"777001",organization:"acme",apiBaseUrl:$url,displayName:$n,ownerDiscoveryEnabled:true,isActive:true}')"
[[ "$API_STATUS" == 201 ]] || { echo "could not create the fixture connection (HTTP $API_STATUS): $API_BODY" >&2; exit 1; }
CONNECTION_ID="$(jq -er '.id' <<<"$API_BODY")"
debug "connection $CONNECTION_ID, stub $STUB_URL"

# ---- 1. connection test ----------------------------------------------------------------------------------
api POST "/api/github-config/$CONNECTION_ID/test"
expect_eq "connection test succeeds through the trusted stub certificate" "$(jq -r '.success' <<<"$API_BODY")" true
expect_eq "the test lists the fake installation" "$(jq -r '[.installations[]? | select(.accountLogin=="acme")] | length' <<<"$API_BODY")" 1

# ---- 2. import -------------------------------------------------------------------------------------------
stub_control POST /__stub/reset >/dev/null
run_import || exit 1
expect_eq "import run is SUCCESS" "$(jq -r '.status' <<<"$API_BODY")" SUCCESS
expect_eq "five repositories seen" "$(jq -r '.reposSeen' <<<"$API_BODY")" 5
expect_eq "six open alerts counted" "$(jq -r '.alertsOpen' <<<"$API_BODY")" 6
expect_eq "payments: critical 1" "$(repo_field payments criticalCount)" 1
expect_eq "payments: high 1" "$(repo_field payments highCount)" 1
expect_eq "payments: medium 1 (moderate is medium)" "$(repo_field payments mediumCount)" 1
expect_eq "ledger: high 2" "$(repo_field ledger highCount)" 2
expect_eq "orphan: critical 1" "$(repo_field orphan criticalCount)" 1
expect_eq "legacy: alerts DISABLED" "$(repo_field legacy alertsStatus)" DISABLED
requests="$(stub_control GET /__stub/requests)"
if grep -q 'orgs/acme/dependabot/alerts' <<<"$requests"; then pass "alerts came from the organization stream"; else fail "no organization alert read reached the stub"; fi
if grep -qi 'token\|bearer' <<<"$requests"; then fail "the stub request log holds a token"; else pass "the stub request log holds no token"; fi

# ---- 3. owner discovery ----------------------------------------------------------------------------------
api POST /api/github/owner-discovery/jobs '{"dryRun":true}'
expect_eq "discovery dry run answers 200" "$API_STATUS" 200
expect_eq "the dry run wrote no contacts" "$(jq -r '.contactsWritten' <<<"$API_BODY")" 0
expect_eq "payments is still without a recipient after the dry run" "$(repo_field payments unowned)" true
api POST /api/github/identity-links "$(jq -nc '{instance:"localhost",login:"alice-fake",email:"alice.fake@corp.example"}')"
expect_eq "identity link created" "$API_STATUS" 201
LINK_IDS+=("$(jq -r '.id // empty' <<<"$API_BODY")")
api POST /api/github/owner-discovery/jobs '{"dryRun":false}'
expect_eq "discovery run answers 200" "$API_STATUS" 200
expect_eq "payments resolved from the owner-email property" \
    "$(repo_field payments recipients | jq -r '[.[].email] | index("payments-team@corp.example") != null')" true
expect_eq "ledger resolved from CODEOWNERS and the identity link" \
    "$(repo_field ledger recipients | jq -r '[.[].email] | index("alice.fake@corp.example") != null')" true
orphan_id="$(repo_id orphan)"
api GET "/api/github/repositories/$orphan_id/contacts"
contact="$(jq -r '[.[] | select(.email=="bob.fake@corp.example")][0].contactId // empty' <<<"$API_BODY")"
if [[ -n "$contact" ]]; then
    api POST "/api/github/repositories/$orphan_id/contacts/$contact/confirm"
    expect_eq "the committer candidate can be confirmed" "$API_STATUS" 200
    expect_eq "orphan has a recipient after the confirmation" "$(repo_field orphan unowned)" false
else
    fail "orphan has no candidate for the verified committer bob-fake"
fi
expect_eq "quiet has no alerts and is not notified later" "$(repo_field quiet criticalCount)" 0

# ---- 4. preview ------------------------------------------------------------------------------------------
DOMAINS_JSON="$(printf '%s\n' "${DOMAINS[@]}" | jq -R . | jq -sc .)"
notify digest "$DOMAINS_JSON" preview
expect_eq "preview answers 200" "$API_STATUS" 200
expect_eq "preview is a dry run" "$(jq -r '.dryRun' <<<"$API_BODY")" true
expect_ge "preview plans at least the payments and ledger owner mails" "$(jq -r '.ownerMails' <<<"$API_BODY")" 2
expect_ge "preview plans oversight mail" "$(jq -r '.oversightMails' <<<"$API_BODY")" 1
expect_eq "the SECCHAMPION user is an oversight recipient" "$(jq -r --arg e "$CHAMPION_EMAIL" '.oversightRecipients | index($e) != null' <<<"$API_BODY")" true
expect_eq "the ADMIN user is an oversight recipient" "$(jq -r --arg e "$SECMAN_E2E_ADMIN_EMAIL" '.oversightRecipients | index($e) != null' <<<"$API_BODY")" true
expect_eq "the preview sent nothing" "$(jq -r '.sent' <<<"$API_BODY")" 0
api GET "/api/github/notifications?size=50"
expect_eq "the preview wrote no outbox row" "$(jq -r '.totalElements' <<<"$API_BODY")" 0

# ---- 5. domain filter ------------------------------------------------------------------------------------
notify digest '["other.example"]' preview
expect_eq "--allowed-domains other.example plans no owner mail" "$(jq -r '.ownerMails' <<<"$API_BODY")" 0
expect_ge "the rejected repositories are named" "$(jq -r '.rejectedByDomain | length' <<<"$API_BODY")" 1
notify digest '[]' preview
expect_eq "an empty domain list allows nothing" "$(jq -r '.ownerMails + .oversightMails' <<<"$API_BODY")" 0

# ---- 6. send into the sink -------------------------------------------------------------------------------
notify digest "$DOMAINS_JSON" send
expect_eq "send answers 200" "$API_STATUS" 200
sent="$(jq -r '.sent' <<<"$API_BODY")"
expect_ge "owner and oversight mails were accepted by the SMTP sink" "$sent" 3
expect_eq "no mail failed" "$(jq -r '.failed' <<<"$API_BODY")" 0
api GET "/api/github/notifications?status=SENT&size=100"
for recipient in payments-team@corp.example alice.fake@corp.example "$CHAMPION_EMAIL" "$SECMAN_E2E_ADMIN_EMAIL"; do
    expect_eq "outbox: $recipient is SENT" "$(jq -r --arg r "$recipient" '[.content[] | select(.recipient==$r)] | length >= 1' <<<"$API_BODY")" true
done
notify digest "$DOMAINS_JSON" send
expect_eq "a second identical send mails nobody" "$(jq -r '.sent' <<<"$API_BODY")" 0
expect_eq "everything is reported as alreadySent" "$(jq -r '.alreadySent' <<<"$API_BODY")" "$sent"
notify digest "$DOMAINS_JSON" send '{"retryFailed":true}'
expect_eq "retry-failed finds nothing to resend" "$(jq -r '.retried' <<<"$API_BODY")" 0

# ---- 7. GitHub failure scenarios keep what is stored -----------------------------------------------------
stub_control POST /__stub/scenario/rate-limit >/dev/null
run_import || exit 1
expect_eq "rate limit: the run is not SUCCESS" "$([[ "$(jq -r '.status' <<<"$API_BODY")" != SUCCESS ]] && echo yes)" yes
expect_eq "rate limit: the run says so" "$(jq -r '.rateLimited' <<<"$API_BODY")" true
expect_eq "rate limit: stored counts survive" "$(repo_field payments criticalCount)" 1
stub_control POST /__stub/scenario/forbidden >/dev/null
run_import || exit 1
expect_eq "forbidden: the repository is marked FORBIDDEN" "$(repo_field ledger alertsStatus)" FORBIDDEN
stub_control POST /__stub/scenario/foreign-link >/dev/null
stub_control POST /__stub/reset >/dev/null
run_import || exit 1
expect_eq "foreign Link host: the run still ends and counts stay" "$(jq -r '.alertsOpen' <<<"$API_BODY")" 6
stub_control POST /__stub/scenario/normal >/dev/null
run_import || exit 1
expect_eq "back to normal: SUCCESS again" "$(jq -r '.status' <<<"$API_BODY")" SUCCESS
