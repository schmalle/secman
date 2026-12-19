#!/usr/bin/env bash
# Dependabot edge-collector endpoint over real HTTP: POST /api/integrations/v1/dependabot-snapshots.
# Registers a DEPENDABOT_COLLECTOR scanner and a service user through the API, posts the canonical fixture and
# a two-page run (complete=false, then true) with curl and asserts: accepted/duplicate counts, byte-identical
# replay is idempotent, removal is limited to the run's owner logins and to the collector's own repositories,
# 401 anonymous, 403 for a user that is not the assigned service user, 422 for another instance, 413 over 5 MiB.
#
# Scope: the HTTP contract. A real `secman-dependabot collect --submit` run against a GitHub stub lives in
# secman_source (scripts/e2e-dependabot-connected.sh) and needs a TLS-terminating SecMan, so it is not run here.
# Scanners cannot be deleted through the API; the disposable database is dropped by the runner. Users are removed.
#
# Mutating: run only through the isolated runner:
#   ./scripts/test/run-isolated-e2e.sh -- ./scripts/test/test-e2e-github-collector.sh
#
# Exit codes: 0 all assertions passed, 1 setup/runtime error, 2 usage or not isolated, 3 assertion failed.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/../.." && pwd)"
for arg in "$@"; do
    case "$arg" in
        --help|-h) sed -n '2,15p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 0 ;;
        *) echo "Unknown option: $arg" >&2; exit 2 ;;
    esac
done
for tool in curl jq openssl head; do
    command -v "$tool" >/dev/null || { echo "Required command not found: $tool" >&2; exit 1; }
done

BASE_URL="${SECMAN_E2E_BACKEND_URL:-}"
# shellcheck source=lib/isolated-target.sh
source "$SCRIPT_DIR/lib/isolated-target.sh"
secman_test_require_isolated || exit 2
: "${SECMAN_E2E_ADMIN_NAME:?not set by the isolated runner}" "${SECMAN_E2E_ADMIN_PASS:?not set by the isolated runner}"

FIXTURE="$ROOT_DIR/docs/contracts/dependabot-snapshot-v1.json"
INSTANCE="ghe.corp.example.com"
TAG="$(openssl rand -hex 4)"
WORK="$(umask 077 && mktemp -d)"
PASS_WORD="$(openssl rand -hex 12)Aa1!"          # generated per run, never printed
SERVICE_USER="e2e-collector-$TAG"; OTHER_USER="e2e-collector-other-$TAG"
SERVICE_ID=""; OTHER_ID=""; SCANNER_ID=""
FAILURES=0; PASSES=0

pass() { PASSES=$((PASSES + 1)); echo "ok   - $1"; }
fail() { FAILURES=$((FAILURES + 1)); echo "FAIL - $1" >&2; }
expect_eq() { if [[ "$2" == "$3" ]]; then pass "$1"; else fail "$1 (expected '$3', got '$2')"; fi; }

API_STATUS=""; API_BODY=""
# api JAR METHOD PATH [json-file]: REST call with the cookie jar JAR (use - for none).
api() {
    local out; out="$(mktemp -p "$WORK")"
    local args=(-sS -o "$out" -w '%{http_code}' -X "$2" "$BASE_URL$3")
    [[ "$1" != "-" ]] && args+=(-b "$1")
    [[ -n "${4:-}" ]] && args+=(-H 'Content-Type: application/json' --data-binary "@$4")
    API_STATUS="$(curl "${args[@]}")"; API_BODY="$(cat "$out")"; rm -f "$out"
}
json_file() { local f; f="$(mktemp -p "$WORK")"; printf '%s' "$1" > "$f"; echo "$f"; }
login() {
    local jar="$1" user="$2" pass="$3" status
    status="$(curl -sS -o /dev/null -w '%{http_code}' -c "$jar" -H 'Content-Type: application/json' -X POST "$BASE_URL/api/auth/login" \
        --data "$(jq -nc --arg u "$user" --arg p "$pass" '{username:$u,password:$p}')")"
    [[ "$status" == 200 ]] || { echo "login failed for $user (HTTP $status)" >&2; exit 1; }
}

