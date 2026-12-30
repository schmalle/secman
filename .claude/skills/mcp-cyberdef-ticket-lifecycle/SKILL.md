---
name: mcp-cyberdef-ticket-lifecycle
description: >
  Run the isolated end-to-end test that creates, queries and retires CYBERDEF
  account tickets through MCP: dry run, create, duplicate, batch, get by id, key
  and external reference, scoped lists, close and reopen from both sides, the
  update feed, and the checks that no delete tool exists and an outsider sees
  nothing. Use when the user says "ticket e2e", "cyberdef lifecycle", "test
  tickets via mcp", or asks whether tickets can be created, queried and removed
  over MCP.
---

> **Sync policy (two-way, mandatory)**: This file and
> `.agents/skills/mcp-cyberdef-ticket-lifecycle/SKILL.md` are one skill
> kept in two harness trees. Port every change to the counterpart in the same
> commit, translating harness-specific mechanics. Verify with
> `./scripts/check-skill-sync.sh`.

# MCP CYBERDEF ticket lifecycle

SecMan has no ticket deletion by design (`docs/CYBERDEF_TICKETS.md`): a finding is
retired by closing it, and the ticket stays readable with its history. This test
proves create, query and retire, and that no delete tool is exposed.

> **Database-safety rule:** the driver mutates data. Run it only inside
> `./scripts/test/run-isolated-e2e.sh -- <driver>`. The runner starts and stops its
> own stack on test-only ports and drops its disposable database. Never run the
> driver against the regular 8080/4321 stack.

## Run

Start scripts and the runner need Bash tool `dangerouslyDisableSandbox: true`
(Proton Pass). Wrap the run in `caffeinate -i`: a sleeping host breaks long runs.

```bash
mkdir -p .e2e-logs
set -o pipefail
caffeinate -i ./scripts/test/run-isolated-e2e.sh -- \
  ./scripts/test/test-e2e-mcp-cyberdef-ticket-lifecycle.sh --verbose \
  2>&1 | tee .e2e-logs/e2e-mcp-cyberdef-ticket-lifecycle.log
```

The driver creates a CYBERDEF user, an account owner mapped to a synthetic account
and an outsider, then mints its own MCP key bound to exactly those users (the
runner's shared key is bound to the admin and cannot delegate to them).

Success is exit 0 and the line `all N assertions passed`. Exit 3 means an
assertion failed; read the `FAIL -` lines. Exit 2 means the driver was not started
through the runner.

## When it fails

Decide first whether the product or the test is wrong. Several early failures were
test assumptions, not bugs: the list `size` is clamped to 200 rather than rejected,
the update feed withholds events younger than 5 seconds, and `POST /api/user-mappings`
maps the caller's own address (the bulk endpoint takes explicit emails). Use the
five-iteration fix budget shared with the other E2E skills, and fix a real product
defect in its own commit with a regression test.

This skill covers MCP only. For REST, shell clients and the browser pages too, use
`ticket-testsuite`. The backend-side equivalent is
`./scripts/runbackendtests.sh --tests 'com.secman.mcp.tools.CyberdefTicket*'`, which runs
nothing while `tasks.test` is switched off in `src/backendng/build.gradle.kts`.

Never commit or push on the user's behalf unless asked.
