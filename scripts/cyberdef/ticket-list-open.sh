#!/usr/bin/env bash
# Use case 2: list the OPEN tickets. Documentation: docs/cyberdef-ticket-scripts/list-open.md
set -euo pipefail

SCRIPT_PATH="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/$(basename "${BASH_SOURCE[0]}")"
ORIGINAL_ARGS=("$@")
# shellcheck source=lib.sh
source "$(dirname "$SCRIPT_PATH")/lib.sh"

usage() {
    cat <<'USAGE'
Usage: scripts/cyberdef/ticket-list-open.sh [options]

Lists tickets whose status is OPEN, newest page first, as a table.

  --account ID         only this 12-digit AWS account
  --overdue            only OPEN tickets past their due date
  --page N             page number, starting at 0 (default 0)
  --size N             tickets per page (default 50)
  --json               print the raw MCP page instead of the table
  --owner              act as an account owner (list_my_security_tickets) instead of Cyber Defence
  --as EMAIL           delegated user (default: SECMAN_CYBERDEF_EMAIL, then SECMAN_ADMIN_EMAIL)
  --print-request      print the MCP request and exit; no network, no credentials needed
  --secrets            pass|aws: where missing credentials come from (default pass)
  -h, --help

Exit codes: 0 ok, 1 error, 2 usage.
USAGE
}

ACCOUNT="" OVERDUE=false PAGE=0 SIZE=50 RAW=false TOOL=list_cyberdef_tickets
while [[ $# -gt 0 ]]; do
    case "$1" in
        --account) ACCOUNT="${2:?--account needs a value}"; shift 2 ;;
        --overdue) OVERDUE=true; shift ;;
        --page) PAGE="${2:?--page needs a value}"; shift 2 ;;
        --size) SIZE="${2:?--size needs a value}"; shift 2 ;;
        --json) RAW=true; shift ;;
        --owner) TOOL=list_my_security_tickets; shift ;;
        --as) DELEGATE_EMAIL="${2:?--as needs a value}"; shift 2 ;;
        --print-request) PRINT_REQUEST=true; shift ;;
        -h|--help) usage; exit 0 ;;
        *) echo "Unknown option: $1" >&2; usage >&2; exit 2 ;;
    esac
done
[[ -z "$ACCOUNT" || "$ACCOUNT" =~ ^[0-9]{12}$ ]] || usage_error "--account must be 12 digits"
[[ "$PAGE" =~ ^[0-9]+$ && "$SIZE" =~ ^[0-9]+$ ]] || usage_error "--page and --size must be numbers"

ARGUMENTS="$(jq -nc --arg a "$ACCOUNT" --argjson o "$OVERDUE" --argjson p "$PAGE" --argjson z "$SIZE" '
    {status: ["OPEN"], page: $p, size: $z}
    + (if $a != "" then {awsAccountId: $a} else {} end) + (if $o then {overdue: true} else {} end)')"

require_tools
ensure_credentials "$SCRIPT_PATH" "${ORIGINAL_ARGS[@]}"
[[ "$PRINT_REQUEST" != true ]] || { print_request "$TOOL" "$ARGUMENTS"; exit 0; }

RESULT="$(mcp_call "$TOOL" "$ARGUMENTS")" || exit 1
if [[ "$RAW" == true ]]; then printf '%s\n' "$RESULT" | jq .; exit 0; fi

{
    printf 'ID\tKEY\tSEVERITY\tACCOUNT\tDUE\tOVERDUE\tVERSION\tTITLE\n'
    jq -r '.content[] | [.id, (.ticketKey // "-"), .severity, .awsAccountId, (.dueAt // "-"),
        (if .overdue then "yes" else "no" end), .version, .title] | @tsv' <<<"$RESULT"
} | { command -v column >/dev/null && column -t -s "$(printf '\t')" || cat; }
jq -r '"\(.content | length) shown, \(.totalElements) open in total (page \(.page + 1) of \([.totalPages, 1] | max))"' <<<"$RESULT" >&2
