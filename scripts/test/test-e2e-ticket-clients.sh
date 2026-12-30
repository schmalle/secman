#!/usr/bin/env bash
# The shell clients in scripts/cyberdef/ against a real backend: submit, batch, list, get,
# close, retire, reopen, comment, update feed and the smoke check, with their exit codes.
# cyberdef-scripts-test.sh covers the same scripts against a stub; this proves they still
# match the live MCP contract.
#
# Mutating: run only through the isolated runner:
#   ./scripts/test/run-isolated-e2e.sh -- ./scripts/test/test-e2e-ticket-clients.sh
#
# Exit codes: 0 all passed, 1 setup error, 2 not isolated, 3 assertion failed.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
case "${1:-}" in
    --help|-h) sed -n '2,11p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 0 ;;
    "") ;;
    *) echo "Unknown option: $1" >&2; exit 2 ;;
esac
# shellcheck source=lib/ticket-e2e.sh
source "$SCRIPT_DIR/lib/ticket-e2e.sh"
ticket_e2e_init

CLIENTS="$SCRIPT_DIR/../cyberdef"
ACCOUNT="$(new_account)"
make_user DEFENCE CYBERDEF
make_user OWNER USER
map_account "$OWNER_EMAIL" "$ACCOUNT"
mint_ticket_key DEFENCE OWNER
export SECMAN_BACKEND_URL="$BASE_URL"
unset SECMAN_CYBERDEF_EMAIL

OUT=""; ERR=""; RC=0
# run <script> <delegated email> [args...] sets OUT, ERR and RC
run() {
    local script="$1" as="$2"; shift 2
    RC=0
    OUT="$("$CLIENTS/$script" "$@" --as "$as" 2>"$WORK_DIR/err")" || RC=$?
    ERR="$(cat "$WORK_DIR/err")"
}
expect_rc() { if [[ "$RC" == "$2" ]]; then pass "$1"; else fail "$1 (exit $RC, expected $2: ${ERR:0:300})"; fi; }
FIND=(--account "$ACCOUNT" --severity HIGH --title "Client finding $TAG" --description "Synthetic" --ref "cli-$TAG")

run send-ticket.sh "$DEFENCE_EMAIL" "${FIND[@]}" --dry-run
expect_rc "send-ticket --dry-run exits 0" 0
expect_jq "and reports WOULD_CREATE" '.outcome == "WOULD_CREATE"' "$OUT"
run ticket-create.sh "$DEFENCE_EMAIL" "${FIND[@]}"
expect_rc "ticket-create exits 0" 0
expect_jq "and creates the ticket" '.outcome == "CREATED"' "$OUT"
ID="$(jq -r .ticketId <<<"$OUT")"; KEY="$(jq -r .ticketKey <<<"$OUT")"
[[ "$ID" =~ ^[0-9]+$ ]] || die "no ticket id from ticket-create: $OUT $ERR"
run send-ticket.sh "$DEFENCE_EMAIL" --account "$ACCOUNT" --severity HIGH --title bad --description d --due 2020-01-01T00:00:00Z
expect_rc "a rejected ticket exits 3" 3

jq -nc --arg a "$ACCOUNT" --arg tag "$TAG" '[range(2) | {externalReference:"cli-b\(.)-\($tag)", awsAccountId:$a,
    title:"Batch \(.)", severity:"LOW", description:"Synthetic"}]' > "$WORK_DIR/tickets.json"
run send-tickets.sh "$DEFENCE_EMAIL" --file "$WORK_DIR/tickets.json"
expect_rc "send-tickets exits 0" 0
expect_jq "and creates both" '[.[] | select(.outcome == "CREATED")] | length == 2' "$(jq -sc . <<<"$OUT")"

run ticket-status.sh "$DEFENCE_EMAIL" get --ref "cli-$TAG"
expect_jq "ticket-status get finds it by reference" ".ticket.id == $ID" "$OUT"
run ticket-status.sh "$DEFENCE_EMAIL" list --account "$ACCOUNT"
expect_jq "ticket-status list shows all three" '.totalElements == 3' "$OUT"
run ticket-list-open.sh "$OWNER_EMAIL" --owner --json
expect_jq "ticket-list-open --owner lists the owner's tickets" '.totalElements == 3' "$OUT"
run ticket-list-open.sh "$DEFENCE_EMAIL" --account "$ACCOUNT"
[[ "$RC" == 0 && "$OUT" == *"$KEY"* ]] && pass "ticket-list-open prints a table with the key" || fail "table lacks $KEY: $ERR"

run ticket-close.sh "$OWNER_EMAIL" --key "$KEY" --owner --comment "Fixed"
expect_rc "ticket-close --owner by key exits 0" 0
expect_jq "and closes" '.ticket.status == "CLOSED"' "$OUT"
run ticket-status.sh "$DEFENCE_EMAIL" close --id "$ID"
expect_rc "closing a closed ticket exits 1" 1
[[ "$ERR" == *INVALID_TRANSITION* ]] && pass "with INVALID_TRANSITION" || fail "unexpected error: $ERR"
run my-tickets.sh "$OWNER_EMAIL" reopen --id "$ID" --comment "Came back"
expect_jq "my-tickets reopens" '.ticket.status == "OPEN"' "$OUT"
run my-tickets.sh "$OWNER_EMAIL" comment --id "$ID" --comment "Working on it"
expect_rc "my-tickets comment exits 0" 0
run ticket-delete.sh "$DEFENCE_EMAIL" --id "$ID" --reason "raised in error"
expect_rc "ticket-delete exits 0" 0
run my-tickets.sh "$OWNER_EMAIL" get --id "$ID"
expect_jq "the retired ticket stays readable with the reason" \
    '.ticket.status == "CLOSED" and any(.events[]; .comment == "Retired: raised in error")' "$OUT"

sleep 6   # the feed withholds events younger than 5 s
run ticket-updates.sh "$DEFENCE_EMAIL" --state "$WORK_DIR/cursor" --since 0 --limit 2
expect_rc "ticket-updates exits 0" 0
expect_jq "and pages through the whole history of the ticket" \
    "[.[] | select(.ticketId == $ID) | .eventType] == [\"CREATED\",\"STATUS_CHANGED\",\"STATUS_CHANGED\",\"COMMENT\",\"STATUS_CHANGED\"]" "$(jq -sc . <<<"$OUT")"
run ticket-updates.sh "$DEFENCE_EMAIL" --state "$WORK_DIR/cursor"
expect_eq "a second read from the stored cursor is empty" "$OUT" ""
run ticket-smoke.sh "$DEFENCE_EMAIL" --account "$ACCOUNT"
expect_rc "ticket-smoke passes" 0
