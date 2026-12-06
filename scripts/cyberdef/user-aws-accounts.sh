#!/usr/bin/env bash
# List the AWS accounts a given user can access, through the MCP tool get_user_access_overview.
# Read-only. The delegated caller must hold ADMIN; the MCP key needs User Delegation.
set -euo pipefail

SCRIPT_PATH="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/$(basename "${BASH_SOURCE[0]}")"
ORIGINAL_ARGS=("$@")
# shellcheck source=lib.sh
source "$(dirname "$SCRIPT_PATH")/lib.sh"

usage() {
    cat <<'USAGE'
Usage: scripts/cyberdef/user-aws-accounts.sh --email ADDRESS [options]

Shows which AWS accounts the user with that email can access, and why (workgroup grant,
personal mapping, received account sharing). Credentials (SECMAN_MCP_KEY, SECMAN_BACKEND_URL)
come from Proton Pass through secmanpp.env.

  --email ADDRESS      the user to inspect                                         (required)
  --json               print the accounts as JSON instead of a table
  --as EMAIL           delegated ADMIN (default: SECMAN_CYBERDEF_EMAIL, then SECMAN_ADMIN_EMAIL)
  --print-request      print the MCP request and exit; no network, no credentials
  --secrets            pass|aws: where missing credentials come from (default pass)
  -h, --help

ADMIN and SECCHAMPION users see every account; SecMan then lists no individual grants and the
script says so. Exit codes: 0 ok, 1 error (NOT_FOUND, ADMIN_REQUIRED, ...), 2 usage.
USAGE
}

EMAIL="" JSON=false
while [[ $# -gt 0 ]]; do
    case "$1" in
        --email) EMAIL="${2:?--email needs a value}"; shift 2 ;;
        --json) JSON=true; shift ;;
        --as) DELEGATE_EMAIL="${2:?--as needs a value}"; shift 2 ;;
        --print-request) PRINT_REQUEST=true; shift ;;
        -h|--help) usage; exit 0 ;;
        *) echo "Unknown option: $1" >&2; usage >&2; exit 2 ;;
    esac
done
[[ -n "$EMAIL" ]] || usage_error "--email is required"
valid_email "$EMAIL" || usage_error "Not a valid email address: $EMAIL"

# size 1: only the account scopes are wanted, not the per-asset page.
ARGUMENTS="$(jq -nc --arg e "$EMAIL" '{email:$e, page:0, size:1}')"

require_tools
ensure_credentials "$SCRIPT_PATH" "${ORIGINAL_ARGS[@]}"
if [[ "$PRINT_REQUEST" == true ]]; then print_request get_user_access_overview "$ARGUMENTS"; exit 0; fi

report="$(mcp_call get_user_access_overview "$ARGUMENTS")" || exit 1

if [[ "$JSON" == true ]]; then
    jq '{email: .user.email, enabled: .user.enabled, globalAccess, awsAccounts}' <<<"$report"
    exit 0
fi

jq -r '"User \(.user.email) (\(.user.roles | join(", "))), enabled: \(.user.enabled)"' <<<"$report"
if [[ "$(jq -r '.globalAccess' <<<"$report")" == "true" ]]; then
    echo "Global access (ADMIN or SECCHAMPION): every AWS account is visible."
fi
count="$(jq '.awsAccounts | length' <<<"$report")"
if (( count == 0 )); then
    echo "No individually granted AWS accounts."
    exit 0
fi
echo "AWS accounts: $count"
jq -r '.awsAccounts[] | [.value, (.displayName // "-"), (.visibleAssetCount | tostring),
    (.reasons | map(.type + (if .sourceName then ":" + .sourceName else "" end)) | join(", "))] | @tsv' <<<"$report" \
    | { printf 'ACCOUNT\tNAME\tASSETS\tVIA\n'; cat; } | column -t -s $'\t'
