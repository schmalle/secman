#!/usr/bin/env bash
# Use case 4: "delete" a ticket. SecMan has no ticket deletion on purpose (the ticket and its
# activity log are the audit trail), so this retires the ticket: it closes it with a reason.
# Documentation: docs/cyberdef-ticket-scripts/delete.md
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

usage() {
    cat <<'USAGE'
Usage: scripts/cyberdef/ticket-delete.sh (--id N | --key CD-YYYY-NNNNNN) --reason TEXT [options]

SecMan cannot physically delete a ticket. This retires it instead: the ticket is closed with
"Retired: <reason>" as comment, stays readable by id and key, and keeps its history. It can be
brought back with: ticket-status.sh reopen --id N --comment TEXT

  --id N | --key KEY   the ticket
  --reason TEXT        why the ticket is retired                                    (required)
  --dry-run            check the change and show who would be mailed; change nothing
  --expected-version N, --owner, --as EMAIL, --print-request, --secrets, -h
                       as in ticket-close.sh
USAGE
}

ARGS=() HAS_REASON=false
while [[ $# -gt 0 ]]; do
    case "$1" in
        --reason) ARGS+=(--comment "Retired: ${2:?--reason needs a value}"); HAS_REASON=true; shift 2 ;;
        --comment) echo "Use --reason; ticket-delete.sh builds the comment itself" >&2; exit 2 ;;
        -h|--help) usage; exit 0 ;;
        *) ARGS+=("$1"); shift ;;
    esac
done
[[ "$HAS_REASON" == true ]] || { echo "--reason is required" >&2; usage >&2; exit 2; }

echo "Note: SecMan has no ticket deletion. Retiring the ticket by closing it; its history is kept." >&2
exec "$DIR/ticket-close.sh" "${ARGS[@]}"
