#!/usr/bin/env bash
# The whole account-ticket (Cyber Defence) test suite in one command.
#
# Usage: ./scripts/test/test-ticket-suite.sh [--quick | --live]
#   (no option)  everything
#   --quick      shell-client stub test, frontend unit tests, backend tests; no stack, no secrets
#   --live       MCP, REST, shell-client and browser tests on a disposable stack
#
# The live part starts its own stack on ports 18080/14321 through run-isolated-e2e.sh and drops
# its database afterwards. It needs pass-cli, a local MariaDB (with `mariadb` on PATH), a Java 25
# JAVA_HOME, Google Chrome, and `npm ci` done in src/frontend and tests/e2e.
#
# A part that cannot run is reported as NOT RUN, never as passed.
# Exit codes: 0 everything that ran passed, 1 setup error, 2 usage, 3 at least one part failed.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
cd "$REPO_ROOT"

MODE=all
case "${1:-}" in
    "") ;;
    --quick) MODE=quick ;;
    --live) MODE=live ;;
    --live-stage) MODE=stage ;;   # internal: runs inside the isolated runner
    --help|-h) sed -n '2,15p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) echo "Unknown option: $1" >&2; exit 2 ;;
esac

RESULTS=()
FAILED=0
# part <name> <command...>
part() {
    local name="$1" rc=0; shift
    echo; echo "=== $name"
    "$@" || rc=$?
    if (( rc == 0 )); then RESULTS+=("PASS     $name")
    else RESULTS+=("FAIL     $name (exit $rc)"); FAILED=$((FAILED + 1)); fi
}
summary() {
    echo; echo "=== ticket suite summary"
    printf '%s\n' "${RESULTS[@]}"
    (( FAILED == 0 )) || exit 3
}

frontend_tests() {
    (cd src/frontend && node --experimental-strip-types --import ./test/register.mjs --test \
        src/services/securityTicketLogic.test.ts src/services/securityTicketService.test.ts \
        src/components/workspaceNav.test.ts src/components/mcpPermissionSelection.test.ts)
}

backend_tests() {
    ./scripts/runbackendtests.sh --tests 'com.secman.service.cyberdef.*' --tests 'com.secman.mcp.tools.CyberdefTicket*' \
        --tests 'com.secman.controller.CyberdefTicket*' --tests 'com.secman.service.McpDelegationTicketPermissionTest' \
        --tests 'com.secman.mcp.McpToolPermissionsTest'
}

browser_tests() {
    (cd tests/e2e && npx --no-install playwright test ticket-system.spec.ts --project=chrome --reporter=list)
}

if [[ "$MODE" == stage ]]; then
    part "MCP lifecycle" ./scripts/test/test-e2e-mcp-cyberdef-ticket-lifecycle.sh
    part "REST API" ./scripts/test/test-e2e-ticket-rest.sh
    part "shell clients against a live backend" ./scripts/test/test-e2e-ticket-clients.sh
    part "browser UI" browser_tests
    summary
    exit 0
fi

if [[ "$MODE" != live ]]; then
    part "shell clients against a stub" ./scripts/test/cyberdef-scripts-test.sh
    part "frontend unit tests" frontend_tests
    # While the Gradle test task is switched off, running it would report a success that tested nothing.
    if grep -Eq '^[[:space:]]*enabled = false // never run tests' src/backendng/build.gradle.kts; then
        RESULTS+=("NOT RUN  backend unit and integration tests (test task disabled in src/backendng/build.gradle.kts)")
    else
        part "backend unit and integration tests" backend_tests
    fi
fi

if [[ "$MODE" != quick ]]; then
    for tool in pass-cli mariadb jq npx; do
        command -v "$tool" >/dev/null || { echo "Required command not found: $tool" >&2; exit 1; }
    done
    "${JAVA_HOME:+$JAVA_HOME/bin/}java" -version 2>&1 | head -1 | grep -q '"25' \
        || { echo "Set JAVA_HOME to a Java 25 JDK" >&2; exit 1; }
    [[ -d tests/e2e/node_modules && -d src/frontend/node_modules ]] \
        || { echo "Run npm ci in tests/e2e and src/frontend first" >&2; exit 1; }
    # A low hourly limit and one override domain make those two rules testable.
    part "live stack (MCP, REST, shell clients, browser)" env CYBERDEF_MAX_TICKETS_PER_HOUR=25 \
        CYBERDEF_RECIPIENT_OVERRIDE_DOMAINS=allowed.e2e.test \
        ./scripts/test/run-isolated-e2e.sh -- "$SCRIPT_DIR/test-ticket-suite.sh" --live-stage
fi
summary
