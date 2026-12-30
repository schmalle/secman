---
name: ticket-testsuite
description: >
  Run and repair the full test suite of the account-ticket (Cyber Defence /
  security ticket) system: shell clients, frontend unit tests, and on a
  disposable stack the MCP lifecycle, the REST API, the shell clients against a
  live backend and the browser pages. Use when the user says "ticket tests",
  "ticket testsuite", "test the ticket system", "test security tickets", "test
  cyberdef tickets", or after a change to ticket code, UI or scripts.
---

> **Sync policy (two-way, mandatory)**: This file and
> `.agents/skills/ticket-testsuite/SKILL.md` are one skill
> kept in two harness trees. Port every change to the counterpart in the same
> commit, translating harness-specific mechanics. Verify with
> `./scripts/check-skill-sync.sh`.

# Ticket system test suite

One command, `./scripts/test/test-ticket-suite.sh`. What each part covers is listed in
`docs/CYBERDEF_TICKETS.md` §Tests and samples.

> **Database-safety rule:** the live parts mutate data. The suite starts them through
> `./scripts/test/run-isolated-e2e.sh` on ports 18080/14321 with a disposable database.
> Never run a driver against the regular 8080/4321 stack.

## Run

| Command | Runs | Needs |
|---|---|---|
| `./scripts/test/test-ticket-suite.sh --quick` | script stub test, frontend unit tests, backend tests | node, jq, python3 |
| `./scripts/test/test-ticket-suite.sh --live` | MCP, REST, shell clients, browser | see below |
| `./scripts/test/test-ticket-suite.sh` | both | see below |

The live part needs Bash tool `dangerouslyDisableSandbox: true` (Proton Pass), a local MariaDB with
`mariadb` on `PATH`, a Java 25 `JAVA_HOME`, Google Chrome, and `npm ci` done in
`src/frontend` and `tests/e2e`. Wrap it in `caffeinate -i`.

```bash
mkdir -p .e2e-logs
set -o pipefail
caffeinate -i ./scripts/test/test-ticket-suite.sh 2>&1 | tee .e2e-logs/ticket-suite.log
```

## Read the result

The run ends with one line per part: `PASS`, `FAIL` or `NOT RUN`. Exit 0 means every
part that ran passed, 3 means a part failed, 1 means a prerequisite is missing.

**Report every `NOT RUN` line to the user.** While `tasks.test` is switched off in
`src/backendng/build.gradle.kts`, the backend ticket tests do not run, and Gradle would
report success without testing anything. Do not switch it on without being asked.

## When it fails

Read the `FAIL -` lines, then `.e2e-logs/isolated-<id>/backend.log` for stack traces.
Decide whether the product or the test is wrong. Use a budget of five fix iterations,
fix a product defect with a regression test, and never delete or weaken an assertion
to get a green run. Re-run one driver alone with
`./scripts/test/run-isolated-e2e.sh -- ./scripts/test/<driver>.sh`.

## Adding a ticket feature

Add its assertion to the matching driver: `test-e2e-ticket-rest.sh`,
`test-e2e-mcp-cyberdef-ticket-lifecycle.sh`, `test-e2e-ticket-clients.sh` or
`tests/e2e/ticket-system.spec.ts`. Shared fixtures are in `scripts/test/lib/ticket-e2e.sh`.

Never commit or push on the user's behalf unless asked.
