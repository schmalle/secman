---
name: github-dependabot-e2e
description: >
  Run the isolated end-to-end tests of the GitHub Dependabot owner notification feature against a
  fake GitHub: the full flow (connection, import job, owner discovery, preview, send into the SMTP
  sink, domain filter, alreadySent, rate-limit and forbidden scenarios), every GitHub MCP tool as an
  allowed and a forbidden user, the webhook receiver (HMAC, dedupe, size limit, switched off) and the
  Dependabot edge-collector endpoint. Prepares the stub certificate and trust store, runs each driver
  through the isolated runner and iteratively fixes failures (max 5 iterations). Use when the user
  says "github dependabot e2e", "test the github notifications", "does the dependabot mail work",
  "github webhooks e2e", "collector e2e", or after a change to the GitHub import, owner resolution,
  notification, webhook or collector code.
---

> **Sync policy (two-way, mandatory)**: This file and
> `.agents/skills/github-dependabot-e2e/SKILL.md` are one skill kept in two harness
> trees — Claude Code reads this copy, Codex reads the other. Whichever copy an agent
> edits, the same change is ported to the other **in the same commit**; translate
> harness-specific mechanics rather than copying verbatim (e.g. Bash tool
> `dangerouslyDisableSandbox: true` ↔ `sandbox_permissions: "require_escalated"`).
> `.claude/skills/` is the tie-breaker when the two disagree — that is a conflict rule,
> not a licence to edit one side only. Verify with `./scripts/check-skill-sync.sh`
> (exit 0) before calling the change done. See `CLAUDE.md` §"Tooling Conventions" and
> `AGENTS.md` §Skills.

# GitHub Dependabot E2E — Iterative Fix Loop

> **Database-safety override:** every driver below mutates the database and runs only inside
> `./scripts/test/run-isolated-e2e.sh -- <driver and arguments>`. The runner starts and stops
> its own stack on test-only ports and removes its disposable database. Never start the regular
> 8080/4321 stack for this skill and never run a driver directly. No test uses real GitHub or
> real mail: GitHub is `scripts/test/github-api-stub.py`, mail goes to the runner's loopback sink.

You are an orchestration agent. Prepare the stub trust once, run the four drivers through the
runner, and **iteratively fix every failure** until all pass or the retry budget is spent. Start
tool calls immediately; load `docs/GITHUB_REPOS.md` §Testing only when a failure needs it.

## The four drivers

| Driver | Covers | Needs the stub trust |
|---|---|---|
| `test-e2e-github-dependabot.sh` | connection test, import job, owner discovery, preview, send to the sink, owner and oversight mails, `--allowed-domains` rejection, `alreadySent`, rate-limit / forbidden / foreign-`Link` scenarios | yes |
| `test-e2e-mcp-github-dependabot.sh` | every GitHub MCP tool as an allowed and a forbidden delegated user, fixtures created and removed | yes |
| `test-e2e-github-webhooks.sh` | signed delivery 202, bad signature 401, replay duplicate, oversize 413, switched off 404 | no |
| `test-e2e-github-collector.sh` | `POST /api/integrations/v1/dependabot-snapshots` and the collector tools | no |

## Phase 0 — Prepare the stub trust (once per session)

The backend only talks https on port 443 to hosts in `SECMAN_GITHUB_ALLOWED_API_HOSTS`, and a
loopback host must also be in `SECMAN_GITHUB_PRIVATE_API_HOSTS`. The stub's certificate is trusted
through a copy of the JDK trust store plus that one certificate, passed to every JVM with
`JAVA_TOOL_OPTIONS`. The production policy is never relaxed. Nothing is installed system-wide.

```bash
./scripts/test/test-e2e-github-dependabot.sh --prepare .e2e-logs/github-stub
```

Port 443 must be bindable by the current user: root, or on Linux
`sudo sysctl net.ipv4.ip_unprivileged_port_start=443`; macOS allows it. If it is not, stop and tell
the user; do not change the backend's port rule and do not add a bypass. Delete
`.e2e-logs/github-stub` when the skill ends (it holds a throwaway key).

## Phase 1 — Run the drivers

Run each with Bash tool `dangerouslyDisableSandbox: true` (the runner needs `pass-cli`), one after the
other (the runner reserves the host-wide full-stack lock; a busy lock exits 2, retry later):

