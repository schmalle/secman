#!/usr/bin/env bash
# Account tickets over the REST API (/api/security-tickets): role matrix, validation, dry run,
# idempotency, batch, routing, visibility through mapping/workgroup/sharing, workflow,
# filters, counts, mail outbox and the absence of any delete path.
#
# Mutating: run only through the isolated runner:
#   ./scripts/test/run-isolated-e2e.sh -- ./scripts/test/test-e2e-ticket-rest.sh
#
# The rate-limit and override-domain checks run only when the backend was started with
# CYBERDEF_MAX_TICKETS_PER_HOUR <= 50 and CYBERDEF_RECIPIENT_OVERRIDE_DOMAINS set
# (test-ticket-suite.sh does both); otherwise they are reported as skipped.
#
# Exit codes: 0 all passed, 1 setup error, 2 not isolated, 3 assertion failed.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
case "${1:-}" in
    --help|-h) sed -n '2,14p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 0 ;;
    "") ;;
    *) echo "Unknown option: $1" >&2; exit 2 ;;
esac
# shellcheck source=lib/ticket-e2e.sh
source "$SCRIPT_DIR/lib/ticket-e2e.sh"
ticket_e2e_init

T=/api/security-tickets
ACCOUNT="$(new_account)"
OTHER_ACCOUNT="$(new_account)"
UNOWNED="000000000000"

for spec in DEFENCE:CYBERDEF OWNER:USER MEMBER:USER SHARED:USER OUTSIDER:USER CHAMPION:SECCHAMPION LIMITED:CYBERDEF; do
    make_user "${spec%:*}" "${spec#*:}"
    login "${spec%:*}"
done
map_account "$OWNER_EMAIL" "$ACCOUNT"
map_account "$OUTSIDER_EMAIL" "$OTHER_ACCOUNT"
echo "fixtures: run $TAG, account $ACCOUNT"

# finding <reference> [jq patch] -> ticket JSON for the fixture account
finding() {
    jq -nc --arg ref "$1" --arg acct "$ACCOUNT" '{externalReference:$ref, awsAccountId:$acct,
        title:("REST finding " + $ref), severity:"HIGH", description:"Synthetic finding"}' | jq -c "${2:-.}"
}
# submit <who> <ticket json> [delivery json]
submit() { api "$1" POST $T "$(jq -nc --argjson t "$2" --argjson d "${3:-null}" '{ticket:$t} + (if $d then {delivery:$d} else {} end)')"; }
# move <who> <id> <OPEN|CLOSED> [comment] [expectedVersion] [dryRun]
move() {
    api "$1" POST "$T/$2/transitions" "$(jq -nc --arg to "$3" --arg c "${4:-}" --arg v "${5:-}" --argjson d "${6:-false}" \
        '{toStatus:$to, dryRun:$d} + (if $c != "" then {comment:$c} else {} end)
         + (if $v != "" then {expectedVersion:($v|tonumber)} else {} end)')"
}
total_for_account() { api admin GET "$T?accountId=$ACCOUNT"; json_field .totalElements; }

# ---- 1. authentication and submit roles --------------------------------------------
api anon GET $T;               expect_status "anonymous cannot list tickets" 401
submit anon "$(finding x)";    expect_status "anonymous cannot submit" 401
for who in OWNER OUTSIDER CHAMPION; do
    submit "$who" "$(finding x)";                    expect_status "$who cannot submit" 403
    api "$who" POST $T/batch "{\"tickets\":[$(finding x)]}"; expect_status "$who cannot batch submit" 403
    api "$who" GET $T/meta;                          expect_status "$who cannot read the submit rules" 403
    api "$who" GET "$T/accounts?q=$ACCOUNT";         expect_status "$who cannot search accounts" 403
done
expect_eq "refused submissions stored nothing" "$(total_for_account)" 0

