#!/usr/bin/env bash
# GitHub webhook endpoint over real HTTP: signed delivery -> 202 and queued, bad signature -> 401 and
# nothing stored, replayed delivery id -> duplicate, oversized -> 413, switched off -> 404.
#
# Scope: queueing and HTTP behaviour only. The disposable stack cannot reach GitHub, so the worker's
# GitHub read (installation token, alert counts) is NOT exercised here; it is covered by the unit tests
# with a mocked client. Queued deliveries stay QUEUED or end FAILED, and this script accepts both.
#
# Mutating: run only through the isolated runner. The backend inherits the environment, so the flag is
# set on the runner's command line (the limit is lowered so the 413 case needs a small body):
#   SECMAN_GITHUB_WEBHOOKS_ENABLED=true SECMAN_GITHUB_WEBHOOKS_MAX_BODY_BYTES=4096 \
#     ./scripts/test/run-isolated-e2e.sh -- ./scripts/test/test-e2e-github-webhooks.sh
# Switched-off check (default configuration, run without the two variables):
#     ./scripts/test/run-isolated-e2e.sh -- ./scripts/test/test-e2e-github-webhooks.sh --expect-disabled
#
# Exit codes: 0 all assertions passed, 1 setup/runtime error, 2 usage or not isolated, 3 assertion failed.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MODE=enabled
VERBOSE=false
for arg in "$@"; do
    case "$arg" in
        --help|-h) sed -n '2,15p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 0 ;;
        --expect-disabled) MODE=disabled ;;
        --verbose|-v) VERBOSE=true ;;
        *) echo "Unknown option: $arg" >&2; exit 2 ;;
    esac
done

for tool in curl jq openssl; do
    command -v "$tool" >/dev/null || { echo "Required command not found: $tool" >&2; exit 1; }
done

BASE_URL="${SECMAN_E2E_BACKEND_URL:-}"
# shellcheck source=lib/isolated-target.sh
source "$SCRIPT_DIR/lib/isolated-target.sh"
secman_test_require_isolated || exit 2
: "${SECMAN_E2E_ADMIN_NAME:?not set by the isolated runner}" "${SECMAN_E2E_ADMIN_PASS:?not set by the isolated runner}"

TAG="$(openssl rand -hex 4)"
WORK="$(umask 077 && mktemp -d)"
COOKIES="$WORK/cookies"
SECRET="$(openssl rand -hex 24)"                 # generated per run, never stored or printed
APP_ID="$(printf '9%08d' $(( (RANDOM << 15) | RANDOM )))"
CONNECTION_ID=""
FAILURES=0; PASSES=0
MAX_BODY=4096

pass() { PASSES=$((PASSES + 1)); echo "ok   - $1"; }
fail() { FAILURES=$((FAILURES + 1)); echo "FAIL - $1" >&2; }
expect_eq() { if [[ "$2" == "$3" ]]; then pass "$1"; else fail "$1 (expected '$3', got '$2')"; fi; }
debug() { [[ "$VERBOSE" == true ]] && echo "     $*" >&2 || true; }

API_STATUS=""; API_BODY=""
# Admin REST call: api METHOD PATH [json]. Call it directly, never inside $(...).
api() {
    local out; out="$(mktemp -p "$WORK")"
    local args=(-sS -o "$out" -w '%{http_code}' -b "$COOKIES" -X "$1" "$BASE_URL$2")
    [[ -n "${3:-}" ]] && args+=(-H 'Content-Type: application/json' --data "$3")
    API_STATUS="$(curl "${args[@]}")"; API_BODY="$(cat "$out")"; rm -f "$out"
}

# sign <secret> <file>: the X-Hub-Signature-256 value for the exact bytes of the file.
sign() { printf 'sha256=%s' "$(openssl dgst -sha256 -hmac "$1" -hex < "$2" | sed 's/^.*= //')"; }

# deliver <file> <signature|-> <delivery-id> [event]: prints the HTTP status. "-" omits the signature header.
deliver() {
    local file="$1" signature="$2" delivery="$3" event="${4:-dependabot_alert}"
    local args=(-sS -o /dev/null -w '%{http_code}' -X POST "$BASE_URL/api/public/github/webhooks/$CONNECTION_ID"
        -H 'Content-Type: application/json' -H "X-GitHub-Event: $event" -H "X-GitHub-Delivery: $delivery" --data-binary "@$file")
    [[ "$signature" != "-" ]] && args+=(-H "X-Hub-Signature-256: $signature")
    curl "${args[@]}"
}

# EXIT trap: deletes the fixture connection, removes temp files and turns assertion failures into exit 3.
teardown() {
    local rc=$?
    trap - EXIT
    set +e
    [[ -n "$CONNECTION_ID" ]] && api DELETE "/api/github-config/$CONNECTION_ID"
    rm -rf "$WORK"
    if (( FAILURES > 0 )); then echo "$FAILURES assertion(s) failed, $PASSES passed" >&2; exit 3; fi
    (( rc == 0 )) && echo "all $PASSES assertions passed"
    exit "$rc"
}
trap teardown EXIT

# ---- setup: an admin session and a connection with a fake App id, a throwaway key and a secret ------------
status="$(curl -sS -o /dev/null -w '%{http_code}' -c "$COOKIES" -H 'Content-Type: application/json' \
    -X POST "$BASE_URL/api/auth/login" \
    --data "$(jq -nc --arg u "$SECMAN_E2E_ADMIN_NAME" --arg p "$SECMAN_E2E_ADMIN_PASS" '{username:$u,password:$p}')")"
[[ "$status" == 200 ]] || { echo "admin login failed (HTTP $status)" >&2; exit 1; }