teardown() {
    local rc=$?
    trap - EXIT
    set +e
    [[ -n "$SERVICE_ID" ]] && api "$WORK/admin.jar" DELETE "/api/users/$SERVICE_ID"
    [[ -n "$OTHER_ID" ]] && api "$WORK/admin.jar" DELETE "/api/users/$OTHER_ID"
    rm -rf "$WORK"
    if (( FAILURES > 0 )); then echo "$FAILURES assertion(s) failed, $PASSES passed" >&2; exit 3; fi
    (( rc == 0 )) && echo "all $PASSES assertions passed"
    exit "$rc"
}
trap teardown EXIT

# ---- setup: two ordinary users and a collector scanner assigned to the first -------------------------------
login "$WORK/admin.jar" "$SECMAN_E2E_ADMIN_NAME" "$SECMAN_E2E_ADMIN_PASS"
for name in "$SERVICE_USER" "$OTHER_USER"; do
    api "$WORK/admin.jar" POST /api/users "$(json_file "$(jq -nc --arg u "$name" --arg e "$name@example.test" --arg p "$PASS_WORD" '{username:$u,email:$e,password:$p,roles:["USER"]}')")"
    [[ "$API_STATUS" =~ ^20 ]] || { echo "could not create $name (HTTP $API_STATUS)" >&2; exit 1; }
    if [[ "$name" == "$SERVICE_USER" ]]; then SERVICE_ID="$(jq -er '.id' <<<"$API_BODY")"; else OTHER_ID="$(jq -er '.id' <<<"$API_BODY")"; fi
done
login "$WORK/service.jar" "$SERVICE_USER" "$PASS_WORD"
login "$WORK/other.jar" "$OTHER_USER" "$PASS_WORD"

api "$WORK/admin.jar" POST /api/integrations/v1/scanners "$(json_file "$(jq -nc --arg n "e2e collector $TAG" --argjson u "$SERVICE_ID" --arg i "$INSTANCE" \
    '{name:$n,source:"DEPENDABOT_COLLECTOR",serviceUserId:$u,staleAfterHours:24,enabled:true,githubInstance:$i}')")"
[[ "$API_STATUS" =~ ^20 ]] || { echo "could not register the collector (HTTP $API_STATUS)" >&2; exit 1; }
SCANNER_ID="$(jq -er '.id' <<<"$API_BODY")"
expect_eq "the scanner reports its instance" "$(jq -r '.githubInstance' <<<"$API_BODY")" "$INSTANCE"

# page SCANNER COLLECTED_AT COMPLETE REPOS_JSON|-  -> file with the snapshot (REPOS_JSON replaces the fixture's repositories)
page() {
    local out; out="$(mktemp -p "$WORK")"
    jq -c --argjson s "$1" --arg at "$2" --argjson c "$3" --arg repos "$4" \
        '.scannerId=$s | .collectedAt=$at | .complete=$c | if $repos != "-" then .repositories=($repos|fromjson) else . end' "$FIXTURE" > "$out"
    echo "$out"
}
repo() { jq -nc --argjson id "$1" --arg name "$2" '{githubRepoId:$id,fullName:$name,archived:false,visibility:"private",defaultBranch:"main",pushedAt:null,alertsStatus:"DISABLED",counts:{critical:0,high:0,medium:0,low:0},alerts:[],ownerEvidence:null}'; }
repos() { local IFS=,; echo "[$*]"; }
repo_state() { # github repo id -> removed|active|absent
    api "$WORK/admin.jar" GET "/api/github/repositories?instance=$INSTANCE&includeRemoved=true&size=200"
    jq -r --argjson id "$1" '[.content[] | select(.githubRepoId==$id)] | if length==0 then "absent" elif .[0].removedAt then "removed" else "active" end' <<<"$API_BODY"
}

# ---- 1. canonical fixture ---------------------------------------------------------------------------------
api "$WORK/service.jar" POST /api/integrations/v1/dependabot-snapshots "$(page "$SCANNER_ID" 2026-12-19T05:40:00Z true -)"
expect_eq "fixture: HTTP 200" "$API_STATUS" 200
expect_eq "fixture: scannerId is echoed" "$(jq -r '.scannerId' <<<"$API_BODY")" "$SCANNER_ID"
expect_eq "fixture: two repositories accepted" "$(jq -r '.accepted' <<<"$API_BODY")" 2
expect_eq "fixture: nothing removed" "$(jq -r '.removed' <<<"$API_BODY")" 0
RUN_ID="$(jq -r '.runId' <<<"$API_BODY")"
expect_eq "fixture: payments is stored" "$(repo_state 4711)" active

