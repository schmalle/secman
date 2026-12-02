#!/usr/bin/env bash
# Sample: list SecMan assets through the MCP get_assets tool.
#   SECMAN_HOST=secman.example.com SECMAN_MCP_KEY=sk-... SECMAN_MCP_USER_EMAIL=you@example.com \
#     ./get-assets.sh [--name TEXT] [--type TYPE] [--ip IP] [--owner TEXT] [--group NAME] [--page N] [--page-size N]
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
args='{"page":0,"pageSize":100}'
while (($#)); do
  case "$1" in
    --name|--type|--ip|--owner|--group)
      (($# >= 2)) || { echo "missing value for $1" >&2; exit 2; }
      args="$(jq -c --arg k "${1#--}" --arg v "$2" '. + {($k):$v}' <<<"$args")"; shift 2 ;;
    --page|--page-size)
      (($# >= 2)) || { echo "missing value for $1" >&2; exit 2; }
      key="page"; [[ "$1" == "--page-size" ]] && key="pageSize"
      args="$(jq -c --arg k "$key" --argjson v "$2" '. + {($k):$v}' <<<"$args")"; shift 2 ;;
    -h|--help) sed -n '2,4p' "${BASH_SOURCE[0]}"; exit 0 ;;
    *) echo "unknown option: $1" >&2; exit 2 ;;
  esac
done
source "$here/lib.sh"
mcp_open
mcp_tool get_assets "$args" | jq .
