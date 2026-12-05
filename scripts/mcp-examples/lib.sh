#!/usr/bin/env bash
# Shared helpers for the sample MCP scripts. Source it; do not execute it.
#
# Environment:
#   SECMAN_HOST            SecMan host or URL, with or without scheme/trailing /mcp (bare host => https://)
#   SECMAN_MCP_KEY         MCP API key (needs ASSETS_READ / VULNERABILITIES_READ)
#   SECMAN_MCP_USER_EMAIL  email of the assigned user the key delegates to
#   SECMAN_INSECURE=1      optional: skip TLS verification (self-signed hosts only)
#
#   SECMAN_SECRET_BACKEND=aws  optional: read the three values above from AWS Secrets Manager
#                          (secret SECMAN_AWS_SECRET_ID, default secman/dev; keys SECMAN_HOST,
#                          SECMAN_MCP_KEY, SECMAN_MCP_USER_EMAIL) instead of the environment
#
# The key never appears on a command line; it is passed to curl via a
# mode-600 temporary header file.

for _bin in curl jq; do
  command -v "$_bin" >/dev/null || { echo "$_bin is required" >&2; exit 2; }
done
if [[ "${SECMAN_SECRET_BACKEND:-}" == "aws" ]]; then
  # shellcheck source=../lib/mcp-credentials.sh
  source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/../lib/mcp-credentials.sh"
  secman_mcp_ensure_credentials "$0" "SECMAN_HOST SECMAN_MCP_KEY SECMAN_MCP_USER_EMAIL"
fi
: "${SECMAN_HOST:?SECMAN_HOST is not set}"
: "${SECMAN_MCP_KEY:?SECMAN_MCP_KEY is not set}"
: "${SECMAN_MCP_USER_EMAIL:?SECMAN_MCP_USER_EMAIL is not set}"

case "$SECMAN_HOST" in
  http://*|https://*) BASE_URL="${SECMAN_HOST%/}" ;;
  *) BASE_URL="https://${SECMAN_HOST%/}" ;;
esac
BASE_URL="${BASE_URL%/mcp}"

WORK_DIR="$(mktemp -d)"
chmod 700 "$WORK_DIR"
trap 'rm -rf "$WORK_DIR"' EXIT
CURL_OPTS=(-sS --fail-with-body --max-time 120)
[[ "${SECMAN_INSECURE:-}" == "1" ]] && CURL_OPTS+=(-k)

mcp_open() {
  printf 'X-MCP-API-Key: %s\nX-MCP-User-Email: %s\nContent-Type: application/json\n' \
    "$SECMAN_MCP_KEY" "$SECMAN_MCP_USER_EMAIL" > "$WORK_DIR/headers"
  mcp_rpc '{"jsonrpc":"2.0","id":"0","method":"initialize","params":{"protocolVersion":"2024-11-05","capabilities":{},"clientInfo":{"name":"secman-sample","version":"1"}}}' >/dev/null \
    || { echo "initialize failed (check host and key)" >&2; exit 1; }
}

# mcp_rpc '<json-rpc body>' -> response body on stdout
mcp_rpc() {
  printf '%s' "$1" | curl "${CURL_OPTS[@]}" -X POST "$BASE_URL/mcp" -H "@$WORK_DIR/headers" -d @-
}

# mcp_tool <name> '<arguments json>' -> the tool's JSON text payload on stdout
mcp_tool() {
  local body resp
  body="$(jq -nc --arg n "$1" --argjson a "$2" \
    '{jsonrpc:"2.0",id:"1",method:"tools/call",params:{name:$n,arguments:$a}}')"
  resp="$(mcp_rpc "$body")" || { echo "MCP call failed: $resp" >&2; return 1; }
  if jq -e '.error' >/dev/null <<<"$resp"; then
    jq -r '.error.message' <<<"$resp" >&2; return 1
  fi
  if [[ "$(jq -r '.result.isError // false' <<<"$resp")" == "true" ]]; then
    jq -r '.result.content[0].text' <<<"$resp" >&2; return 1
  fi
  jq -r '.result.content[0].text' <<<"$resp"
}