api DEFENCE GET $T/meta
expect_status "defence reads the submit rules" 200
expect_jq "meta carries the HIGH SLA of 7 days" '.severities[] | select(.name == "HIGH") | .slaDays == 7'
MAX_PER_HOUR="$(json_field .maxTicketsPerHour)"
OVERRIDE_DOMAIN="$(json_field '.recipientOverrideDomains[0] // empty')"
api DEFENCE GET "$T/accounts?q=$ACCOUNT"
expect_jq "the account picker shows the account as routable" ".[0].awsAccountId == \"$ACCOUNT\" and .[0].routable and .[0].recipientCount == 1"
expect_jq "the account picker leaks no address" 'tostring | contains("@") | not'

# ---- 2. validation -------------------------------------------------------------------
submit DEFENCE '{}'
expect_status "an empty ticket is rejected" 400
for field in awsAccountId title severity description; do
    expect_jq "the missing $field is named" ".errors | map(.field) | index(\"$field\") != null"
done
check_invalid() {   # label, jq patch, field prefix, code
    submit DEFENCE "$(finding "bad-$TAG" "$2")"
    expect_jq "$1" ".outcome == \"REJECTED\" and any(.errors[]; (.field | startswith(\"$3\")) and .code == \"$4\")"
}
check_invalid "a short account id is invalid"     '.awsAccountId="123"'                    awsAccountId INVALID
check_invalid "an unknown severity is invalid"    '.severity="URGENT"'                     severity     INVALID
check_invalid "a 201 character title is too long" '.title=("a" * 201)'                     title        TOO_LONG
check_invalid "a past due date is refused"        '.dueAt="2020-01-01T00:00:00Z"'          dueAt        NOT_FUTURE
check_invalid "a malformed CVE is refused"        '.cves=["CVE-1"]'                        cves         INVALID
check_invalid "a plain http link is refused"      '.references=["http://x.example"]'       references   INVALID
check_invalid "an ARN of another account is refused" \
    ".resources=[{identifier:\"arn:aws:ec2:eu-central-1:$OTHER_ACCOUNT:instance/i-1\"}]" resources ACCOUNT_MISMATCH
submit DEFENCE "$(finding "bad-$TAG" '.dueAt=((now + 30*86400) | todate)')"
expect_jq "a due date may not exceed the severity SLA" '.outcome == "REJECTED" and any(.errors[]; .field == "dueAt")'
expect_eq "invalid submissions stored nothing" "$(total_for_account)" 0

