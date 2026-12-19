#!/usr/bin/env bash
# Calls every GitHub MCP tool of SecMan once through plain JSON-RPC, as a template for your own automation.
#
# Usage:
#   mcp.sh --as admin@corp.example [--apply] [--allowed-domains corp.example] [--send-mail]
#          [--contact-repo ID --contact-id ID] [--delete-connection ID] [--only TOOL] [--print-request TOOL]
#
#   --as EMAIL              delegated SecMan user (X-MCP-User-Email); the API key must allow delegation
#   --apply                 also call the write tools. Without it only reads run and each write tool is listed
#                           as skipped. Writes use throwaway rows (an identity link, an alert exception, an
#                           owner mapping) that are deleted again, or set a value to what it already is.
#   --allowed-domains LIST  required with --send-mail
#   --send-mail             with --apply: really send the digest through send_github_repo_notifications
#   --contact-repo/--contact-id  with --apply: confirm this candidate contact (reject_github_repo_contact is
#                           only called when you also pass --reject)
#   --delete-connection ID  with --apply: call delete_github_connection (confirm: true) for that connection
#   --only TOOL             call just this tool (reads need no --apply)
#   --print-request TOOL    print the JSON-RPC request for the tool with sample arguments and exit; no network
#
# Secrets: the API key is read from SECMAN_MCP_KEY and the host from SECMAN_HOST at run time, never printed
# and never put on a command line (it goes to curl through a mode-600 header file). With Proton Pass:
#   pass-cli run --env-file secmanpp.env -- scripts/examples/github-dependabot/mcp.sh --as you@corp.example
# Not shown, by design: creating a connection or setting a private key / webhook secret (secrets never go over
# MCP; use Admin -> GitHub App) and submit_github_dependabot_snapshot (the secman_source collector sends it).
# Needs: curl, jq.
set -euo pipefail

ACTING_USER="" APPLY=false SEND_MAIL=false DOMAINS="" CONTACT_REPO="" CONTACT_ID="" REJECT=false DELETE_CONN="" ONLY="" PRINT=""
while (( $# > 0 )); do
    case "$1" in
        --help|-h) sed -n '2,29p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 0 ;;
        --as) ACTING_USER="${2:?--as needs an email}"; shift ;;
        --apply) APPLY=true ;;
        --send-mail) SEND_MAIL=true ;;
        --reject) REJECT=true ;;
        --allowed-domains) DOMAINS="${2:?--allowed-domains needs a value}"; shift ;;
        --contact-repo) CONTACT_REPO="${2:?}"; shift ;;
        --contact-id) CONTACT_ID="${2:?}"; shift ;;
        --delete-connection) DELETE_CONN="${2:?}"; shift ;;
        --only) ONLY="${2:?--only needs a tool name}"; shift ;;
        --print-request) PRINT="${2:?--print-request needs a tool name}"; shift ;;
        *) echo "Unknown option: $1" >&2; exit 2 ;;
    esac
    shift
done
for tool in curl jq; do command -v "$tool" >/dev/null || { echo "Required command not found: $tool" >&2; exit 1; }; done
# jsonrpc TOOL ARGS_JSON -> the request body
jsonrpc() { jq -nc --arg t "$1" --argjson a "$2" '{jsonrpc:"2.0",id:1,method:"tools/call",params:{name:$t,arguments:$a}}'; }

if [[ -n "$PRINT" ]]; then
    jsonrpc "$PRINT" '{}'
    exit 0
fi

[[ "$ACTING_USER" =~ ^[^[:space:]@]+@[^[:space:]@]+$ ]] || { echo "--as must be an email address" >&2; exit 2; }
for n in "$CONTACT_REPO" "$CONTACT_ID" "$DELETE_CONN"; do [[ -z "$n" || "$n" =~ ^[0-9]+$ ]] || { echo "ids must be numbers" >&2; exit 2; }; done
[[ "$SEND_MAIL" != true || -n "$DOMAINS" ]] || { echo "--send-mail needs --allowed-domains" >&2; exit 2; }