openssl genrsa -out "$WORK/app.pem" 2048 2>/dev/null
api POST /api/github-config "$(jq -nc --arg id "$APP_ID" --rawfile key "$WORK/app.pem" --arg s "$SECRET" --arg n "e2e-webhook-$TAG" \
    '{appId:$id, privateKeyPem:$key, webhookSecret:$s, displayName:$n}')"
[[ "$API_STATUS" == 201 ]] || { echo "could not create the fixture connection (HTTP $API_STATUS)" >&2; exit 1; }
CONNECTION_ID="$(jq -er '.id' <<<"$API_BODY")"
debug "connection $CONNECTION_ID"

printf '%s' '{"action":"created","repository":{"id":424242},"installation":{"id":777001}}' > "$WORK/alert.json"
SIGNATURE="$(sign "$SECRET" "$WORK/alert.json")"
DELIVERY="e2e-$TAG-0001"

# ---- switched-off mode: a perfectly signed delivery must find no endpoint -------------------------------
if [[ "$MODE" == disabled ]]; then
    expect_eq "switched off: a signed delivery is 404" "$(deliver "$WORK/alert.json" "$SIGNATURE" "$DELIVERY")" 404
    api GET "/api/github/webhooks/status"
    expect_eq "switched off: the status says so" "$(jq -r '.webhooksEnabled' <<<"$API_BODY")" false
    exit 0
fi

# ---- enabled mode ---------------------------------------------------------------------------------------
api GET "/api/github/webhooks/status"
expect_eq "status reports webhooks enabled" "$(jq -r '.webhooksEnabled' <<<"$API_BODY")" true
expect_eq "status reports the secret as configured, as a boolean" \
    "$(jq -r --argjson id "$CONNECTION_ID" '.connections[] | select(.connectionId==$id) | .secretConfigured' <<<"$API_BODY")" true
if grep -q "$SECRET" <<<"$API_BODY"; then fail "the status leaks the webhook secret"; else pass "the status never carries the secret"; fi

expect_eq "signed delivery is accepted" "$(deliver "$WORK/alert.json" "$SIGNATURE" "$DELIVERY")" 202
api GET "/api/github/webhooks/deliveries?size=50"
expect_eq "the delivery is stored once" "$(jq -r --arg d "$DELIVERY" '[.content[] | select(.deliveryId==$d)] | length' <<<"$API_BODY")" 1
state="$(jq -r --arg d "$DELIVERY" '.content[] | select(.deliveryId==$d) | .status' <<<"$API_BODY")"
case "$state" in QUEUED|PROCESSING|DONE|FAILED|IGNORED) pass "the delivery is queued or processed ($state)" ;; *) fail "unexpected delivery status '$state'" ;; esac
if grep -q "$SECRET" <<<"$API_BODY"; then fail "the delivery list leaks the webhook secret"; else pass "the delivery list never carries the secret"; fi

expect_eq "replayed delivery id is acknowledged as a duplicate" "$(deliver "$WORK/alert.json" "$SIGNATURE" "$DELIVERY")" 200
api GET "/api/github/webhooks/deliveries?size=50"
expect_eq "the replay queued nothing" "$(jq -r --arg d "$DELIVERY" '[.content[] | select(.deliveryId==$d)] | length' <<<"$API_BODY")" 1

before="$(jq -r '.totalElements' <<<"$API_BODY")"
BAD="$(sign "not-the-secret" "$WORK/alert.json")"
expect_eq "wrong secret is 401" "$(deliver "$WORK/alert.json" "$BAD" "e2e-$TAG-0002")" 401
expect_eq "missing signature is 401" "$(deliver "$WORK/alert.json" "-" "e2e-$TAG-0003")" 401
expect_eq "malformed signature is 401" "$(deliver "$WORK/alert.json" "sha256=zz" "e2e-$TAG-0004")" 401
printf '%s' '{"action":"created","repository":{"id":424243},"installation":{"id":777001}}' > "$WORK/tampered.json"
expect_eq "a body that does not match the signature is 401" "$(deliver "$WORK/tampered.json" "$SIGNATURE" "e2e-$TAG-0005")" 401
api GET "/api/github/webhooks/deliveries?size=50"
expect_eq "rejected deliveries stored nothing" "$(jq -r '.totalElements' <<<"$API_BODY")" "$before"

head -c $((MAX_BODY + 1024)) /dev/zero | tr '\0' 'a' > "$WORK/big.json"
expect_eq "an oversized body is 413" "$(deliver "$WORK/big.json" "$(sign "$SECRET" "$WORK/big.json")" "e2e-$TAG-0006")" 413

printf '%s' '{"zen":"keep it logically awesome"}' > "$WORK/ping.json"
expect_eq "an unsupported event is acknowledged" "$(deliver "$WORK/ping.json" "$(sign "$SECRET" "$WORK/ping.json")" "e2e-$TAG-0007" ping)" 200
api GET "/api/github/webhooks/deliveries?size=50"
expect_eq "the unsupported event is stored as IGNORED" \
    "$(jq -r --arg d "e2e-$TAG-0007" '.content[] | select(.deliveryId==$d) | .status' <<<"$API_BODY")" IGNORED

anon="$(curl -sS -o /dev/null -w '%{http_code}' "$BASE_URL/api/github/webhooks/deliveries")"
expect_eq "the delivery list is not public" "$anon" 401
status="$(curl -sS -o /dev/null -w '%{http_code}' -X POST "$BASE_URL/api/public/github/webhooks/9999999" \
    -H 'Content-Type: application/json' -H 'X-GitHub-Event: ping' -H 'X-GitHub-Delivery: e2e-unknown-0001' \
    -H "X-Hub-Signature-256: $SIGNATURE" --data-binary "@$WORK/alert.json")"
expect_eq "an unknown connection is 401, like a wrong signature" "$status" 401