# ---- 3. dry run, create, duplicate -------------------------------------------------
FULL="$(finding "full-$TAG" ".severity=\"CRITICAL\" | .recommendedAction=\"Rotate keys\" | .cves=[\"CVE-2026-12345\"]
    | .references=[\"https://advisories.example.test/1\"] | .sourceSystem=\"e2e\"
    | .resources=[{identifier:\"arn:aws:ec2:eu-central-1:$ACCOUNT:instance/i-0abc\"}]")"
submit DEFENCE "$FULL" '{"dryRun":true}'
expect_status "a dry run answers 200" 200
expect_jq "the dry run names the owner" ".outcome == \"WOULD_CREATE\" and .recipients == [\"$OWNER_EMAIL\"]"
expect_eq "the dry run stored nothing" "$(total_for_account)" 0
submit DEFENCE "$FULL"
expect_status "create answers 201" 201
expect_jq "create returns a CD key" '.outcome == "CREATED" and (.ticketKey | test("^CD-[0-9]{4}-[0-9]{6}$"))'
ID="$(json_field .ticketId)"; KEY="$(json_field .ticketKey)"
submit DEFENCE "$FULL"
expect_status "a resubmission answers 200" 200
expect_jq "a resubmission is a DUPLICATE of the same ticket" ".outcome == \"DUPLICATE\" and .ticketId == $ID"
api DEFENCE GET "$T/$ID"
expect_jq "the ARN supplied type and region" '.resources[0].type == "EC2_INSTANCE" and .resources[0].region == "eu-central-1"'
expect_jq "the evidence is stored" '.cves == ["CVE-2026-12345"] and (.references | length) == 1 and .recommendedAction == "Rotate keys"'
expect_jq "a CRITICAL ticket is due in about 2 days" '(.ticket.dueAt | sub("\\.[0-9]+";"") | fromdate) - now | . > 86400 and . < 2*86400+60'
submit DEFENCE "$(finding "info-$TAG" '.severity="INFO"')"
expect_jq "an INFO ticket has no default due date" '.outcome == "CREATED" and .dueAt == null'

# ---- 4. batch and routing -----------------------------------------------------------
api DEFENCE POST $T/batch '{"tickets":[]}';  expect_status "an empty batch is refused" 400
api DEFENCE POST $T/batch "$(jq -nc --argjson t "$(finding big)" '{tickets:[range(101) | $t]}')"
expect_status "101 tickets are refused" 400
BATCH="$(jq -nc --argjson a "$(finding "batch-$TAG")" --argjson b "$(finding "full-$TAG")" \
    --argjson c "$(finding "unowned-$TAG" ".awsAccountId=\"$UNOWNED\"")" '{tickets:[$a,$b,$c]}')"
api DEFENCE POST $T/batch "$BATCH"
expect_status "a mixed batch answers 200" 200
expect_jq "batch: one created, one duplicate, one rejected" '.created == 1 and .duplicates == 1 and .rejected == 1'
expect_jq "batch: the unowned account is unroutable" '.results[2].errorCode == "UNROUTABLE_ACCOUNT"'
submit DEFENCE "$(finding "unowned1-$TAG" ".awsAccountId=\"$UNOWNED\"")"
expect_status "an unowned account answers 422" 422
submit DEFENCE "$(finding "unowned2-$TAG" ".awsAccountId=\"$UNOWNED\"")" '{"allowUnrouted":true}'
expect_jq "allowUnrouted creates it with nobody mailed" '.outcome == "CREATED" and .recipientCount == 0'
submit DEFENCE "$(finding "override-$TAG")" '{"recipients":["stranger@not-allowed.example"]}'
expect_status "an unknown recipient on a foreign domain answers 422" 422
expect_jq "the refused recipient field is named" '.errorCode == "RECIPIENT_NOT_ALLOWED" and any(.errors[]; .field == "delivery.recipients[0]")'
submit DEFENCE "$(finding "override-$TAG")" "{\"recipients\":[\"$OUTSIDER_EMAIL\"]}"
expect_jq "a known address replaces the owners" ".outcome == \"CREATED\" and .recipientsOverridden and .recipients == [\"$OUTSIDER_EMAIL\"]"
api OUTSIDER GET "$T/$(json_field .ticketId)"; expect_status "being mailed grants no access" 404
if [[ -n "$OVERRIDE_DOMAIN" ]]; then
    submit DEFENCE "$(finding "domain-$TAG")" "{\"recipients\":[\"soc@$OVERRIDE_DOMAIN\"],\"dryRun\":true}"
    expect_jq "an allowlisted domain may be mailed" '.outcome == "WOULD_CREATE"'
else
    skip "override domain allowlist (backend started without one)"
fi

# ---- 5. visibility --------------------------------------------------------------------
for who in DEFENCE CHAMPION OWNER admin; do
    api "$who" GET "$T/$ID"; expect_status "$who can read the ticket" 200
done
for who in OUTSIDER MEMBER SHARED; do
    api "$who" GET "$T/$ID";  expect_status "$who cannot read it yet" 404
done
api OUTSIDER GET "$T/$ID";                              expect_jq "the refusal does not echo the ticket" "tostring | contains(\"$KEY\") | not"
api OUTSIDER POST "$T/$ID/comments" '{"comment":"hi"}'; expect_status "an outsider cannot comment" 404
move OUTSIDER "$ID" CLOSED "nope";                      expect_status "an outsider cannot close" 404
api OUTSIDER GET "$T?accountId=$ACCOUNT";               expect_jq "filtering by a foreign account returns nothing" '.totalElements == 0'
api DEFENCE GET "$T/999999999";                          expect_status "an unknown id is 404" 404