: "${SECMAN_HOST:?set SECMAN_HOST (the SecMan base URL)}"
: "${SECMAN_MCP_KEY:?set SECMAN_MCP_KEY (see the header of this script)}"
[[ "$SECMAN_MCP_KEY" != pass://* ]] || { echo "SECMAN_MCP_KEY is an unresolved pass:// reference; run under pass-cli run --env-file" >&2; exit 1; }
WORK="$(umask 077 && mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
printf 'X-MCP-API-Key: %s\nX-MCP-User-Email: %s\nContent-Type: application/json\n' "$SECMAN_MCP_KEY" "$ACTING_USER" > "$WORK/headers"

# call TOOL ARGS_JSON: prints the tool payload (JSON) on stdout, a one-line verdict on stderr, returns 1 on a tool error.
call() {
    local response
    response="$(jsonrpc "$1" "$2" | curl -sS --max-time 120 -X POST "${SECMAN_HOST%/}/mcp" -H "@$WORK/headers" --data-binary @-)" \
        || { echo "  FAIL $1: transport error" >&2; return 1; }
    if ! jq -e '.error == null and .result.isError != true' >/dev/null 2>&1 <<<"$response"; then
        echo "  FAIL $1: $(jq -r '.error.message // .result.content[0].text // "unreadable response"' <<<"$response" 2>/dev/null | head -c 300)" >&2
        return 1
    fi
    echo "  ok   $1" >&2
    jq -c '.result.content[0].text | fromjson? // .' <<<"$response"
}

wanted() { [[ -z "$ONLY" || "$ONLY" == "$1" ]]; }
read_tool() { wanted "$1" || return 0; call "$1" "$2" || true; }
# write_tool TOOL ARGS: only with --apply (or --only on an explicit request that also has --apply)
write_tool() {
    wanted "$1" || return 0
    if [[ "$APPLY" != true ]]; then echo "  skip $1 (write tool, needs --apply)" >&2; return 0; fi
    call "$1" "$2" || true
}

echo "== connections (ADMIN)"
conns="$(call list_github_connections '{}' || echo '{}')"
CONN="$(jq -r '(.connections // .content // .)[0].id // empty' <<<"$conns" 2>/dev/null || true)"
if [[ -n "$CONN" ]]; then
    read_tool get_github_connection "$(jq -nc --argjson id "$CONN" '{id:$id}')"
    read_tool test_github_connection "$(jq -nc --argjson id "$CONN" '{id:$id}')"
    cur="$(call get_github_connection "$(jq -nc --argjson id "$CONN" '{id:$id}')" 2>/dev/null || echo '{}')"
    write_tool update_github_connection "$(jq -nc --argjson id "$CONN" --argjson c "$cur" '{id:$id,displayName:($c.displayName // "")}')"
    write_tool set_github_connection_enabled "$(jq -nc --argjson id "$CONN" --argjson c "$cur" '{id:$id,enabled:($c.enabled // true)}')"
else
    echo "  (no connection yet: create one in Admin -> GitHub App)" >&2
fi
if [[ -n "$DELETE_CONN" ]]; then write_tool delete_github_connection "$(jq -nc --argjson id "$DELETE_CONN" '{id:$id,confirm:true}')"; fi

echo "== import and runs"
write_tool import_github_repos '{"wait":false}'
runs="$(call list_github_import_runs '{"page":0,"size":5}' || echo '{}')"
RUN="$(jq -r '(.runs // .content // .)[0].id // empty' <<<"$runs" 2>/dev/null || true)"
read_tool get_github_import_run "$(jq -nc --arg r "$RUN" 'if $r == "" then {} else {runId:($r|tonumber)} end')"

echo "== repositories"
repos="$(call list_github_repositories '{"page":0,"size":5}' || echo '{}')"
REPO="$(jq -r '(.repositories // .content // .)[0].id // empty' <<<"$repos" 2>/dev/null || true)"
read_tool get_github_summary '{}'
if [[ -n "$REPO" ]]; then
    read_tool get_github_repository "$(jq -nc --argjson id "$REPO" '{id:$id}')"
    read_tool list_github_repo_alerts "$(jq -nc --argjson id "$REPO" '{repositoryId:$id}')"
    read_tool list_github_repo_contacts "$(jq -nc --argjson id "$REPO" '{repositoryId:$id}')"
    current="$(call get_github_repository "$(jq -nc --argjson id "$REPO" '{id:$id}')" 2>/dev/null | jq -c '.ownerEmail // null' 2>/dev/null || echo null)"
    write_tool set_github_repo_owner_email "$(jq -nc --argjson id "$REPO" --argjson e "${current:-null}" '{repositoryId:$id,ownerEmail:$e}')"
    write_tool create_github_repo_alert_exception "$(jq -nc --argjson id "$REPO" '{repositoryId:$id,reason:"example script, removed again"}')"
else
    echo "  (no repository yet: run import.sh first)" >&2
fi
exc="$(call list_github_repo_alert_exceptions '{}' || echo '{}')"
EXC="$(jq -r '(.exceptions // .content // .)[]? | select(.reason == "example script, removed again") | .id' <<<"$exc" 2>/dev/null | head -1 || true)"
[[ -z "$EXC" ]] || write_tool delete_github_repo_alert_exception "$(jq -nc --argjson id "$EXC" '{id:$id}')"

echo "== owner resolution"
write_tool run_github_owner_discovery '{"dryRun":false,"limit":5}'
read_tool run_github_owner_discovery '{"dryRun":true,"limit":5}'
if [[ "$APPLY" == true && -n "$CONTACT_REPO" && -n "$CONTACT_ID" ]]; then
    call confirm_github_repo_contact "$(jq -nc --argjson r "$CONTACT_REPO" --argjson c "$CONTACT_ID" '{repositoryId:$r,contactId:$c}')" || true
    [[ "$REJECT" != true ]] || call reject_github_repo_contact "$(jq -nc --argjson r "$CONTACT_REPO" --argjson c "$CONTACT_ID" '{repositoryId:$r,contactId:$c}')" || true
else
    echo "  skip confirm_github_repo_contact / reject_github_repo_contact (need --apply --contact-repo --contact-id)" >&2
fi
read_tool list_github_identity_links '{"page":0,"size":5}'
write_tool create_github_identity_link '{"instance":"github.com","login":"example-fake-login","email":"example.fake@corp.example"}'
links="$(call list_github_identity_links '{"search":"example-fake-login"}' || echo '{}')"
LINK="$(jq -r '(.links // .content // .)[0].id // empty' <<<"$links" 2>/dev/null || true)"
[[ -z "$LINK" ]] || write_tool delete_github_identity_link "$(jq -nc --argjson id "$LINK" '{id:$id}')"
write_tool import_github_identity_links '{"rows":[{"instance":"github.com","login":"example-fake-two","email":"example.two@corp.example"}]}'
links="$(call list_github_identity_links '{"search":"example-fake-two"}' || echo '{}')"
LINK="$(jq -r '(.links // .content // .)[0].id // empty' <<<"$links" 2>/dev/null || true)"
[[ -z "$LINK" ]] || write_tool delete_github_identity_link "$(jq -nc --argjson id "$LINK" '{id:$id}')"

echo "== owner email mappings"
read_tool list_github_owner_email_mappings '{}'
write_tool create_github_owner_email_mapping '{"owner":"example-fake-org","email":"team.fake@corp.example"}'
maps="$(call list_github_owner_email_mappings '{}' || echo '{}')"
MAP="$(jq -r '(.mappings // .)[]? | select(.owner == "example-fake-org") | .id' <<<"$maps" 2>/dev/null | head -1 || true)"
if [[ -n "$MAP" ]]; then
    write_tool update_github_owner_email_mapping "$(jq -nc --argjson id "$MAP" '{id:$id,email:"team.fake2@corp.example"}')"
    write_tool delete_github_owner_email_mapping "$(jq -nc --argjson id "$MAP" '{id:$id}')"
fi
write_tool import_github_owner_email_mappings '{"rows":[{"owner":"example-fake-org-two","email":"team.two@corp.example"}]}'
maps="$(call list_github_owner_email_mappings '{}' || echo '{}')"
MAP="$(jq -r '(.mappings // .)[]? | select(.owner == "example-fake-org-two") | .id' <<<"$maps" 2>/dev/null | head -1 || true)"
[[ -z "$MAP" ]] || write_tool delete_github_owner_email_mapping "$(jq -nc --argjson id "$MAP" '{id:$id}')"
write_tool discover_github_owner_email_mappings '{"dryRun":true}'

echo "== notifications"
read_tool send_github_repo_alerts '{"dryRun":true,"thresholdDays":30}'
policy_args="$(jq -nc --arg d "$DOMAINS" 'if $d == "" then {policy:"digest"} else {policy:"digest",allowedDomains:($d|split(","))} end')"
read_tool preview_github_repo_notifications "$policy_args"
read_tool list_github_repo_notifications '{"page":0,"size":5}'
if [[ "$APPLY" == true && "$SEND_MAIL" == true ]]; then
    wanted send_github_repo_notifications && { call send_github_repo_notifications "$(jq -c '. + {confirm:true}' <<<"$policy_args")" || true; }
else
    echo "  skip send_github_repo_notifications (needs --apply --send-mail --allowed-domains)" >&2
fi

echo "== webhooks and collectors (ADMIN)"
read_tool get_github_webhook_status '{}'
read_tool list_github_webhook_deliveries '{"page":0,"size":5}'
read_tool list_github_collectors '{}'
