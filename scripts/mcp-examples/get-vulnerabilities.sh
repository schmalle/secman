#!/usr/bin/env bash
# Sample: list current vulnerabilities through the MCP get_vulnerabilities tool.
#   SECMAN_HOST=secman.example.com SECMAN_MCP_KEY=sk-... SECMAN_MCP_USER_EMAIL=you@example.com \
#     ./get-vulnerabilities.sh [--severity Critical]... [--cve-id TEXT] [--asset-id ID] [--page N] [--page-size N]
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
args='{"page":0,"pageSize":100}'
while (($#)); do
  case "$1" in
    --severity)
      (($# >= 2)) || { echo "missing value for $1" >&2; exit 2; }
      args="$(jq -c --arg v "$2" '.severity += [$v]' <<<"$args")"; shift 2 ;;
    --cve-id)
      (($# >= 2)) || { echo "missing value for $1" >&2; exit 2; }
      args="$(jq -c --arg v "$2" '. + {cveId:$v}' <<<"$args")"; shift 2 ;;
    --asset-id|--page|--page-size)
      (($# >= 2)) || { echo "missing value for $1" >&2; exit 2; }
      case "$1" in --asset-id) key=assetId ;; --page) key=page ;; *) key=pageSize ;; esac
      args="$(jq -c --arg k "$key" --argjson v "$2" '. + {($k):$v}' <<<"$args")"; shift 2 ;;
    -h|--help) sed -n '2,4p' "${BASH_SOURCE[0]}"; exit 0 ;;
    *) echo "unknown option: $1" >&2; exit 2 ;;
  esac
done
source "$here/lib.sh"
mcp_open
mcp_tool get_vulnerabilities "$args" | jq .
