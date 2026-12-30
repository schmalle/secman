#!/usr/bin/env bash
# Source, do not run. Shared fixtures and assertions of the ticket end-to-end drivers.
# Mutating: every driver that sources this must run inside scripts/test/run-isolated-e2e.sh.
#
#   ticket_e2e_init              checks the isolated target, signs the admin in, sets TAG
#   make_user <var> <role>       creates <var>-<tag>@e2e.test; sets <var>_EMAIL, _NAME, _ID
#   login <var>                  cookie jar for that fixture user
#   api <who> METHOD PATH [json] sets API_STATUS and API_BODY; who is a fixture, admin or anon
#   map_account <email> <acct>   personal AWS account mapping
#   mint_ticket_key <var>...     MCP key with ticket permissions, bound to those users
#
# Exit codes of a driver: 0 all passed, 1 setup error, 2 not isolated, 3 assertion failed.

LIB_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
FAILURES=0; PASSES=0; SKIPS=0

pass() { PASSES=$((PASSES + 1)); echo "ok   - $1"; }
fail() { FAILURES=$((FAILURES + 1)); echo "FAIL - $1" >&2; }
skip() { SKIPS=$((SKIPS + 1)); echo "skip - $1"; }
die() { echo "$*" >&2; exit 1; }
expect_eq() { if [[ "$2" == "$3" ]]; then pass "$1"; else fail "$1 (expected '$3', got '$2')"; fi; }
# expect_jq <label> <jq filter that must be true> [json, default API_BODY]
expect_jq() {
    local json="${3-$API_BODY}"
    if jq -e "$2" >/dev/null 2>&1 <<<"$json"; then pass "$1"; else fail "$1 (filter $2 on ${json:0:300})"; fi
}
expect_status() { if [[ "$API_STATUS" == "$2" ]]; then pass "$1"; else fail "$1 (expected HTTP $2, got $API_STATUS: ${API_BODY:0:300})"; fi; }
json_field() { jq -r "$1" <<<"$API_BODY"; }

ticket_e2e_finish() {
    local rc=$?
    trap - EXIT
    set +e
    rm -rf "$WORK_DIR"
    declare -f mcp_rpc_cleanup >/dev/null && mcp_rpc_cleanup
    if (( FAILURES > 0 )); then echo "$FAILURES assertion(s) failed, $PASSES passed, $SKIPS skipped" >&2; exit 3; fi
    (( rc == 0 )) && echo "all $PASSES assertions passed, $SKIPS skipped"
    exit "$rc"
}

ticket_e2e_init() {
    local tool
    for tool in curl jq openssl mariadb; do command -v "$tool" >/dev/null || die "Required command not found: $tool"; done
    BASE_URL="${SECMAN_E2E_BACKEND_URL:-}"
    # shellcheck source=isolated-target.sh
    source "$LIB_DIR/isolated-target.sh"
    secman_test_require_isolated || exit 2
    : "${SECMAN_E2E_ADMIN_NAME:?not set by the isolated runner}" "${SECMAN_E2E_ADMIN_PASS:?not set by the isolated runner}"
    unset SECMAN_MCP_KEY   # the runner's key is bound to the admin; drivers mint their own
    TAG="$(openssl rand -hex 4)"
    local suffix
    suffix="$(openssl rand -hex 8)"
    PASSWORD="E2eTkt!${suffix}"   # generated per run; never stored
    WORK_DIR="$(umask 077 && mktemp -d)"
    trap ticket_e2e_finish EXIT
    _login admin "$SECMAN_E2E_ADMIN_NAME" "$SECMAN_E2E_ADMIN_PASS"
}

# A random synthetic 12-digit account id.
new_account() { printf '1%011d' $(( (RANDOM << 15) | RANDOM )); }

_login() {
    local jar="$WORK_DIR/$1.cookies" status
    status="$(jq -nc --arg u "$2" --arg p "$3" '{username:$u,password:$p}' | curl -sS -o /dev/null -w '%{http_code}' \
        -c "$jar" -H 'Content-Type: application/json' -X POST "$BASE_URL/api/auth/login" --data-binary @-)"
    [[ "$status" == 200 ]] || die "login of $1 failed (HTTP $status)"
}
login() { local name_var="${1}_NAME"; _login "$1" "${!name_var}" "$PASSWORD"; }

# Call directly, never inside $(...): it sets globals.
api() {
    local who="$1" out="$WORK_DIR/body" args
    args=(-sS -o "$out" -w '%{http_code}' -X "$2" "$BASE_URL$3")
    [[ "$who" == anon ]] || args+=(-b "$WORK_DIR/$who.cookies")
    : > "$out"
    if [[ -n "${4:-}" ]]; then
        API_STATUS="$(printf '%s' "$4" | curl "${args[@]}" -H 'Content-Type: application/json' --data-binary @-)"
    else
        API_STATUS="$(curl "${args[@]}")"
    fi
    API_BODY="$(cat "$out")"
}

make_user() {
    local var="$1" role="$2" name email
    name="$(printf '%s' "$var" | tr '[:upper:]_' '[:lower:]-')-$TAG"
    email="$name@e2e.test"
    api admin POST /api/users "$(jq -nc --arg u "$name" --arg e "$email" --arg p "$PASSWORD" --arg r "$role" \
        '{username:$u,email:$e,password:$p,roles:(if $r == "USER" then ["USER"] else ["USER",$r] end)}')"
    [[ "$API_STATUS" =~ ^20 ]] || die "could not create $role user (HTTP $API_STATUS)"
    printf -v "${var}_NAME" '%s' "$name"
    printf -v "${var}_EMAIL" '%s' "$email"
    printf -v "${var}_ID" '%s' "$(json_field .id)"
}

# The bulk endpoint takes an explicit email; POST /api/user-mappings maps the caller's own.
map_account() {
    api admin POST /api/user-mappings/bulk "$(jq -nc --arg e "$1" --arg a "$2" '{mappings:[{email:$e,awsAccountId:$a}],dryRun:false}')"
    [[ "$API_STATUS" =~ ^20 ]] || die "could not map an account (HTTP $API_STATUS)"
}

mint_ticket_key() {
    local var id_var ids=()
    for var in "$@"; do id_var="${var}_ID"; ids+=("${!id_var}"); done
    api admin POST /api/mcp/admin/api-keys "$(jq -nc --arg tag "$TAG" --argjson ids "$(printf '%s\n' "${ids[@]}" | jq -sc .)" \
        '{name:("ticket-e2e-" + $tag), delegationEnabled:true, allowedDelegationDomains:"@e2e.test",
          allowedDelegateUserIds:$ids, permissions:["TICKETS_SUBMIT","TICKETS_RESPOND"]}')"
    [[ "$API_STATUS" == 201 ]] || die "could not create the MCP key (HTTP $API_STATUS)"
    SECMAN_MCP_KEY="$(json_field .apiKey)"; export SECMAN_MCP_KEY
}

# SQL on the disposable schema only; for states no API can produce (a due date in the past).
isolated_sql() {
    secman_test_require_isolated || die "refusing SQL outside the isolated schema"
    MYSQL_PWD="$DB_PASS" mariadb --batch --skip-column-names -h 127.0.0.1 -u "$DB_USER" "$SECMAN_TEST_ISOLATED_DB" -e "$1"
}
