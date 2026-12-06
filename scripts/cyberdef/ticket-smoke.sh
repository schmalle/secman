#!/usr/bin/env bash
# Read-only smoke check of the ticket MCP tools against any SecMan host, production included.
# Every write it sends is a dry run: nothing is stored, nothing is mailed, nobody is commented.
set -euo pipefail

SCRIPT_PATH="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/$(basename "${BASH_SOURCE[0]}")"
ORIGINAL_ARGS=("$@")
# shellcheck source=lib.sh
source "$(dirname "$SCRIPT_PATH")/lib.sh"

# --help text; also printed on a usage error.
usage() {
    cat <<'USAGE'
Usage: ticket-smoke.sh [options]

Checks, in order: the ticket tools are listed and no ticket delete tool exists, a ticket list
call works, a dry-run create for --account is accepted and stores nothing, and, if any ticket
exists, get by key and a dry-run status change work.

  --account ID         12-digit AWS account for the dry-run create (skipped without it)
  --as EMAIL           delegated user (default: SECMAN_CYBERDEF_EMAIL, then SECMAN_ADMIN_EMAIL)
  --print-request      print the first MCP request and exit; no network, no credentials
  --secrets            pass|aws: where missing credentials come from (default pass)
  -h, --help

Exit codes: 0 every check passed, 1 runtime error, 2 usage error, 3 a check failed.
USAGE
}

ACCOUNT=""
while [[ $# -gt 0 ]]; do
    case "$1" in
        --account) ACCOUNT="${2:?--account needs a value}"; shift 2 ;;
        --as) DELEGATE_EMAIL="${2:?--as needs a value}"; shift 2 ;;
        --print-request) PRINT_REQUEST=true; shift ;;
        -h|--help) usage; exit 0 ;;
        *) echo "Unknown option: $1" >&2; usage >&2; exit 2 ;;
    esac
done
[[ -z "$ACCOUNT" || "$ACCOUNT" =~ ^[0-9]{12}$ ]] || usage_error "--account must be 12 digits"

require_tools
ensure_credentials "$SCRIPT_PATH" "${ORIGINAL_ARGS[@]}"
if [[ "$PRINT_REQUEST" == true ]]; then print_request list_cyberdef_tickets '{"size":1}'; exit 0; fi

FAILED=0
ok() { echo "ok   - $1"; }
bad() { echo "FAIL - $1"; FAILED=$((FAILED + 1)); }

EXPECTED_TOOLS=(create_cyberdef_ticket create_cyberdef_tickets list_cyberdef_tickets get_cyberdef_ticket
    get_cyberdef_ticket_updates set_cyberdef_ticket_status add_cyberdef_ticket_comment)

if tools="$(mcp_list_tools)"; then
    for tool in "${EXPECTED_TOOLS[@]}"; do
        grep -qx "$tool" <<<"$tools" && ok "tool listed: $tool" || bad "tool not listed: $tool"
    done
    deletes="$(grep -E 'ticket.*(delete|purge)|(delete|purge).*ticket' <<<"$tools" || true)"
    [[ -z "$deletes" ]] && ok "no ticket delete tool is exposed" || bad "a ticket delete tool is exposed: $deletes"
else
    bad "tools/list failed"
fi

KEY=""
if listed="$(mcp_call list_cyberdef_tickets '{"size":1}')"; then
    jq -e '.content | type == "array"' >/dev/null <<<"$listed" && ok "list_cyberdef_tickets answers" || bad "list_cyberdef_tickets returned no page"
    KEY="$(jq -r '.content[0].ticketKey // empty' <<<"$listed")"
else
    bad "list_cyberdef_tickets failed"
fi

if [[ -n "$ACCOUNT" ]]; then
    reference="smoke-$(date -u +%Y%m%d%H%M%S)-$RANDOM"
    arguments="$(jq -nc --arg r "$reference" --arg a "$ACCOUNT" '{ticket:{externalReference:$r, awsAccountId:$a,
        title:"Smoke check (dry run)", severity:"INFO", description:"Dry run only; stores nothing."}, delivery:{dryRun:true}}')"
    if created="$(mcp_call create_cyberdef_ticket "$arguments")"; then
        outcome="$(jq -r '.outcome // "?"' <<<"$created")"
        case "$outcome" in
            WOULD_CREATE|REJECTED) ok "dry-run create stored nothing (outcome $outcome)" ;;
            *) bad "dry-run create reported $outcome: it may have stored a ticket" ;;
        esac
    else
        bad "create_cyberdef_ticket dry run failed"
    fi
else
    echo "skip - dry-run create (no --account)"
fi

if [[ -n "$KEY" ]]; then
    if detail="$(mcp_call get_cyberdef_ticket "$(jq -nc --arg k "$KEY" '{ticketKey:$k}')")"; then
        [[ "$(jq -r '.ticket.ticketKey' <<<"$detail")" == "$KEY" ]] && ok "get_cyberdef_ticket finds $KEY" || bad "get_cyberdef_ticket returned another ticket"
        target="CLOSED"; [[ "$(jq -r '.ticket.status' <<<"$detail")" == "CLOSED" ]] && target="OPEN"
        if preview="$(mcp_call set_cyberdef_ticket_status "$(jq -nc --argjson i "$(jq '.ticket.id' <<<"$detail")" --arg t "$target" \
            '{id:$i, toStatus:$t, comment:"Smoke check (dry run)", dryRun:true}')")"; then
            jq -e '.wouldNotify | type == "array"' >/dev/null <<<"$preview" && ok "dry-run status change previews recipients" || bad "dry-run status change returned no preview"
        else
            bad "set_cyberdef_ticket_status dry run failed"
        fi
    else
        bad "get_cyberdef_ticket failed"
    fi
else
    echo "skip - get and status preview (no ticket to read)"
fi

(( FAILED == 0 )) && { echo "smoke check passed"; exit 0; }
echo "$FAILED check(s) failed" >&2
exit 3
