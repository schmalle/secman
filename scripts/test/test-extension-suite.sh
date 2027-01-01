#!/usr/bin/env bash
# The extension result chain (web and source checker to SecMan) in one command. Run on request only.
#
# Usage: ./scripts/test/test-extension-suite.sh --quick | --live
#   (no option)  print this help and run nothing
#   --quick      script checks, equal contract fixtures, extension and frontend unit tests;
#                no stack, no secrets
#   --live       backend tests on a disposable database, then the end-to-end driver on a
#                disposable stack
#
# --live needs pass-cli, a local MariaDB (with `mariadb` on PATH), a Java 25 JAVA_HOME, jq, uv,
# openssl and `npm ci` done in src/frontend. It starts its own stack through run-isolated-e2e.sh.
#
# A part that cannot run is reported as NOT RUN, never as passed.
# Exit codes: 0 everything that ran passed, 1 setup error, 2 usage, 3 at least one part failed.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
cd "$REPO_ROOT"

usage() { sed -n '2,15p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; }
case "${1:-}" in
    "" | --help | -h) usage; exit 0 ;;
    --quick) MODE=quick ;;
    --live) MODE=live ;;
    *) echo "Unknown option: $1" >&2; usage >&2; exit 2 ;;
esac

RESULTS=()
FAILED=0
not_run() { RESULTS+=("NOT RUN  $1"); echo; echo "=== $1: NOT RUN"; }
E2E_STEP="end-to-end driver"
# part <name> <command...>; from the end-to-end step, exit 4 means "passed as far as it ran,
# some of it did not run". From any other step it is a failure.
part() {
    local name="$1" rc=0; shift
    echo; echo "=== $name"
    "$@" || rc=$?
    [[ $rc != 4 || $name != "$E2E_STEP" ]] || rc=not-run
    case $rc in
        0) RESULTS+=("PASS     $name") ;;
        not-run) RESULTS+=("NOT RUN  $name (parts did not run, see output; the rest passed)") ;;
        *) RESULTS+=("FAIL     $name (exit $rc)"); FAILED=$((FAILED + 1)) ;;
    esac
}
summary() {
    echo; echo "=== extension suite summary"
    printf '%s\n' "${RESULTS[@]}"
    (( FAILED == 0 )) || exit 3
}

script_checks() {
    local file
    for file in scripts/test/test-extension-suite.sh scripts/test/test-e2e-extension-results.sh \
        scripts/check-integration-contract.sh scripts/runbackendtests.sh; do
        bash -n "$file" || return 1
    done
    [[ ! -f extensions/secman_web_check/scripts/scan-recurring.sh ]] \
        || bash -n extensions/secman_web_check/scripts/scan-recurring.sh || return 1
    [[ ! -f extensions/secman_source/scripts/scan-to-secman.sh ]] \
        || sh -n extensions/secman_source/scripts/scan-to-secman.sh || return 1
    ./scripts/check-skill-sync.sh
}

# fixtures <client> <file...>
fixtures() {
    local client="$1" file rc=0; shift
    for file in "$@"; do
        cmp "docs/contracts/$file" "extensions/$client/tests/fixtures/$file" || rc=1
    done
    return $rc
}

# Runs with no SecMan setting from the caller's shell, so that no test can reach a real server.
unit_tests() { # unit_tests <client>
    (
        cd "extensions/$1"
        for name in $(compgen -e SECMAN_); do unset "$name"; done
        PYTHONDONTWRITEBYTECODE=1 .venv/bin/python -m pytest -q -p no:cacheprovider
    )
}

quick() {
    local client
    part "script checks" script_checks
    if command -v shellcheck >/dev/null; then
        part "shellcheck" shellcheck -x -S warning scripts/test/test-extension-suite.sh scripts/test/test-e2e-extension-results.sh
    else
        not_run "shellcheck (not installed)"
    fi
    for client in secman_ai_github secman_visual_check secman_web_check secman_source; do
        local files=(integration-run-v1.json)
        [[ $client != secman_web_check ]] || files+=(integration-direct-run-v1.json)
        [[ $client != secman_web_check && $client != secman_source ]] \
            || files+=(integration-run-v2.json integration-direct-run-v2.json)
        if [[ -d "extensions/$client" ]]; then part "contract fixtures $client" fixtures "$client" "${files[@]}"
        else not_run "contract fixtures $client (not checked out)"; fi
    done
    for client in secman_web_check secman_source; do
        if [[ -x "extensions/$client/.venv/bin/python" ]]; then part "unit tests $client" unit_tests "$client"
        else not_run "unit tests $client (not checked out or no .venv)"; fi
    done
    if [[ -d src/frontend/node_modules ]]; then part "frontend unit tests" npm --prefix src/frontend test
    else not_run "frontend unit tests (run npm ci in src/frontend first)"; fi
}

backend_tests() {
    ./scripts/runbackendtests.sh --tests '*Integration*Test' --tests '*Pqc*Test' --tests '*ScanTargetKeyParityTest' \
        --tests 'com.secman.mcp.McpToolPermissionsTest' --console=plain
}

live() {
    local tool
    for tool in pass-cli mariadb jq openssl; do
        command -v "$tool" >/dev/null || { echo "Required command not found: $tool" >&2; exit 1; }
    done
    "${JAVA_HOME:+$JAVA_HOME/bin/}java" -version 2>&1 | head -1 | grep -q '"25' \
        || { echo "Set JAVA_HOME to a Java 25 JDK" >&2; exit 1; }
    part "backend unit and integration tests" backend_tests
    if [[ -d src/frontend/node_modules ]]; then
        part "$E2E_STEP" env SECMAN_PRIVACY_NOTIFICATION_ALLOWED_DOMAINS=example.com \
            ./scripts/test/run-isolated-e2e.sh -- "$SCRIPT_DIR/test-e2e-extension-results.sh"
    else
        not_run "$E2E_STEP (run npm ci in src/frontend first)"
    fi
}

"$MODE"
summary
