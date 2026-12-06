#!/usr/bin/env bash
# Account-ticket lifecycle over real MCP JSON-RPC: create -> query -> retire (close/reopen).
# There is no ticket deletion in SecMan by design (docs/CYBERDEF_TICKETS.md); retiring means closing.
#
# Mutating: run only through the isolated runner, which supplies the disposable stack and key:
#   caffeinate -i ./scripts/test/run-isolated-e2e.sh -- ./scripts/test/test-e2e-mcp-cyberdef-ticket-lifecycle.sh
#
# Exit codes: 0 all assertions passed, 1 setup/runtime error, 2 usage or not isolated, 3 assertion failed.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
VERBOSE=false
case "${1:-}" in
    --help|-h) sed -n '2,9p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 0 ;;
    --verbose|-v) VERBOSE=true ;;
    "") ;;
    *) echo "Unknown option: $1" >&2; exit 2 ;;
esac

for tool in curl jq openssl; do
    command -v "$tool" >/dev/null || { echo "Required command not found: $tool" >&2; exit 1; }
done

BASE_URL="${SECMAN_E2E_BACKEND_URL:-}"
# shellcheck source=lib/isolated-target.sh
source "$SCRIPT_DIR/lib/isolated-target.sh"
secman_test_require_isolated || exit 2
# shellcheck source=lib/mcp-rpc.sh
source "$SCRIPT_DIR/lib/mcp-rpc.sh"
: "${SECMAN_E2E_ADMIN_NAME:?not set by the isolated runner}" "${SECMAN_E2E_ADMIN_PASS:?not set by the isolated runner}"
# The runner's own MCP key is bound to the admin only; this driver mints one bound to its fixture users.
unset SECMAN_MCP_KEY

TAG="$(openssl rand -hex 4)"
PASSWORD_SUFFIX="$(openssl rand -hex 8)"
PASSWORD="E2eTkt!${PASSWORD_SUFFIX}"   # generated per run; never stored
DEFENCE="cd-$TAG@e2e.test"; OWNER="own-$TAG@e2e.test"; OUTSIDER="out-$TAG@e2e.test"
ACCOUNT="$(printf '1%011d' $(( (RANDOM << 15) | RANDOM )))"
UNROUTABLE="000000000000"
COOKIES="$(umask 077 && mktemp)"
TICKET_IDS=()
FAILURES=0; PASSES=0

pass() { PASSES=$((PASSES + 1)); echo "ok   - $1"; }
fail() { FAILURES=$((FAILURES + 1)); echo "FAIL - $1" >&2; }
expect_eq() { if [[ "$2" == "$3" ]]; then pass "$1"; else fail "$1 (expected '$3', got '$2')"; fi; }
debug() { [[ "$VERBOSE" == true ]] && echo "     $*" >&2 || true; }

# Runs a tool as $1; prints the payload. A tool error is returned as "ERR <CODE>".
tool() {
    local who="$1" name="$2" args="$3" out
    if out="$(mcp_tool_as "$who" "$name" "$args" 2>&1)"; then printf '%s' "$out"; else printf 'ERR %s' "${out%%:*}"; fi
}
# One synthetic finding as JSON: <externalReference> and an optional account (default: the owner's).
ticket_json() {
    jq -nc --arg ref "$1" --arg acct "${2:-$ACCOUNT}" --arg tag "$TAG" '{externalReference:$ref, awsAccountId:$acct,
        title:("E2E finding " + $ref), severity:"HIGH", description:("Synthetic finding for run " + $tag),
        resources:[{type:"S3_BUCKET", identifier:("arn:aws:s3:::e2e-" + $ref)}]}'
}

API_STATUS=""; API_BODY=""
# Admin REST call: api METHOD PATH [json] sets API_STATUS and API_BODY. Call it directly, never inside $(...).
api() {
    local out; out="$(mktemp)"
    local args=(-sS -o "$out" -w '%{http_code}' -b "$COOKIES" -X "$1" "$BASE_URL$2")
    [[ -n "${3:-}" ]] && args+=(-H 'Content-Type: application/json' --data "$3")
    API_STATUS="$(curl "${args[@]}")"; API_BODY="$(cat "$out")"; rm -f "$out"
}

