#!/usr/bin/env bash
# Create a SecMan user with a given email address through the MCP tool add_user (ADMIN only).
# Documentation: docs/cyberdef-ticket-scripts/user-create.md
set -euo pipefail

SCRIPT_PATH="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/$(basename "${BASH_SOURCE[0]}")"
ORIGINAL_ARGS=("$@")
# shellcheck source=lib.sh
source "$(dirname "$SCRIPT_PATH")/lib.sh"

usage() {
    cat <<'USAGE'
Usage: scripts/cyberdef/user-create.sh --email ADDRESS [options]

Creates a LOCAL user. The caller (--as, default SECMAN_CYBERDEF_EMAIL, then SECMAN_ADMIN_EMAIL)
must hold ADMIN, and the MCP key needs User Delegation.

  --email ADDRESS      the new user's email address                                (required)
  --username NAME      unique username (default: the email address)
  --role ROLE          repeatable; USER ADMIN VULN RELEASE_MANAGER REQ REQADMIN RISK SECCHAMPION
                       REPORT BETA CYBERDEF DPMANAGER (default chosen by SecMan: USER, VULN, REQ)
  --mfa                enable MFA for the user
  --dry-run            only validate locally and show the request; creates nothing

Password (never a flag, so it cannot leak through `ps` or shell history):
  SECMAN_NEW_USER_PASSWORD   8 to 200 characters. When unset, a random 24-character password
                             is generated and printed once on stderr.

Common:
  --as EMAIL           delegated admin user
  --print-request      print the MCP request (password masked) and exit; no network, no credentials
  --secrets            pass|aws: where missing credentials come from (default pass)
  -h, --help

Output: the created user as JSON (id, username, email, roles). Exit codes: 0 ok, 1 error
(DUPLICATE_ERROR, ADMIN_REQUIRED, ...), 2 usage.
USAGE
}

EMAIL="" USERNAME="" MFA=false DRY=false ROLES=()
while [[ $# -gt 0 ]]; do
    case "$1" in
        --email) EMAIL="${2:?--email needs a value}"; shift 2 ;;
        --username) USERNAME="${2:?--username needs a value}"; shift 2 ;;
        --role) ROLES+=("$(printf '%s' "${2:?--role needs a value}" | tr '[:lower:]' '[:upper:]')"); shift 2 ;;
        --mfa) MFA=true; shift ;;
        --dry-run) DRY=true; shift ;;
        --as) DELEGATE_EMAIL="${2:?--as needs a value}"; shift 2 ;;
        --print-request) PRINT_REQUEST=true; shift ;;
        -h|--help) usage; exit 0 ;;
        *) echo "Unknown option: $1" >&2; usage >&2; exit 2 ;;
    esac
done
[[ -n "$EMAIL" ]] || usage_error "--email is required"
valid_email "$EMAIL" || usage_error "Not a valid email address: $EMAIL"
USERNAME="${USERNAME:-$EMAIL}"
for role in ${ROLES[@]+"${ROLES[@]}"}; do
    [[ "$role" =~ ^(USER|ADMIN|VULN|RELEASE_MANAGER|REQ|REQADMIN|RISK|SECCHAMPION|REPORT|BETA|CYBERDEF|DPMANAGER)$ ]] \
        || usage_error "Unknown role: $role"
done

GENERATED=false NEWPW="${SECMAN_NEW_USER_PASSWORD:-}"
if [[ -z "$NEWPW" ]]; then
    if [[ "$PRINT_REQUEST" == true ]]; then
        NEWPW="(generated at run time)"
    else
        command -v openssl >/dev/null || die "openssl is needed to generate a password; or set SECMAN_NEW_USER_PASSWORD"
        NEWPW="$(openssl rand -base64 18)"; GENERATED=true
    fi
fi
(( ${#NEWPW} >= 8 && ${#NEWPW} <= 200 )) || usage_error "The password must contain 8 to 200 characters"

# $1 = password to put in the request (the real one, or a mask for --print-request).
build_arguments() {
    jq -nc --arg u "$USERNAME" --arg e "$EMAIL" --arg p "$1" --argjson m "$MFA" \
        --argjson roles "$(printf '%s\n' ${ROLES[@]+"${ROLES[@]}"} | jq -R . | jq -sc 'map(select(length > 0))')" '
        {username:$u, email:$e, password:$p, mfaEnabled:$m} + (if ($roles | length) > 0 then {roles:$roles} else {} end)'
}

require_tools
ensure_credentials "$SCRIPT_PATH" "${ORIGINAL_ARGS[@]}"
if [[ "$PRINT_REQUEST" == true || "$DRY" == true ]]; then
    print_request add_user "$(build_arguments '***')"
    exit 0
fi

RESULT="$(mcp_call add_user "$(build_arguments "$NEWPW")")" || exit 1
printf '%s\n' "$RESULT" | jq .
if [[ "$GENERATED" == true ]]; then
    printf 'Generated password for %s (shown once, store it now): %s\n' "$EMAIL" "$NEWPW" >&2
fi
