#!/usr/bin/env bash
# Create an AWS account that belongs to a given email address: one user mapping, through the
# MCP tool import_user_mappings (ADMIN only). Documentation: docs/cyberdef-ticket-scripts/account-create.md
set -euo pipefail

SCRIPT_PATH="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/$(basename "${BASH_SOURCE[0]}")"
ORIGINAL_ARGS=("$@")
# shellcheck source=lib.sh
source "$(dirname "$SCRIPT_PATH")/lib.sh"

usage() {
    cat <<'USAGE'
Usage: scripts/cyberdef/account-create.sh --email ADDRESS --account ID [options]

Maps a 12-digit AWS account to the user with this email address. The user does not have to exist
yet: the mapping is stored as pending and applies when the user is created (user-create.sh).
The caller (--as, default SECMAN_CYBERDEF_EMAIL, then SECMAN_ADMIN_EMAIL) must hold ADMIN, and
the MCP key needs User Delegation.

  --email ADDRESS      the account's user                                           (required)
  --account ID         12-digit AWS account id                                      (required)
  --display-name TEXT  account name. Also links the account to the workgroup "aws-<TEXT>",
                       creating that workgroup if it is missing.
  --owner-email ADDR   explicit account owner (not the AWS root email)
  --dry-run            let SecMan validate; nothing is stored. Sends no notification either way.

Common:
  --as EMAIL           delegated admin user
  --print-request      print the MCP request and exit; no network, no credentials
  --secrets            pass|aws: where missing credentials come from (default pass)
  -h, --help

No onboarding mail, welcome mail or risk assessment is requested; this only creates the mapping.
Output: the import result as JSON (created, createdPending, skipped, errors, newAccounts).
Exit codes: 0 ok, 1 error, 2 usage, 3 SecMan reported errors for the mapping.
USAGE
}

EMAIL="" ACCOUNT="" DISPLAY="" OWNER="" DRY=false
while [[ $# -gt 0 ]]; do
    case "$1" in
        --email) EMAIL="${2:?--email needs a value}"; shift 2 ;;
        --account) ACCOUNT="${2:?--account needs a value}"; shift 2 ;;
        --display-name) DISPLAY="${2:?--display-name needs a value}"; shift 2 ;;
        --owner-email) OWNER="${2:?--owner-email needs a value}"; shift 2 ;;
        --dry-run) DRY=true; shift ;;
        --as) DELEGATE_EMAIL="${2:?--as needs a value}"; shift 2 ;;
        --print-request) PRINT_REQUEST=true; shift ;;
        -h|--help) usage; exit 0 ;;
        *) echo "Unknown option: $1" >&2; usage >&2; exit 2 ;;
    esac
done
[[ -n "$EMAIL" && -n "$ACCOUNT" ]] || usage_error "--email and --account are required"
valid_email "$EMAIL" || usage_error "Not a valid email address: $EMAIL"
[[ -z "$OWNER" ]] || valid_email "$OWNER" || usage_error "Not a valid owner address: $OWNER"
[[ "$ACCOUNT" =~ ^[0-9]{12}$ ]] || usage_error "--account must be 12 digits"

ARGUMENTS="$(jq -nc --arg e "$EMAIL" --arg a "$ACCOUNT" --arg d "$DISPLAY" --arg o "$OWNER" --argjson dry "$DRY" '
    {mappings: [{email:$e, awsAccountId:$a}
        + (if $d != "" then {displayName:$d} else {} end) + (if $o != "" then {ownerEmail:$o} else {} end)]}
    + (if $dry then {dryRun:true} else {} end)')"

require_tools
ensure_credentials "$SCRIPT_PATH" "${ORIGINAL_ARGS[@]}"
[[ "$PRINT_REQUEST" != true ]] || { print_request import_user_mappings "$ARGUMENTS"; exit 0; }

RESULT="$(mcp_call import_user_mappings "$ARGUMENTS")" || exit 1
printf '%s\n' "$RESULT" | jq .
(( $(jq '(.errors // []) | length' <<<"$RESULT") == 0 )) || exit 3