# EXIT trap: retires fixture tickets, removes temp files and turns assertion failures into exit 3.
teardown() {
    local rc=$?
    trap - EXIT
    set +e
    # Retire, never delete: close every fixture ticket still open. The runner drops the schema afterwards.
    for id in "${TICKET_IDS[@]:-}"; do
        [[ -n "$id" ]] || continue
        mcp_tool_as "$DEFENCE" set_cyberdef_ticket_status \
            "$(jq -nc --argjson id "$id" '{id:$id,toStatus:"CLOSED",comment:"E2E teardown"}')" >/dev/null 2>&1
    done
    rm -f "$COOKIES"; mcp_rpc_cleanup
    if (( FAILURES > 0 )); then echo "$FAILURES assertion(s) failed, $PASSES passed" >&2; exit 3; fi
    (( rc == 0 )) && echo "all $PASSES assertions passed"
    exit "$rc"
}
trap teardown EXIT

# ---- setup (admin REST) ------------------------------------------------------------
status="$(curl -sS -o /dev/null -w '%{http_code}' -c "$COOKIES" -H 'Content-Type: application/json' \
    -X POST "$BASE_URL/api/auth/login" \
    --data "$(jq -nc --arg u "$SECMAN_E2E_ADMIN_NAME" --arg p "$SECMAN_E2E_ADMIN_PASS" '{username:$u,password:$p}')")"
[[ "$status" == 200 ]] || { echo "admin login failed (HTTP $status)" >&2; exit 1; }
USER_IDS=()
for spec in "cd-$TAG|$DEFENCE|CYBERDEF" "own-$TAG|$OWNER|USER" "out-$TAG|$OUTSIDER|USER"; do
    IFS='|' read -r name email role <<<"$spec"
    api POST /api/users "$(jq -nc --arg u "$name" --arg e "$email" --arg p "$PASSWORD" --arg r "$role" \
        '{username:$u,email:$e,password:$p,roles:[$r]}')"
    [[ "$API_STATUS" =~ ^20 ]] || { echo "could not create $role user (HTTP $API_STATUS)" >&2; exit 1; }
    USER_IDS+=("$(jq -er '.id' <<<"$API_BODY")") || { echo "user response carried no id" >&2; exit 1; }
done
api POST /api/mcp/admin/api-keys "$(jq -nc --arg tag "$TAG" --argjson ids "$(printf '%s\n' "${USER_IDS[@]}" | jq -sc .)" \
    '{name:("ticket-e2e-" + $tag), delegationEnabled:true, allowedDelegationDomains:"@e2e.test",
      allowedDelegateUserIds:$ids, permissions:["TICKETS_SUBMIT","TICKETS_RESPOND"]}')"
[[ "$API_STATUS" == 201 ]] || { echo "could not create the MCP key (HTTP $API_STATUS)" >&2; exit 1; }
SECMAN_MCP_KEY="$(jq -er '.apiKey' <<<"$API_BODY")"; export SECMAN_MCP_KEY
mcp_rpc_init "$BASE_URL"
# The bulk endpoint takes the owner's email; POST /api/user-mappings maps the caller's own address.
api POST /api/user-mappings/bulk "$(jq -nc --arg e "$OWNER" --arg a "$ACCOUNT" '{mappings:[{email:$e,awsAccountId:$a}],dryRun:false}')"
[[ "$API_STATUS" =~ ^20 ]] || { echo "could not map the owner to the account (HTTP $API_STATUS)" >&2; exit 1; }
echo "fixtures: run $TAG, account $ACCOUNT"

# ---- 1. discovery ------------------------------------------------------------------
defender_tools="$(mcp_tools_list_as "$DEFENCE")"
for t in create_cyberdef_ticket create_cyberdef_tickets list_cyberdef_tickets get_cyberdef_ticket \
         get_cyberdef_ticket_updates set_cyberdef_ticket_status add_cyberdef_ticket_comment; do
    grep -qx "$t" <<<"$defender_tools" && pass "defence sees $t" || fail "defence does not see $t"
done
grep -Eqi 'ticket.*(delete|purge)|(delete|purge).*ticket' <<<"$defender_tools" \
    && fail "a ticket delete tool is exposed" || pass "no ticket delete tool is exposed"
owner_tools="$(mcp_tools_list_as "$OWNER")"
for t in list_my_security_tickets get_my_security_ticket update_my_security_ticket_status; do
    grep -qx "$t" <<<"$owner_tools" && pass "owner sees $t" || fail "owner does not see $t"
done