api admin POST /api/workgroups "{\"name\":\"tickets-$TAG\"}"
[[ "$API_STATUS" =~ ^20 ]] || die "could not create a workgroup (HTTP $API_STATUS)"
WG="$(json_field .id)"
api admin POST "/api/workgroups/$WG/users" "{\"userIds\":[$MEMBER_ID]}";     [[ "$API_STATUS" =~ ^20 ]] || die "could not add the member (HTTP $API_STATUS)"
api admin POST "/api/workgroups/$WG/aws-accounts" "{\"awsAccountId\":\"$ACCOUNT\"}"; [[ "$API_STATUS" =~ ^20 ]] || die "could not grant the account (HTTP $API_STATUS)"
api MEMBER GET "$T/$ID"; expect_status "a workgroup account grant gives access" 200
submit DEFENCE "$(finding "wg-$TAG")" '{"dryRun":true}'
expect_jq "workgroup members are mailed too" ".recipients | sort == ([\"$MEMBER_EMAIL\",\"$OWNER_EMAIL\"] | sort)"

api admin POST /api/aws-account-sharing "{\"sourceUserId\":$OWNER_ID,\"targetUserId\":$SHARED_ID}"
[[ "$API_STATUS" =~ ^20 ]] || die "could not share the account (HTTP $API_STATUS)"
SHARE="$(json_field .id)"
api SHARED GET "$T/$ID"; expect_status "a received account sharing gives access" 200
api admin DELETE "/api/aws-account-sharing/$SHARE"
api SHARED GET "$T/$ID"; expect_status "revoking the sharing removes access at once" 404

# ---- 6. workflow -----------------------------------------------------------------------
api OWNER GET "$T/$ID"
expect_jq "the owner is offered close, with a comment required" '.allowedTransitions == ["CLOSED"] and .commentRequiredFor == ["CLOSED"] and .canComment and (.canManageDelivery | not)'
VERSION="$(json_field .ticket.version)"
move OWNER "$ID" CLOSED;                 expect_status "the owner must say what was done" 400
expect_jq "with COMMENT_REQUIRED" '.error == "COMMENT_REQUIRED"'
move OWNER "$ID" DONE "x";               expect_status "an unknown target status is refused" 400
move OWNER "$ID" CLOSED "fixed" "" true
expect_jq "a dry-run close previews the move" '.toStatus == "CLOSED" and .actingAs == "OWNER"'
api OWNER GET "$T/$ID";                  expect_jq "and changes nothing" '.ticket.status == "OPEN"'
move OWNER "$ID" CLOSED "Key rotated" $((VERSION + 7)); expect_status "a stale version is a conflict" 409
move OWNER "$ID" CLOSED "Key rotated" "$VERSION";       expect_status "the owner closes" 200
expect_jq "closedAt is set" '.ticket.status == "CLOSED" and .closedAt != null'
move OWNER "$ID" CLOSED "again";         expect_status "closing twice is refused" 409
move DEFENCE "$ID" OPEN;                 expect_status "reopening needs a reason" 400
move DEFENCE "$ID" OPEN "Still exposed" "" true
expect_jq "a defence reopen would mail the owner" ".wouldNotify | index(\"$OWNER_EMAIL\") != null"
move DEFENCE "$ID" OPEN "Still exposed"; expect_jq "defence reopens" '.ticket.status == "OPEN" and .closedAt == null'
move CHAMPION "$ID" CLOSED;              expect_status "a security champion answers as owner, so needs a comment" 400
move DEFENCE "$ID" CLOSED;               expect_status "defence may close without a comment" 200
api OWNER POST "$T/$ID/comments" '{"comment":"Noted"}';  expect_status "a closed ticket still takes comments" 200
expect_jq "the history keeps every step in order" \
    '[.events[].eventType] == ["CREATED","STATUS_CHANGED","STATUS_CHANGED","STATUS_CHANGED","COMMENT"]'
api OWNER POST "$T/$ID/comments" '{"comment":"  "}';      expect_status "a blank comment is refused" 400
api OWNER POST "$T/$ID/comments" "$(jq -nc '{comment:("a" * 4001)}')"; expect_status "a 4001 character comment is refused" 400

