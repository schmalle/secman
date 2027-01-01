#!/usr/bin/env bash
# Import an AWS public IP list into SecMan over MCP. Previews unless --apply (docs/AWS_PUBLIC_IPS.md).
set -euo pipefail

SCRIPT_PATH="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/$(basename "${BASH_SOURCE[0]}")"
ORIGINAL_ARGS=("$@")
# shellcheck source=cyberdef/lib.sh
source "$(dirname "$SCRIPT_PATH")/cyberdef/lib.sh"

# --help text; also printed on a usage error.
usage() {
    cat <<'EOT'
Usage: scripts/import-aws-public-ips.sh [options] FILE

FILE is a UTF-8 CSV with the columns Timestamp;Account ID;Elastic IP;Account Owner.
Without --apply SecMan only previews the import and writes nothing.

  --apply              write the changes
  --allow-mass-retire  allow a file that retires many addresses (see "blocked" in the output)
  --secrets pass|aws   where missing credentials come from (default pass)
  --as EMAIL           delegated ADMIN user (default: SECMAN_ADMIN_EMAIL)
  --print-request      print the MCP request, which contains the file, and exit; no network
  -h, --help

Environment: SECMAN_BACKEND_URL, SECMAN_MCP_KEY (permission ASSETS_WRITE, delegation), SECMAN_ADMIN_EMAIL.

Exit codes: 0 ok, 1 setup or server error, 2 usage, 3 blocked, conflicts or rejected rows.
A run with exit 3 and --apply has written the other rows unless the output says BLOCKED.
EOT
}

# Called by mcp_call when the key or the delegated user may not use the tool.
mcp_permission_hint() {
    echo "Hint: $(delegate_email) may not call $1. The user needs the ADMIN role, and the MCP key needs"
    echo "the ASSETS_WRITE permission and user delegation."
}

# The file goes to jq by name and on through pipes, so its content is never on a command line.
import_arguments() {
    jq -cn --rawfile csv "$FILE" --argjson confirm "$APPLY" --argjson mass "$MASS" \
        '{csv: $csv, confirm: $confirm, allowMassRetire: $mass}'
}

# Like lib.sh print_request, but the body stays on stdin instead of becoming a jq argument.
print_import_request() {
    import_arguments | { mcp_request import_aws_public_ips "$(cat)"; } |
        jq --arg url "${SECMAN_BACKEND_URL:-https://secman.example.invalid}/mcp" --arg user "$(delegate_email)" \
            '{method:"POST",url:$url,headers:{"X-MCP-API-Key":"***","X-MCP-User-Email":$user},body:.}'
}

# Renders the server's answer. Control characters are dropped so that no file value can drive the terminal.
report() {
    jq -r '
        def clean: tostring | gsub("[[:cntrl:]]"; " ");
        "Rows \(.rows), accounts \(.accounts), addresses \(.addresses)",
        (.counts | "  created \(.created), updated \(.updated), unchanged \(.unchanged), reactivated \(.reactivated)",
                   "  moved \(.moved), retired \(.retired), conflicts \(.conflicts), rejected \(.rejected)",
                   "  skipped as older \(.skippedOlder), not scannable \(.notScannable), warnings \(.warnings)"),
        (if (.issues | length) > 0 then "", "Issues (\(.issues | length) of \(.issuesTotal)):" else empty end),
        (.issues[] | "  \(.level)\(if (.line // 0) > 0 then " line \(.line)" else "" end): \(if (.field // "") != "" then "\(.field): " else "" end)\(.message | clean)"
            + (if (.value // "") != "" then " [\(.value | clean)]" else "" end)),
        (if (.changes | length) > 0 then "", "Changes (\(.changes | length) of \(.changesTotal)):" else empty end),
        (.changes[] | "  \(.action) \(.ip | clean) account \(.accountId | clean)"
            + (if .previousAccountId then " (was \(.previousAccountId | clean))" else "" end)
            + (if (.label // "") != "" then " (\(.label | clean))" else "" end)
            + (if .scannable == false then ", not scanned" else "" end))
    ' <<<"$1"
}

# Says what happened and what to do next; returns 3 when something needs attention.
conclude() {
    local result="$1" blocked changed attention
    blocked="$(jq -r '.blocked' <<<"$result")"
    changed="$(jq -r '.counts | .created + .updated + .reactivated + .moved + .retired' <<<"$result")"
    attention="$(jq -r '.blocked or .counts.conflicts > 0 or .counts.rejected > 0' <<<"$result")"
    echo
    if [[ "$blocked" == true ]]; then
        echo "BLOCKED: nothing was written. $(jq -r '.blockReason // "Too many addresses would be retired."
            | gsub("[[:cntrl:]]"; " ")' <<<"$result")"
        echo "Check that the file is complete. If it is, run again with --apply --allow-mass-retire."
    elif [[ "$(jq -r '.applied' <<<"$result")" == true ]]; then
        echo "Applied. $changed address change(s) written."
    elif [[ "$APPLY" == true ]]; then
        echo "SecMan did not apply the import." >&2
        return 1
    elif (( changed == 0 )); then
        echo "Preview only, nothing written. No address would change."
    else
        local extra=""
        [[ "$MASS" != true ]] || extra=" --allow-mass-retire"
        echo "Preview only, nothing written. To write these changes, run again with --apply$extra."
    fi
    [[ "$attention" != true ]] || return 3
}

APPLY=false MASS=false FILE=""
while [[ $# -gt 0 ]]; do
    case "$1" in
        --apply) APPLY=true; shift ;;
        --allow-mass-retire) MASS=true; shift ;;
        --print-request) PRINT_REQUEST=true; shift ;;
        --as) DELEGATE_EMAIL="${2:?--as needs a value}"; shift 2 ;;
        -h|--help) usage; exit 0 ;;
        -*) echo "Unknown option: $1" >&2; usage >&2; exit 2 ;;
        *) [[ -z "$FILE" ]] || usage_error "Only one file per run"; FILE="$1"; shift ;;
    esac
done
[[ -n "$FILE" ]] || { usage >&2; exit 2; }
[[ -f "$FILE" && -r "$FILE" ]] || usage_error "Cannot read file: $FILE"
[[ -s "$FILE" ]] || usage_error "The file is empty: $FILE"

require_tools
# jq would silently replace invalid bytes, so refuse them here.
iconv -f UTF-8 -t UTF-8 <"$FILE" >/dev/null 2>&1 || usage_error "The file is not UTF-8: $FILE"
(( $(jq -Rs 'length' <"$FILE") <= 1000000 )) ||
    usage_error "The file is over 1,000,000 characters; use the Import page (up to 5 MB)"

ensure_credentials "$SCRIPT_PATH" "${ORIGINAL_ARGS[@]}"
# Importing is an ADMIN action, so the ticket scripts' CYBERDEF delegate does not apply here.
DELEGATE_EMAIL="${DELEGATE_EMAIL:-${SECMAN_ADMIN_EMAIL:-}}"

if [[ "$PRINT_REQUEST" == true ]]; then
    print_import_request
    exit 0
fi
[[ -n "$DELEGATE_EMAIL" ]] || usage_error "No delegated user: pass --as EMAIL or set SECMAN_ADMIN_EMAIL"

ARGUMENTS="$(import_arguments)"
RESULT="$(mcp_call import_aws_public_ips "$ARGUMENTS")" || exit 1
jq -e '.counts and (.changes | type == "array") and (.issues | type == "array")' <<<"$RESULT" >/dev/null 2>&1 ||
    die "Unexpected answer from SecMan"
report "$RESULT"
conclude "$RESULT"
