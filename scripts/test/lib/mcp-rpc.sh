#!/usr/bin/env bash
# Source, do not run. Minimal MCP JSON-RPC client for test drivers.
#
#   mcp_rpc_init <base_url>                 once; needs SECMAN_MCP_KEY in the environment
#   mcp_tool_as <email> <tool> <args_json>  payload JSON on stdout; on a tool or transport
#                                           error prints "CODE: message" on stderr, returns 1
#   mcp_tools_list_as <email>               one tool name per line
#
#   mcp_rpc_cleanup                         remove the header file; call it from your EXIT trap
#
# The API key never reaches a command line: it goes to curl through a mode-600 header file.
# The library sets no trap of its own, so it cannot replace the caller's.

MCP_RPC_URL=""
MCP_RPC_HEADERS=""

# Points the client at <base_url>/mcp and prepares the private header file for the API key.
mcp_rpc_init() {
    [[ -n "${1:-}" ]] || { echo "mcp_rpc_init: base url required" >&2; return 2; }
    [[ -n "${SECMAN_MCP_KEY:-}" ]] || { echo "mcp_rpc_init: SECMAN_MCP_KEY is not set" >&2; return 2; }
    MCP_RPC_URL="${1%/}/mcp"
    MCP_RPC_HEADERS="$(umask 077 && mktemp)"
}

mcp_rpc_cleanup() { [[ -z "$MCP_RPC_HEADERS" ]] || rm -f "$MCP_RPC_HEADERS"; }

# _mcp_post <email> <json-rpc body> -> response body on stdout
_mcp_post() {
    local email="$1" body="$2"
    ( umask 077
      printf 'X-MCP-API-Key: %s\nX-MCP-User-Email: %s\nContent-Type: application/json\n' \
          "$SECMAN_MCP_KEY" "$email" > "$MCP_RPC_HEADERS" )
    printf '%s' "$body" | curl -sS --max-time 60 -X POST "$MCP_RPC_URL" -H "@$MCP_RPC_HEADERS" --data-binary @-
}

# Calls one tool as <email>; prints the structured payload, or "CODE: message" on stderr with status 1.
mcp_tool_as() {
    local email="$1" tool="$2" args="$3" body response
    body="$(jq -nc --arg id "rpc-$RANDOM" --arg tool "$tool" --argjson args "$args" \
        '{jsonrpc:"2.0",id:$id,method:"tools/call",params:{name:$tool,arguments:$args}}')"
    response="$(_mcp_post "$email" "$body")" || { echo "TRANSPORT_ERROR: $tool request failed" >&2; return 1; }
    if ! jq -e '.error == null and .result.isError != true' >/dev/null 2>&1 <<<"$response"; then
        jq -r '.error.message // .result.content[0].text // "unreadable response"' <<<"$response" >&2 \
            || echo "unreadable response" >&2
        return 1
    fi
    jq -ce '.result.content[0].text | fromjson' <<<"$response"
}

# Prints the names of the tools <email> may call, one per line.
mcp_tools_list_as() {
    local email="$1" response
    response="$(_mcp_post "$email" '{"jsonrpc":"2.0","id":"tools","method":"tools/list","params":{}}')" || return 1
    if ! jq -e '.result.tools | type == "array"' >/dev/null 2>&1 <<<"$response"; then
        jq -r '"tools/list: " + (.error.message // "unexpected response")' <<<"$response" >&2 || echo "tools/list: unreadable response" >&2
        return 1
    fi
    jq -r '.result.tools[].name' <<<"$response"
}