# ---- 7. lists, filters, counts -------------------------------------------------------
api OWNER GET "$T?status=CLOSED";          expect_jq "status filter CLOSED" "[.content[].id] == [$ID]"
api OWNER GET "$T?status=OPEN";            expect_jq "status filter OPEN leaves it out" "[.content[].id] | index($ID) == null"
api OWNER GET "$T?severity=CRITICAL,INFO"; expect_jq "comma separated severity filter" '.totalElements == 2'
api OWNER GET "$T?q=$KEY";                 expect_jq "search by key" "[.content[].id] == [$ID]"
api OWNER GET "$T?q=%25";                  expect_jq "a percent sign is searched literally" '.totalElements == 0'
api DEFENCE GET "$T?createdByMe=true&size=1000"; expect_jq "page size is clamped to 200" '.size == 200 and .totalElements >= 5'
api DEFENCE GET "$T?size=1&page=1&createdByMe=true"; expect_jq "paging returns the second page" '.page == 1 and (.content | length) == 1'
api OWNER GET "$T?status=DONE";            expect_status "an unknown status filter is refused" 400
api OWNER GET "$T?updatedSince=yesterday"; expect_status "a malformed updatedSince is refused" 400
api OWNER GET "$T?sort=description%3Bdrop"; expect_status "an unknown sort key is harmless" 200
api OWNER GET $T/summary
expect_jq "the counts add up" '.total == .open + .closed and .closed == 1 and .overdue == 0'
api DEFENCE GET "$T?q=batch-$TAG";          OPEN_ID="$(json_field '.content[0].id')"
[[ "$OPEN_ID" =~ ^[0-9]+$ ]] || die "the batch ticket was not found by title"
isolated_sql "UPDATE cyberdef_ticket SET due_at = UTC_TIMESTAMP(6) - INTERVAL 1 DAY WHERE id = $OPEN_ID"
api OWNER GET "$T?overdue=true";           expect_jq "the overdue filter finds the late ticket" "[.content[].id] == [$OPEN_ID] and .content[0].overdue"
api OWNER GET $T/summary;                  expect_jq "and it is counted" '.overdue == 1'

# ---- 8. mail outbox ---------------------------------------------------------------------
for who in OWNER CHAMPION; do
    api "$who" GET "$T/$ID/notifications";         expect_status "$who cannot see delivery state" 403
    api "$who" POST "$T/$ID/notifications/resend"; expect_status "$who cannot resend" 403
done
for _ in $(seq 1 30); do
    api DEFENCE GET "$T/$ID/notifications"
    jq -e 'length > 0 and all(.[]; .status == "SENT")' >/dev/null <<<"$API_BODY" && break
    sleep 1
done
expect_jq "every mail of the ticket reached the SMTP sink" 'length > 0 and all(.[]; .status == "SENT")'
expect_jq "the owner was mailed" "any(.[]; .recipientEmail == \"$OWNER_EMAIL\")"
api DEFENCE POST "$T/$ID/notifications/resend"; expect_jq "resend touches only failed mail" '.attempted == 0'

# ---- 9. no delete, rate limit --------------------------------------------------------------
for who in admin DEFENCE; do
    api "$who" DELETE "$T/$ID"
    [[ "$API_STATUS" =~ ^(404|405)$ ]] && pass "$who has no DELETE on a ticket" || fail "DELETE answered HTTP $API_STATUS"
done
api DEFENCE GET "$T/$ID"; expect_status "the ticket is still there" 200
if (( MAX_PER_HOUR <= 50 )); then
    api LIMITED POST $T/batch "$(jq -nc --argjson t "$(finding x 'del(.externalReference)')" --argjson n "$MAX_PER_HOUR" '{tickets:[range($n) | $t],delivery:{dryRun:true}}')"
    submit LIMITED "$(finding "budget-$TAG")" '{"dryRun":true}'; expect_jq "dry runs do not use up the budget" '.outcome == "WOULD_CREATE"'
    api LIMITED POST $T/batch "$(jq -nc --argjson t "$(finding x 'del(.externalReference)')" --argjson n "$MAX_PER_HOUR" '{tickets:[range($n) | $t]}')"
    expect_jq "the hourly budget can be used up" ".created == $MAX_PER_HOUR"
    submit LIMITED "$(finding "over-$TAG")";                    expect_status "the next ticket is rate limited" 429
    submit LIMITED "$(finding "over-$TAG")" '{"dryRun":true}'
    expect_jq "a dry run reports the same limit" '.outcome == "REJECTED" and .errorCode == "RATE_LIMITED"'
else
    skip "hourly rate limit (limit is $MAX_PER_HOUR)"
fi
