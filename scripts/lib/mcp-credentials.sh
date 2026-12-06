#!/usr/bin/env bash
# scripts/lib/mcp-credentials.sh — one place that resolves MCP client credentials from
# Proton Pass (pass-cli) or AWS Secrets Manager. Source it; do not run it.
#
#   secman_mcp_split_args "$@"
#       Removes `--secrets pass|aws` from the arguments. Sets SECMAN_MCP_ARGS (the rest) and
#       SECMAN_SECRET_BACKEND. Precedence: flag, then the SECMAN_SECRET_BACKEND variable, then pass.
#       Follow it with:  set -- ${SECMAN_MCP_ARGS[@]+"${SECMAN_MCP_ARGS[@]}"}
#
#   secman_mcp_ensure_credentials <script_path> "<VAR VAR ...>"
#       Returns at once when every named variable is set (the isolated runner and CI case).
#       pass: re-executes <script_path> once under `pass-cli run --env-file secmanpp.env`.
#       aws:  exports the secret named by SECMAN_AWS_SECRET_ID (default secman/dev) through
#             scripts/lib/aws-secrets.sh, which also reads AWS_REGION and AWS_PROFILE.
#       A variable that is still missing exits 1 and names the secret key, never a value.
#       An unknown backend exits 2.
#
# Secrets are exported into this process only: never put one on a command line or in a log.

_SECMAN_MCP_LIB_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
_SECMAN_MCP_ROOT="$(cd "$_SECMAN_MCP_LIB_DIR/../.." && pwd)"
SECMAN_MCP_ARGS=()
SECMAN_MCP_ORIG_ARGS=()

# Strips `--secrets <backend>` from the caller's arguments so its own option parser never sees it.
secman_mcp_split_args() {
    SECMAN_MCP_ORIG_ARGS=(${@+"$@"})
    SECMAN_MCP_ARGS=()
    local backend="${SECMAN_SECRET_BACKEND:-pass}"
    while [[ $# -gt 0 ]]; do
        if [[ "$1" == "--secrets" ]]; then
            [[ $# -ge 2 ]] || { echo "--secrets needs a value: pass or aws" >&2; exit 2; }
            backend="$2"; shift 2
        else
            SECMAN_MCP_ARGS+=("$1"); shift
        fi
    done
    case "$backend" in
        pass|aws) ;;
        *) echo "Unknown secret backend '$backend': use pass or aws" >&2; exit 2 ;;
    esac
    SECMAN_SECRET_BACKEND="$backend"
    export SECMAN_SECRET_BACKEND
}

# Secret key (in the Secrets Manager JSON) behind an environment variable, for error messages.
_secman_mcp_secret_key() {
    case "$1" in
        SECMAN_BACKEND_URL) echo SECMAN_BACKEND_BASE_URL ;;
        *) echo "$1" ;;
    esac
}

# Prints each variable of the space-separated list $1 that is unset or empty, space-terminated.
_secman_mcp_missing() {
    local var
    for var in $1; do
        [[ -n "${!var:-}" ]] || printf '%s ' "$var"
    done
}

# Makes sure every variable in $2 is set, fetching them from the chosen backend when they are not.
secman_mcp_ensure_credentials() {
    local script="$1" required="$2" missing var
    missing="$(_secman_mcp_missing "$required")"
    [[ -n "$missing" ]] || return 0

    case "${SECMAN_SECRET_BACKEND:-pass}" in
        pass)
            if [[ -n "${SECMAN_MCP_CREDS_REEXEC:-}" ]]; then
                echo "Still unset after pass-cli: ${missing}(add them to secmanpp.env)" >&2
                exit 1
            fi
            command -v pass-cli >/dev/null || { echo "Set ${missing}or install pass-cli (or use --secrets aws)" >&2; exit 1; }
            [[ -f "$_SECMAN_MCP_ROOT/secmanpp.env" ]] || { echo "Missing Proton Pass environment file: $_SECMAN_MCP_ROOT/secmanpp.env" >&2; exit 1; }
            export SECMAN_MCP_CREDS_REEXEC=1
            exec pass-cli run --env-file "$_SECMAN_MCP_ROOT/secmanpp.env" -- "$script" ${SECMAN_MCP_ORIG_ARGS[@]+"${SECMAN_MCP_ORIG_ARGS[@]}"}
            ;;
        aws)
            # shellcheck source=aws-secrets.sh
            source "$_SECMAN_MCP_LIB_DIR/aws-secrets.sh"
            secman_aws_export_envfile || exit 1
            missing="$(_secman_mcp_missing "$required")"
            if [[ -n "$missing" ]]; then
                for var in $missing; do
                    echo "Missing $var: add the key '$(_secman_mcp_secret_key "$var")' to secret '${SECMAN_AWS_SECRET_ID}'" >&2
                done
                exit 1
            fi
            ;;
        *)
            echo "Unknown secret backend '${SECMAN_SECRET_BACKEND}'" >&2
            exit 2
            ;;
    esac
}