```bash
STUB=.e2e-logs/github-stub
GH_ENV=(SECMAN_GITHUB_ALLOWED_API_HOSTS=localhost SECMAN_GITHUB_PRIVATE_API_HOSTS=localhost
        "JAVA_TOOL_OPTIONS=-Djavax.net.ssl.trustStore=$PWD/$STUB/truststore.p12 -Djavax.net.ssl.trustStorePassword=changeit")

env "${GH_ENV[@]}" ./scripts/test/run-isolated-e2e.sh -- \
  ./scripts/test/test-e2e-github-dependabot.sh --stub-dir "$PWD/$STUB" --verbose \
  2>&1 | tee .e2e-logs/e2e-github-dependabot-run-1.log

env "${GH_ENV[@]}" ./scripts/test/run-isolated-e2e.sh -- \
  ./scripts/test/test-e2e-mcp-github-dependabot.sh --stub-dir "$PWD/$STUB" \
  2>&1 | tee .e2e-logs/e2e-mcp-github-dependabot-run-1.log

SECMAN_GITHUB_WEBHOOKS_ENABLED=true SECMAN_GITHUB_WEBHOOKS_MAX_BODY_BYTES=4096 \
  ./scripts/test/run-isolated-e2e.sh -- ./scripts/test/test-e2e-github-webhooks.sh \
  2>&1 | tee .e2e-logs/e2e-github-webhooks-run-1.log
./scripts/test/run-isolated-e2e.sh -- ./scripts/test/test-e2e-github-webhooks.sh --expect-disabled \
  2>&1 | tee .e2e-logs/e2e-github-webhooks-off-run-1.log

./scripts/test/run-isolated-e2e.sh -- ./scripts/test/test-e2e-github-collector.sh \
  2>&1 | tee .e2e-logs/e2e-github-collector-run-1.log
```

Exit codes: 0 passed, 1 setup or runtime error, 2 usage or not isolated (also: a missing runner
variable, port 443 not bindable, a busy lock), 3 assertion failed. The summary line names the count.

## Phase 2 — Classify a failure

| Symptom | Likely cause | Where to look |
|---|---|---|
| exit 2, "must carry SECMAN_GITHUB_ALLOWED_API_HOSTS…" | the runner command lacks the host or trust variables | Phase 1 command; `lib/github-stub.sh` |
| "the GitHub stub did not start" | port 443 not bindable, or something already listens | stub log in the error text; `--stub-port` only if the policy also allows it (it does not: 443 only) |
| connection `test` answers `success:false`, PKIX or handshake error | the backend JVM does not trust the stub certificate | `JAVA_TOOL_OPTIONS` reached the backend? see `.e2e-logs/backend.log` first lines |
| "API base URL rejected" | allowed/private host variables not inherited | `GithubApiHostPolicy`, `OutboundUrlPolicy` (port must be 443) |
| run `PARTIAL`/`FAILURE` in the normal scenario | stub route missing or a response shape changed | the stub request log (`/__stub/requests`), `GithubAppClientService`, `scripts/test/github-api-stub.py` |
| payments or ledger has no recipient | owner discovery rules, trusted domains, identity link instance host | `GithubOwnerResolver`, `GithubEvidenceClient`; instance host is `localhost` |
| `sent` below 3 or `failed` above 0 | no active email configuration, sink not on `SMTP_PORT`, domain filter | `EmailService`, `GithubNotificationService`; the driver creates the sink config itself |
| a tool is not refused for the forbidden user | missing guard or `CALLING` entry | `McpToolPermissions`, the tool's `execute()`; `McpToolPermissionsTest` |
| webhook 404 in enabled mode | the two `SECMAN_GITHUB_WEBHOOKS_*` variables are not on the runner command | webhook driver header |
| collector 401/403 | scanner assignment or service user | `GithubCollectorService`, `docs/INTEGRATION_RESULTS.md` |

Backend stack traces: `tail -200 .e2e-logs/backend.log` (the runner's log directory is printed at its start).

## Phase 3 — Fix and re-run

1. Fix in source (backend, stub, driver or docs). A stub or driver change needs no restart; backend
   changes are picked up because the runner starts a fresh stack on every run.
2. Re-run only the driver that failed, then the whole set once at the end. Increment the log suffix.
3. Guard rails: max **5** iterations; if the same assertion fails twice with the same message, stop and
   report instead of trying a third variation. Never delete or weaken an assertion to reach green, never
   relax `GithubApiHostPolicy`, `OutboundUrlPolicy` or any security filter to make the stub reachable.
4. A change to the backend contract must also keep `scripts/check-integration-contract.sh --run` green.

## Phase 4 — Report

Report per driver: exit code, assertion counts, log path, and what was fixed. List what was not run.
Delete `.e2e-logs/github-stub`. These drivers do not replace `/e2ejs` and `/e2evulnexception`, which
`/finalizer` still owns before merge.
