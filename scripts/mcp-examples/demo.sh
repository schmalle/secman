#!/usr/bin/env bash
# Demo: list assets for a host, delegated user and MCP key.
#   ./demo.sh HOST USER_EMAIL [MCP_KEY] [get-assets.sh options...]
# MCP_KEY may be omitted when SECMAN_MCP_KEY is exported (keeps it out of shell history).
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

if (($# < 2)) || [[ "$1" == "-h" || "$1" == "--help" ]]; then
  sed -n '2,4p' "${BASH_SOURCE[0]}"; exit 2
fi
host="$1" email="$2"; shift 2
key="${SECMAN_MCP_KEY:-}"
if (($#)) && [[ "$1" != --* ]]; then key="$1"; shift; fi
[[ -n "$key" ]] || { echo "MCP key missing: pass it as 3rd argument or export SECMAN_MCP_KEY" >&2; exit 2; }

SECMAN_HOST="$host" SECMAN_MCP_USER_EMAIL="$email" SECMAN_MCP_KEY="$key" SECMAN_INSECURE=1 \
  "$here/get-assets.sh" "$@"