# ---- 2. create ---------------------------------------------------------------------
REF="e2e-$TAG-1"
dry="$(tool "$DEFENCE" create_cyberdef_ticket "$(jq -nc --argjson t "$(ticket_json "$REF")" '{ticket:$t,delivery:{dryRun:true}}')")"
expect_eq "dry run reports WOULD_CREATE" "$(jq -r .outcome <<<"$dry")" WOULD_CREATE
created="$(tool "$DEFENCE" create_cyberdef_ticket "$(jq -nc --argjson t "$(ticket_json "$REF")" '{ticket:$t}')")"
expect_eq "create reports CREATED" "$(jq -r .outcome <<<"$created")" CREATED
TICKET_ID="$(jq -r '.ticketId // empty' <<<"$created")"; KEY="$(jq -r '.ticketKey // empty' <<<"$created")"
[[ -n "$TICKET_ID" ]] || { echo "no ticket id returned: $created" >&2; exit 1; }
TICKET_IDS+=("$TICKET_ID")
expect_eq "the dry run stored nothing (the key was assigned only now)" "$([[ "$KEY" =~ ^CD-[0-9]{4}-[0-9]{6}$ ]] && echo yes)" yes
dup="$(tool "$DEFENCE" create_cyberdef_ticket "$(jq -nc --argjson t "$(ticket_json "$REF")" '{ticket:$t}')")"
expect_eq "same externalReference is a DUPLICATE" "$(jq -r .outcome <<<"$dup")" DUPLICATE
expect_eq "the duplicate returns the original key" "$(jq -r .ticketKey <<<"$dup")" "$KEY"
batch="$(tool "$DEFENCE" create_cyberdef_tickets "$(jq -nc --argjson a "$(ticket_json "e2e-$TAG-2")" \
    --argjson b "$(ticket_json "e2e-$TAG-3" "$UNROUTABLE")" '{tickets:[$a,$b]}')")"
expect_eq "batch: one created" "$(jq -r .created <<<"$batch")" 1
expect_eq "batch: one rejected" "$(jq -r .rejected <<<"$batch")" 1
expect_eq "batch: the unroutable account is refused" "$(jq -r '.results[1].errorCode' <<<"$batch")" UNROUTABLE_ACCOUNT
BATCH_ID="$(tool "$DEFENCE" get_cyberdef_ticket "$(jq -nc --arg r "e2e-$TAG-2" '{externalReference:$r}')" | jq -r '.ticket.id // empty')"
[[ -n "$BATCH_ID" ]] && TICKET_IDS+=("$BATCH_ID")

# ---- 3. query ----------------------------------------------------------------------
by_id="$(tool "$DEFENCE" get_cyberdef_ticket "$(jq -nc --argjson id "$TICKET_ID" '{id:$id}')")"
by_key="$(tool "$DEFENCE" get_cyberdef_ticket "$(jq -nc --arg k "$KEY" '{ticketKey:$k}')")"
by_ref="$(tool "$DEFENCE" get_cyberdef_ticket "$(jq -nc --arg r "$REF" '{externalReference:$r}')")"
expect_eq "get by key finds the same ticket" "$(jq -r .ticket.id <<<"$by_key")" "$TICKET_ID"
expect_eq "get by externalReference finds the same ticket" "$(jq -r .ticket.id <<<"$by_ref")" "$TICKET_ID"
expect_eq "a fresh ticket is OPEN" "$(jq -r .ticket.status <<<"$by_id")" OPEN
listed="$(tool "$DEFENCE" list_cyberdef_tickets "$(jq -nc --arg q "E2E finding e2e-$TAG" '{q:$q,size:50}')")"
expect_eq "list finds the two created tickets" "$(jq -r '.content | length' <<<"$listed")" 2
mine="$(tool "$OWNER" list_my_security_tickets "$(jq -nc --arg q "E2E finding e2e-$TAG" '{q:$q}')")"
expect_eq "the owner sees both tickets of the account" "$(jq -r '.content | length' <<<"$mine")" 2
expect_eq "an outsider cannot open the ticket" "$(tool "$OUTSIDER" get_my_security_ticket "$(jq -nc --argjson id "$TICKET_ID" '{id:$id}')")" "ERR NOT_FOUND"
expect_eq "an outsider sees no tickets" "$(tool "$OUTSIDER" list_my_security_tickets '{}' | jq -r '[.content[] | select(.id == '"$TICKET_ID"')] | length')" 0
refused="$(tool "$OUTSIDER" list_cyberdef_tickets '{}')"
# Refused by the permission layer ("No permission for tool") or by the role guard (FORBIDDEN), never served.
[[ "$refused" == "ERR No permission for tool"* || "$refused" == "ERR FORBIDDEN" ]] \
    && pass "a non-defender is refused the defender tools" || fail "a non-defender was not refused: $refused"
