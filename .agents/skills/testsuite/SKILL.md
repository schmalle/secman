---
name: testsuite
description: >
  Run and repair secman's fast test tier — the part that does not need a running
  stack: backend unit + integration tests (Gradle, external MariaDB), CLI tests,
  frontend unit tests (node:test), the frontend `npm ci && npm run build` gate,
  the `.claude`/`.agents` skill-sync check, and the self-tests for the OWASP
  and code-hygiene gates — then report name-reference
  coverage per area via `./scripts/test-coverage-report.sh` and name the biggest
  gaps. Fixes failures it finds, looping up to 5 iterations. Use this skill when
  the user says "run the tests", "run the test suite", "testsuite", "unit tests",
  "are the tests green", "test coverage", "check coverage", "where are we
  untested", "gradle test", "npm test", or asks what still needs test coverage.
  This is the fast tier only. `/finalizer` owns the full build/startup and
  `/e2ejs` / `/e2evulnexception` gates for the combined change before merge.
context: fork
---

> **Sync policy (two-way, mandatory)**: This file and
> `.claude/skills/testsuite/SKILL.md` are one skill kept in two harness trees
> — Codex reads this copy, Claude Code reads the other. Whichever copy an
> agent edits, the same change is ported to the other **in the same commit**;
> translate harness-specific mechanics rather than copying verbatim (e.g.
> `sandbox_permissions: "require_escalated"` ↔ Bash tool
> `dangerouslyDisableSandbox: true`). `.claude/skills/` is the tie-breaker
> when the two disagree — that is a conflict rule, not a licence to edit one
> side only. Verify with `./scripts/check-skill-sync.sh` (exit 0) before
> calling the change done. See `CLAUDE.md` §"Tooling Conventions" and
> `AGENTS.md` §Skills.

# Test suite — fast tier run, repair, and coverage evaluation

> Safety update: runbackendtests.sh now creates and deletes a disposable test
> database. Integration tests use a random port. Preserve any already-running
> backend/frontend; the old port-8080 stop instructions below do not apply.
> Direct Gradle test runs without the disposable database marker fail closed.

You run every test in this repo that does **not** need a running backend and
frontend, fix what fails, and then tell the user where the coverage actually is.

The fast tier covers units and database-backed integration behavior. `/finalizer`
owns the slower assembled-system build/startup and E2E gates once for the combined
change before merge; focused worker runs do not trigger those gates.

## Scope fence

**In scope:** `./gradlew :backendng:test`, `./gradlew :cli:test`, the frontend
unit tests and build gate, `./scripts/check-skill-sync.sh`,
`./scripts/test/owasp-check-test.sh`, `./scripts/test/humanizer-scan-test.sh`,
and `./scripts/test-coverage-report.sh`.

**Out of scope:** starting the backend or frontend, `/e2ejs`,
`/e2evulnexception`, Playwright under `tests/e2e/`, and anything that imports
data. Do not start or stop the regular stack; integration tests use a disposable
database and a separate Micronaut context.

Report focused validation as **ready for integration**. `/finalizer` owns
the combined-change build/startup and E2E gates before merge. Do not trigger
those gates merely because this skill tested or fixed a worker task.

---

## Step 1 — Preserve the running stack

Do not stop backend or frontend services. The integration-test Micronaut context
uses port -1 and the test database is separate from the running application.

## Step 2 — Backend tests

`runbackendtests.sh` creates a marked disposable schema and a user confined to
it. Run outside the sandbox so it can reach local MariaDB and `pass-cli`. There
is no fallback to a persistent test database.

```bash
./scripts/runbackendtests.sh
```

> The test schema is `create-drop`. Direct Gradle test invocation without
> the isolated schema marker fails before running tests.

Integration tests fail rather than skip when no database is reachable. A
connection error at startup is therefore an environment finding to report, not a
code bug to fix — say so plainly instead of "fixing" tests to skip.

Read the HTML report at `src/backendng/build/reports/tests/test/index.html` for
anything the console truncates.

## Step 3 — CLI tests

```bash
./gradlew :cli:test
```

These are Picocli argument-contract tests: no database, no network.

## Step 4 — Frontend

```bash
cd src/frontend && npm ci && npm test && npm run build
```

All three matter and they fail differently:

- **`npm ci`** fails when `package-lock.json` and `package.json` disagree. That
  is a real finding — it means CLAUDE.md's frontend gate has been unrunnable for
  everyone. Fix with `npm install` (which rewrites the lock file), then re-run
  `npm ci` to confirm, and call it out in the report.
- **`npm test`** runs `node --test` over `src/**/*.test.ts` with the resolver
  hook in `src/frontend/test/`. See docs/TESTING.md §Frontend for the two rules
  that trip people up: imports resolve `.ts` only, and JSX cannot be imported.
- **`npm run build`** is the type-check gate. A test-only change can still break
  it, so never skip it after editing frontend source.

## Step 5 — Skill sync and the static gate self-tests

```bash
./scripts/check-skill-sync.sh
./scripts/test/owasp-check-test.sh
./scripts/test/humanizer-scan-test.sh
./scripts/test/full-stack-lock-test.sh
./scripts/test/cyberdef-scripts-test.sh
./scripts/test/mcp-credentials-test.sh
```