# ---- 2. byte-identical replay -----------------------------------------------------------------------------
api "$WORK/service.jar" POST /api/integrations/v1/dependabot-snapshots "$(page "$SCANNER_ID" 2026-12-19T05:40:00Z true -)"
expect_eq "replay: HTTP 200" "$API_STATUS" 200
expect_eq "replay: nothing accepted again" "$(jq -r '.accepted' <<<"$API_BODY")" 0
expect_eq "replay: both are duplicates" "$(jq -r '.duplicates' <<<"$API_BODY")" 2
expect_eq "replay: same run" "$(jq -r '.runId' <<<"$API_BODY")" "$RUN_ID"

# ---- 3. two pages, removal scoping -----------------------------------------------------------------------
# An earlier run knows three repositories of two owners; the later run reports only owner "platform".
OLD="$(page "$SCANNER_ID" 2026-12-18T05:00:00Z true "$(repos "$(repo 9001 platform/kept)" "$(repo 9002 platform/gone)" "$(repo 9003 otherorg/untouched)")")"
api "$WORK/service.jar" POST /api/integrations/v1/dependabot-snapshots "$OLD"
expect_eq "old run: three accepted" "$(jq -r '.accepted' <<<"$API_BODY")" 3
P1="$(page "$SCANNER_ID" 2026-12-20T05:00:00Z false "$(repos "$(repo 9001 platform/kept)")")"
P2="$(page "$SCANNER_ID" 2026-12-20T05:00:00Z true "$(repos "$(repo 9004 platform/new)")")"
api "$WORK/service.jar" POST /api/integrations/v1/dependabot-snapshots "$P1"
expect_eq "page 1: nothing removed (complete=false)" "$(jq -r '.removed' <<<"$API_BODY")" 0
RUN2="$(jq -r '.runId' <<<"$API_BODY")"
api "$WORK/service.jar" POST /api/integrations/v1/dependabot-snapshots "$P2"
expect_eq "page 2: same run as page 1" "$(jq -r '.runId' <<<"$API_BODY")" "$RUN2"
expect_eq "page 2: the unreported repository of a reported owner is removed" "$(repo_state 9002)" removed
expect_eq "page 2: a reported repository stays" "$(repo_state 9001)" active
expect_eq "page 2: a repository of an owner not in the run stays" "$(repo_state 9003)" active

# ---- 4. refusals ------------------------------------------------------------------------------------------
api - POST /api/integrations/v1/dependabot-snapshots "$(page "$SCANNER_ID" 2026-12-21T05:00:00Z true -)"
expect_eq "anonymous: 401" "$API_STATUS" 401
api "$WORK/other.jar" POST /api/integrations/v1/dependabot-snapshots "$(page "$SCANNER_ID" 2026-12-21T05:00:00Z true -)"
expect_eq "a user that is not the assigned service user: 403" "$API_STATUS" 403
api "$WORK/admin.jar" POST /api/integrations/v1/dependabot-snapshots "$(page "$SCANNER_ID" 2026-12-21T05:00:00Z true -)"
expect_eq "ADMIN without the assignment: 403" "$API_STATUS" 403
BAD="$(mktemp -p "$WORK")"; jq -c '.instance="github.com"' "$FIXTURE" | jq -c --argjson s "$SCANNER_ID" '.scannerId=$s' > "$BAD"
api "$WORK/service.jar" POST /api/integrations/v1/dependabot-snapshots "$BAD"
expect_eq "another instance: 422" "$API_STATUS" 422
BIG="$(mktemp -p "$WORK")"; head -c $((5 * 1024 * 1024 + 1)) /dev/zero | tr '\0' ' ' > "$BIG"
api "$WORK/service.jar" POST /api/integrations/v1/dependabot-snapshots "$BIG"
expect_eq "over 5 MiB: 413" "$API_STATUS" 413

# ---- 5. listing -------------------------------------------------------------------------------------------
api "$WORK/admin.jar" GET /api/integrations/v1/dependabot-collectors
expect_eq "listing: the collector shows its last run status" \
    "$(jq -r --argjson id "$SCANNER_ID" '.[] | select(.scannerId==$id) | .lastRunStatus' <<<"$API_BODY")" SUCCESS
api "$WORK/other.jar" GET /api/integrations/v1/dependabot-collectors
expect_eq "listing: a plain user gets 403" "$API_STATUS" 403