api GET "/api/security-tickets/$TICKET_ID/notifications"
expect_eq "mail was queued for the account owner" "$(jq -r --arg e "$OWNER" '[.[] | select(.recipientEmail == $e)] | length' <<<"$API_BODY")" 1

# ---- 4. retire ---------------------------------------------------------------------
version="$(jq -r .ticket.version <<<"$by_id")"
expect_eq "a stale expectedVersion is refused" \
    "$(tool "$DEFENCE" set_cyberdef_ticket_status "$(jq -nc --argjson id "$TICKET_ID" --argjson v "$((version + 7))" '{id:$id,toStatus:"CLOSED",expectedVersion:$v}')")" "ERR VERSION_CONFLICT"
closed="$(tool "$DEFENCE" set_cyberdef_ticket_status "$(jq -nc --argjson id "$TICKET_ID" --argjson v "$version" \
    '{id:$id,toStatus:"CLOSED",comment:"Finding withdrawn by Cyber Defence",expectedVersion:$v}')")"
expect_eq "defence closes the ticket" "$(jq -r .ticket.status <<<"$closed")" CLOSED
expect_eq "closing twice is an invalid transition" \
    "$(tool "$DEFENCE" set_cyberdef_ticket_status "$(jq -nc --argjson id "$TICKET_ID" '{id:$id,toStatus:"CLOSED"}')")" "ERR INVALID_TRANSITION"
expect_eq "the owner must explain a reopen" \
    "$(tool "$OWNER" update_my_security_ticket_status "$(jq -nc --argjson id "$TICKET_ID" '{id:$id,toStatus:"OPEN"}')")" "ERR COMMENT_REQUIRED"
reopened="$(tool "$OWNER" update_my_security_ticket_status "$(jq -nc --argjson id "$TICKET_ID" '{id:$id,toStatus:"OPEN",comment:"Still exposed"}')")"
expect_eq "the owner reopens with a reason" "$(jq -r .ticket.status <<<"$reopened")" OPEN
tool "$OWNER" add_cyberdef_ticket_comment "$(jq -nc --argjson id "$TICKET_ID" '{id:$id,comment:"Working on it"}')" >/dev/null
owner_closed="$(tool "$OWNER" update_my_security_ticket_status "$(jq -nc --argjson id "$TICKET_ID" '{id:$id,toStatus:"CLOSED",comment:"Public access removed"}')")"
expect_eq "the owner closes with a note" "$(jq -r .ticket.status <<<"$owner_closed")" CLOSED
final="$(tool "$DEFENCE" get_cyberdef_ticket "$(jq -nc --argjson id "$TICKET_ID" '{id:$id}')")"
expect_eq "the closed ticket is still readable" "$(jq -r .ticket.ticketKey <<<"$final")" "$KEY"
expect_eq "its history keeps every status change" "$(jq -r '[.events[] | select(.eventType == "STATUS_CHANGED")] | length' <<<"$final")" 3
expect_eq "closedAt is set" "$([[ "$(jq -r '.closedAt // empty' <<<"$final")" != "" ]] && echo yes)" yes
expect_eq "closed tickets are listed under CLOSED" \
    "$(tool "$DEFENCE" list_cyberdef_tickets "$(jq -nc --arg q "$KEY" '{q:$q,status:["CLOSED"]}')" | jq -r '.content | length')" 1
expect_eq "and not under OPEN" \
    "$(tool "$DEFENCE" list_cyberdef_tickets "$(jq -nc --arg q "$KEY" '{q:$q,status:["OPEN"]}')" | jq -r '.content | length')" 0

# ---- 5. converse: the update feed --------------------------------------------------
sleep 6   # the feed withholds events younger than 5 s
cursor="$(( $(jq -r '.events[0].id' <<<"$final") - 1 ))"
seen=(); more=true
while [[ "$more" == true ]]; do
    page="$(tool "$DEFENCE" get_cyberdef_ticket_updates "$(jq -nc --argjson c "$cursor" '{sinceEventId:$c,limit:3}')")"
    while IFS= read -r eid; do seen+=("$eid"); done < <(jq -r --argjson id "$TICKET_ID" '.events[] | select(.ticketId == $id) | .id' <<<"$page")
    cursor="$(jq -r .nextCursor <<<"$page")"; more="$(jq -r .hasMore <<<"$page")"
done
expect_eq "the feed delivered every event of the ticket" "${#seen[@]}" "$(jq -r '.events | length' <<<"$final")"
expect_eq "in id order" "$(printf '%s\n' "${seen[@]}" | sort -n | tr '\n' ' ')" "$(printf '%s\n' "${seen[@]}" | tr '\n' ' ')"
