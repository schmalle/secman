#!/usr/bin/env bash
# Use case 3: close a ticket, with a reason. Documentation: docs/cyberdef-ticket-scripts/close.md
set -euo pipefail

SCRIPT_PATH="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/$(basename "${BASH_SOURCE[0]}")"
ORIGINAL_ARGS=("$@")
# shellcheck source=lib.sh
source "$(dirname "$SCRIPT_PATH")/lib.sh"

usage() {
    cat <<'USAGE'
Usage: scripts/cyberdef/ticket-close.sh (--id N | --key CD-YYYY-NNNNNN) --comment TEXT [options]

Moves an OPEN ticket to CLOSED. The comment is required and becomes part of the ticket's
activity history. SecMan mails the ticket's recipients about the closure.

  --id N               ticket id
  --key KEY            ticket key; looked up first (one extra read call) to find the id
  --comment TEXT       why the ticket is closed                                     (required)
  --expected-version N fail with VERSION_CONFLICT if the ticket changed since you read it
  --dry-run            check the change and show who would be mailed; change nothing
  --owner              act as an account owner (update_my_security_ticket_status)
  --as EMAIL           delegated user (default: SECMAN_CYBERDEF_EMAIL, then SECMAN_ADMIN_EMAIL)
  --print-request      print the MCP request and exit; no network, no credentials needed
                       (with --key it prints the lookup request, as the id is not known yet)
  --secrets            pass|aws: where missing credentials come from (default pass)
  -h, --help

Exit codes: 0 ok, 1 error (message starts with the error code), 2 usage.
USAGE
}

ID="" KEY="" COMMENT="" VERSION="" DRY=false OWNER=false
while [[ $# -gt 0 ]]; do
    case "$1" in
        --id) ID="${2:?--id needs a value}"; shift 2 ;;
        --key) KEY="${2:?--key needs a value}"; shift 2 ;;
        --comment) COMMENT="${2:?--comment needs a value}"; shift 2 ;;
        --expected-version) VERSION="${2:?--expected-version needs a value}"; shift 2 ;;
        --dry-run) DRY=true; shift ;;
        --owner) OWNER=true; shift ;;
        --as) DELEGATE_EMAIL="${2:?--as needs a value}"; shift 2 ;;
        --print-request) PRINT_REQUEST=true; shift ;;
        -h|--help) usage; exit 0 ;;
        *) echo "Unknown option: $1" >&2; usage >&2; exit 2 ;;
    esac
done
[[ -n "$ID" || -n "$KEY" ]] || usage_error "Give --id or --key"
[[ -z "$ID" || -z "$KEY" ]] || usage_error "Give --id or --key, not both"
[[ -z "$ID" || "$ID" =~ ^[0-9]+$ ]] || usage_error "--id must be a number"
[[ -z "$VERSION" || "$VERSION" =~ ^[0-9]+$ ]] || usage_error "--expected-version must be a number"
[[ -n "$COMMENT" ]] || usage_error "--comment is required: say why the ticket is closed"

GET_TOOL=get_cyberdef_ticket STATUS_TOOL=set_cyberdef_ticket_status
if [[ "$OWNER" == true ]]; then GET_TOOL=get_my_security_ticket STATUS_TOOL=update_my_security_ticket_status; fi

require_tools
ensure_credentials "$SCRIPT_PATH" "${ORIGINAL_ARGS[@]}"

LOOKUP="$(jq -nc --arg k "$KEY" '{ticketKey: $k}')"
if [[ "$PRINT_REQUEST" == true ]]; then
    if [[ -n "$KEY" ]]; then print_request "$GET_TOOL" "$LOOKUP"; exit 0; fi
fi

if [[ -n "$KEY" ]]; then
    DETAIL="$(mcp_call "$GET_TOOL" "$LOOKUP")" || exit 1
    ID="$(jq -r '.ticket.id' <<<"$DETAIL")"
    echo "Resolved $KEY to ticket id $ID" >&2
fi

ARGUMENTS="$(jq -nc --argjson i "$ID" --arg c "$COMMENT" --arg v "$VERSION" --argjson d "$DRY" '
    {id: $i, toStatus: "CLOSED", comment: $c}
    + (if $v != "" then {expectedVersion: ($v | tonumber)} else {} end) + (if $d then {dryRun: true} else {} end)')"
[[ "$PRINT_REQUEST" != true ]] || { print_request "$STATUS_TOOL" "$ARGUMENTS"; exit 0; }
mcp_call "$STATUS_TOOL" "$ARGUMENTS" | jq .