The two trees — `.claude/skills/` (Claude Code) and `.agents/skills/` (Codex) —
carry the same skills and must move together in **both** directions: an edit in
either tree belongs in the other in the same commit. The script reports drift and
never edits either tree — decide per finding which side is newer and port it by
hand. `.claude/skills/` is the tie-breaker only when neither side is clearly
newer.

`owasp-check-test.sh` is the self-test for `./scripts/owasp-check.sh`, the
static OWASP gate behind `/secure-code`. It plants a deliberately vulnerable
fixture per rule, asserts the rule fires at the right severity, then plants the
repo's *approved* pattern for the same risk and asserts the rule stays silent.
It runs entirely inside a throwaway git repo under `/tmp` and touches nothing
here. Treat a failure as a real regression: a scanner rule that stopped matching
reports OK forever and nobody finds out.

`full-stack-lock-test.sh` verifies atomic reservation, contention failure,
cleanup after an early exit, stale-lock preservation and subsequent reuse without
starting services or accessing MariaDB.

`cyberdef-scripts-test.sh` runs every `scripts/cyberdef/` client against a loopback stub
MCP server (python3 stdlib), so it needs no stack and no credentials. It checks request
construction, recipient overrides, dry runs, batching, cursor handling and error codes.

`mcp-credentials-test.sh` checks the `--secrets pass|aws` resolver in `scripts/lib/mcp-credentials.sh`
with stub `pass-cli` and `aws` executables: precedence, both backends, the re-exec loop guard, a
missing secret key, and that no secret reaches a command line or an error message.

`humanizer-scan-test.sh` is the same arrangement for `./scripts/humanizer-scan.sh`,
the code-hygiene gate behind `/humanizer`. It asserts both directions per rule —
a violation fires, and clean code stays silent — and several of its silent cases
pin house style the scanner once flagged by mistake (`// --- Section ---`
dividers, Go's short receiver names, emoji in CLI output). Its length assertions
check the exact measured line count, not merely that a rule fired: every desync
bug that scanner has had reported a wildly wrong number while still firing.

## Step 6 — Coverage evaluation

```bash
./scripts/test-coverage-report.sh
```

This is **name-reference coverage**, not line coverage: for each production unit
it asks whether any test file mentions its name. There is no JaCoCo/Kover in this
build, so no line data exists.

Read the numbers with both biases in mind, and say so when you report them:

- `service`, `util`, `frontend-utils`, `frontend-services` are close to honest —
  those units are normally reached by unit tests or not at all.
- `controller` and `mcp-tools` **understate** coverage badly. The E2E gates and
  `tests/e2e/` drive controllers over HTTP without naming a Kotlin class, and
  `McpToolPermissionsTest` asserts over all 85 MCP tools in one table.

Never quote the total as "test coverage" without that caveat. A percentage that
gets repeated without its meaning is worse than no number.

## Step 7 — Fix loop

For each failure, classify before editing:

| Symptom | Classification | Action |
|---|---|---|
| Assertion failure in a test whose subject you just changed | stale test | update the test to the new intended behaviour |
| Assertion failure in code you did not touch | probable real bug | fix the source, keep the test |
| `BindException: 8080` | environment | back to step 1 |
| Connection error at Micronaut startup | environment | report; `TEST_DB_*` unset or DB unreachable |
| `ERR_MODULE_NOT_FOUND` for a `.tsx` path in `npm test` | test design | extract the logic into a sibling `.ts` module (docs/TESTING.md §Frontend) |
| Passes alone, fails in the suite | shared state | unique fixtures (`"host-${System.nanoTime()}"`), clean up in `@AfterEach` |

Re-run only the affected tier after a fix, then the full tier once at the end.
**Maximum 5 iterations.** If it is still red, stop and report what remains and
why — do not delete, `@Disabled`, or weaken an assertion to reach green. A test
that was deleted to make a run pass is the single most expensive thing this skill
could produce.

## Step 8 — Extend coverage, if asked

When the user asked to *add* tests rather than just run them, pick targets from
step 6's uncovered list in this order:

1. Security controls (sanitizers, validators, permission predicates) — a
   regression here is a vulnerability that a green build and green E2E both miss.
2. Logic duplicated in two places — the test's job is to assert the two copies
   still agree, because nothing else will notice them diverging.
3. Pure functions with branchy edge cases (dates, parsing, formatting).

Skip thin CRUD controllers and DTOs; a test that restates the mapping adds
maintenance, not signal.

Follow the conventions in docs/TESTING.md: `<Class>Test.kt` with `ID-NNN:`
`@DisplayName`s for Kotlin, `<module>.test.ts` next to the module for frontend.
**Do not introduce a new test dependency** — `junit-jupiter-params` is not on the
classpath, so `@ParameterizedTest` will not compile; loop inside a plain `@Test`
with an `.as(...)` description instead.

## Report

Report once, at the end:

1. **Per-tier result** — backend / CLI / frontend unit / frontend build /
   skill-sync / owasp-gate self-test, each pass or fail with counts.
2. **What you fixed**, and for each: was it a stale test or a real bug?
3. **What is still red**, and why, if you exhausted the iteration budget.
4. **Coverage table** from step 6, with the understatement caveat.
5. **The next three targets** worth testing, chosen by the step 8 ranking.
6. State that `/finalizer` owns combined-change merge gates; this report is ready for integration.

State plainly what did not run. An environment that could not reach the test
database, or a Gradle distribution that could not be downloaded, means the
backend tier is **unknown** — never report it as passing.
