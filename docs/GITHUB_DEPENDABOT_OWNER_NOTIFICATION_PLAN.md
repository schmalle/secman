# Plan: Dependabot ingestion and repository-owner notification

Status: **implemented (2026-12-19) — see docs/GITHUB_REPOS.md; this document records the design rationale**. Written 2026-12-19 against `dev` at `f9aeb61`,
revision 2 (owner decisions from 2026-12-19 recorded in §2). All phases 0 to 7 shipped; deviations are listed in the "Implementation notes" of the design document.

Companion documents:

- [`GITHUB_DEPENDABOT_OWNER_NOTIFICATION_DESIGN.md`](GITHUB_DEPENDABOT_OWNER_NOTIFICATION_DESIGN.md):
  SecMan backend design (data model, algorithms, REST/MCP/CLI, configuration, runbook) and the
  rules shared by both implementations.
- [`GITHUB_DEPENDABOT_SECMAN_SOURCE_DESIGN.md`](GITHUB_DEPENDABOT_SECMAN_SOURCE_DESIGN.md):
  secman_source design (standalone mode without SecMan, and connected mode as an edge collector).

## 1. Goal

1. Ingest the number of open Dependabot alerts per GitHub repository (all severities)
   **automatically**: a scheduler in SecMan, near-real-time webhooks, and a collector for
   tenants SecMan cannot reach.
2. Cover **public github.com** and **company tenants** at the same time: GitHub Enterprise Cloud
   (incl. Enterprise Managed Users), GHE.com data residency (`api.<tenant>.ghe.com`) and GitHub
   Enterprise Server (`https://<host>/api/v3`).
3. Mail each repository's owner, also when no owner metadata exists, by deriving the owner from
   custom properties, the application register, CODEOWNERS, repository admins and verified
   recent committers. Mails go out **only on a manual command** (CLI or MCP).
4. Run the **same logic without SecMan**: secman_source must be able to collect, resolve owners
   and notify on its own.
5. Ship documentation, test scripts and example scripts with every phase.

## 2. Decisions (2026-12-19)

| # | Question | Decision | Consequence in this plan |
|---|---|---|---|
| 1 | Org custom property for the owner | Assume it does **not** exist; if it exists it is the **preferred** source | Both paths designed (design §5.2): property present → authoritative and decisive; absent → inference chain |
| 2 | Digest schedule | Notification mails are sent **only by a manual command** via MCP or CLI | No notification scheduler. Import stays automatic. Retries are also manual (`--retry-failed`) |
| 3 | LOW-confidence contacts | **Ignore LOW entirely** | LOW sources are not collected or stored. Commit activity only counts when the committer's identity is verified (signature-verified commit, OAuth link, SCIM or manual link) |
| 4 | Recipient for unowned repos | **SECCHAMPION and ADMIN users** in SecMan | "Oversight" mail to every enabled ADMIN/SECCHAMPION user listing unowned and escalated repos |
| 5 | Domain restriction | **Optional CLI flag** with a set of allowed domains | `--allowed-domains` on CLI, `allowedDomains` on MCP, same in secman_source; optional server-side ceiling |
| 6 | Webhooks / edge collector | **Both** | Phases 5 and 7 are core, not optional |
| 7 | Without SecMan | All logic also in secman_source; unowned repos go to an email given on the CLI | secman_source standalone mode (Phase 6) with `--unowned-recipient`; shared specification and test vectors keep both implementations identical (Phase 3a) |
| 8 | Documentation | Required | §7 lists every document per phase |
| 9 | Test scripts | Required | §8 |
| 10 | Example scripts | Required | §9 |
| 11 | MCP parity | Every SecMan function must also be an MCP tool | Design §7.2 maps every endpoint to a tool; one security exception for private keys, §10 |

## 3. What already exists (do not rebuild it)

SecMan already has a working first version (`docs/GITHUB_REPOS.md`, Flyway V238–V241):

| Piece | Where | Notes |
|---|---|---|
| GitHub App auth (RS256 JWT → installation token), GHES API base URL | `service/GithubAppClientService.kt`, `domain/GithubAppConfig.kt` | **One** active config, **one** installation |
| Repo inventory + open alert import | `service/GithubRepoImportService.kt` → `github_repository`, `github_repo_dependabot_alert`, `github_repo_finding_snapshot` | Counts **critical/high only**; manual trigger (UI, CLI, MCP) |
| `github_instance` column on repos | unique key `uk_github_instance_repo_id` | Multi-instance is half-prepared already |
| 30-day "not decreasing" owner mail | `service/GithubRepoAlertService.kt`, `email-templates/github-repo-alert.*` | Pure DB; manual CLI/MCP trigger (matches decision 2) |
| Owner email: per-repo field, owner-login → email mapping, CSV, public-profile discovery | `GithubOwnerEmailMappingService`, `GithubOwnerEmailDiscoveryService` | Org-level only; no per-repo person |
| Alert exceptions | `github_repo_alert_exception` | Reused by every policy |
| UI | `/github-repos` (`GithubRepoTabs.tsx`, `GithubRepoManagement.tsx`, `GithubOwnerEmailMappings.tsx`), `/admin/github-config` | |
| MCP | 6 tools (`import_github_repos`, `send_github_repo_alerts`, owner-mapping list/create/delete/discover) | Repositories, alerts, exceptions, config have **no** MCP tool yet |
| Link from source scanner | `integration_subject.github_repository_id` | secman_source scans `GithubRepository` subjects via REST v1 |
| App-register link | `application_register.github_repository_url`, `business_owner`, `application_manager` | Not used for ownership yet |
| GitHub OAuth login | `OAuthService.getUserInfo` reads GitHub `id`/`login` | Login is not stored |
| Loopback SMTP sink for tests | `scripts/test/smtp-sink.py` | Reused by the new E2E scripts |

**secman_source** already authenticates to github.com, GHES and GHE.com with a PAT or GitHub App
(`github_repos.py`, `github_endpoint.py`), with Proton Pass and AWS Secrets Manager launchers
(`startrepos-pass.sh`, `startrepos-aws.sh`). It has no Dependabot, ownership or mail code.

**Architecture decision**: two equal implementations of one specification.

- **SecMan backend** is the importer and notifier wherever it can reach GitHub.
- **secman_source** runs the same rules standalone, or feeds SecMan as an edge collector.
- A versioned specification with **shared test vectors** (`docs/contracts/github-owner-resolution-v1.json`)
  is run by both test suites, so the Kotlin and Python implementations cannot drift silently.

## 4. Gap analysis

### 4.1 Defects in the current code (Phase 0)

| # | Defect | Effect | Location |
|---|---|---|---|
| D1 | A primary rate-limit response (403/429 with `x-ratelimit-remaining: 0`, no `retry-after`) is treated as "Dependabot disabled" | Repo written as 0/0 and its alert rows **deleted** until the next good run, so an alert run in between skips it silently. A 0/0 snapshot is also stored; 30 days later it can be picked as the baseline, and the repo then counts as "not decreased" | `GithubAppClientService.countOpenDependabotAlerts`, `send` |
| D2 | Disabled/inaccessible repos also store a 0/0 snapshot | Corrupts the baseline used for the non-decrease rule | `GithubRepoImportService.persistRepo` |
| D3 | The `Link: rel="next"` URL is fetched with the bearer token without checking its host | A misbehaving proxy or GHES front end can redirect the installation token to another host (A10) | `countOpenDependabotAlerts` (`url = response.nextLink`) |
| D4 | `apiBaseUrl` accepts `http://` and any host | JWT and installation token could go out in clear text; no SSRF boundary (A02/A10) | `GithubAppConfig.validate` |
| D5 | `htmlUrl` goes unescaped into `<a href="…">` in the mail | HTML injection if the value is ever not from GitHub (A03) | `GithubRepoAlertService.renderHtmlEmail` |
| D6 | `findAll()` plus two queries per repo in the alert run | Unbounded load and N+1 queries (A04, optimizer gate) | `GithubRepoAlertService.sendGithubRepoAlerts` |
| D7 | Repos removed from the installation stay forever with their last counts | Stale repos keep being alerted | import service |
| D8 | Single-slot installation token cache | Thrashes once more than one installation/connection exists | `GithubAppClientService.cachedToken` |
| D9 | `owner`/`repo` path segments are not validated before interpolation | Low risk today (values come from GitHub) but this is the only guard | `countOpenDependabotAlerts` |

### 4.2 Missing capabilities

| Need | Today | Phase |
|---|---|---|
| github.com **and** company tenant(s) at once, every installation | one config, one installation | 1 |
| All severities; efficient org-wide collection | critical/high; one call per repo | 1 |
| Automatic import with run history and a cluster-wide lease | manual | 2 |
| Shared rules and test vectors for two implementations | — | 3a |
| Owner without metadata; custom property preferred when present | org-level mapping only | 3b |
| Manual notification command with policies, domain flag, oversight mail, outbox | one policy, no outbox | 4 |
| Webhooks | — | 5 |
| Everything without SecMan | — | 6 |
| Unreachable tenants feed SecMan | — | 7 |
| MCP for every function | 6 of ~30 functions | each phase |

## 5. Target architecture

```
                   ┌───────────────────── GitHub (any mix of instances) ─────────────────────┐
                   │  github.com │ GHEC / EMU │ <tenant>.ghe.com │ GHES (/api/v3)               │
                   └──────┬───────────────▲───────────────────────────────┬────────────────────┘
          REST (App token)│               │webhooks (HMAC)                │REST (App or PAT)
                          ▼               │                               ▼
 ┌──────────────── SecMan backend ────────┴─────────┐       ┌──────────── secman_source ───────────────┐
 │ Scheduler (daily) ─┐                              │       │ secman-dependabot collect   (cron/timer) │
 │ Webhook queue ─────┼─▶ Import (lease, runs)       │       │ secman-dependabot owners                 │
 │ CLI/MCP/UI job ────┘        │                     │       │ secman-dependabot notify   (manual)      │
 │                             ▼                     │       │      │                                   │
 │  repos, alerts, snapshots  ◀── collector submit ──┼───────┤ connected mode: submit ──────────────────┤
 │                             │                     │       │ standalone mode: local SQLite state,     │
 │  Owner resolver (spec v1) ──┘                     │       │   owner resolver (spec v1), SMTP mail,   │
 │                             │                     │       │   unowned → --unowned-recipient          │
 │  Notify (manual CLI/MCP only)                     │       └──────────────────────────────────────────┘
 │   owners ─▶ EmailService (outbox)                 │
 │   unowned/escalated ─▶ ADMIN + SECCHAMPION users  │       Shared: docs/contracts/github-owner-resolution-v1.json
 └───────────────────────────────────────────────────┘               docs/contracts/dependabot-snapshot-v1.json
```

## 6. Phases

Each phase is one PR into `dev` from `task/github-dependabot-<phase>` (secman CLAUDE.md branch
rule). secman_source phases land on its own `dev` with its commit guard. Every phase ships its
own documentation (§7), tests (§8), example scripts (§9) and MCP tools for any new function.

### Phase 0: harden the existing import (secman)

- D1/D2: one response classifier (`OK`, `DISABLED`, `FORBIDDEN`, `RATE_LIMITED`, `ERROR`); only
  `OK` replaces alert rows and writes a snapshot; `RATE_LIMITED` stops the run.
- D3: follow `nextLink` only when scheme, host and port equal the connection's API base.
- D4: `https` only; host in `secman.github.allowed-api-hosts`; private addresses only for hosts in
  `secman.github.private-api-hosts` (GHES). Extend `OutboundUrlPolicy` with that opt-in.
- D5: escape `htmlUrl`; render with `EmailTemplateRenderer`.
- D6: page the alert run; batch-load exceptions and baselines.
- D9: validate owner/name (same regex as secman_source `validate_full_name`) and URL-encode.
- MCP: none new. Docs: `GITHUB_REPOS.md` §Troubleshooting (rate limits).
- **Acceptance**: a simulated 403 with `x-ratelimit-remaining: 0` leaves counts, alert rows and
  snapshots unchanged and is reported in the import result's `errors`; a `Link` to a foreign
  host is refused.

### Phase 1: multiple tenants, all installations, all severities (secman)

- `github_app_config` becomes a list of **connections**, several enabled at once; columns
  `display_name`, `instance_host`, `allowed_organizations`, `owner_discovery_enabled`.
- Enumerate installations via `GET /app/installations`; token cache per (connection, installation).
- Org installations: stream `GET /orgs/{org}/dependabot/alerts?state=open`; per-repo fallback.
- `github_repository`: connection, installation, `medium_count`, `low_count`, `alerts_status`,
  `last_alerts_ok_at`, `last_import_error`, `last_seen_at`, `removed_at`, `visibility`,
  `default_branch`, `pushed_at`. Snapshots gain medium/low. Alerts upsert with `first_seen_at`.
- Connection test reports granted vs required App permissions.
- MCP: `list_github_connections`, `get_github_connection`, `test_github_connection`,
  `set_github_connection_enabled`, `update_github_connection` (no secret fields, §10),
  `delete_github_connection`, `list_github_repositories`, `get_github_repository`,
  `list_github_repo_alerts`, `get_github_summary`.
- Migration V321. **Acceptance**: a github.com and a GHES connection import side by side;
  the same `owner/name` on both instances gives two rows.

### Phase 2: automatic import (secman)

- `GithubDependabotImportScheduler` (cron `secman.github.import.cron`, default `0 40 5 * * ?`,
  off unless `secman.github.import.enabled=true`).
- `github_import_run` history, `github_import_lease` (one import across all pods; manual
  triggers share it and get 409).
- `POST /api/github/import/jobs` → 202 `{runId}`; `GET /api/github/import/runs[/{id}]`;
  rate-limit reserve; ETags on listings; incremental owner discovery after import.
- CLI `import-github-repos --wait`; MCP `import_github_repos` returns the run,
  `get_github_import_run`, `list_github_import_runs`.
- Migration V322 (runs and lease; contacts follow in V323). **Acceptance**: two backend instances produce one run per day; a manual
  trigger during a run returns 409 with the running id.

### Phase 3a: shared specification and test vectors (secman, copied to secman_source)

Before any owner code is written:

- `docs/contracts/github-owner-resolution-v1.json`: versioned test vectors. Each case gives
  inputs (custom property values, CODEOWNERS text, collaborators, teams, commits with
  `verification`, identity links, application-register rows, org mappings, configuration,
  `allowedDomains`) and the expected output (contacts with source/confidence/evidence key,
  final recipients, unowned flag, rejected recipients).
- `docs/contracts/dependabot-snapshot-v1.json`: collector payload example (Phase 7).
- Design §5 and §6 are the normative text; the vectors are the executable form.
- `scripts/check-integration-contract.sh` gains byte comparisons with
  `extensions/secman_source/tests/fixtures/` and runs both parity test suites.
- At least 40 cases, including: property present/absent/invalid/disallowed domain,
  CODEOWNERS variants, team maintainers, bots/noreply filtering, unverified commits ignored,
  signature-verified committers, ties, `allowedDomains` narrowing, unowned.

### Phase 3b: owner resolution (secman)

- Tables `github_repo_contact`, `github_identity_link` (V323).
- Custom property path **first** (decision 1): if a configured property holds a valid address,
  it is the only recipient source for that repo; the inference chain still runs for display.
  If the property is absent, empty or invalid, the inference chain decides.
- Inference chain (HIGH/MEDIUM only, decision 3): application register, CODEOWNERS, repo
  admins, verified recent committers, org mapping.
- Identity links from GitHub OAuth sign-in, manual/CSV entry, SCIM (GHEC) and
  signature-verified commits.
- UI: recipients with source/confidence, candidate list with Confirm/Reject/Set manually.
- MCP: `list_github_repo_contacts`, `confirm_github_repo_contact`, `reject_github_repo_contact`,
  `set_github_repo_owner_email`, `run_github_owner_discovery`, `list_/create_/delete_github_identity_link`,
  `import_github_identity_links` (rows array).
- Passes all Phase 3a vectors. **Acceptance**: with the property present, only its address is a
  recipient; without it, a repo whose verified committer `alice` made 30 of the last 40 commits
  gets alice's address as MEDIUM with evidence.

### Phase 4: manual notifications (secman)

- No scheduler (decision 2). `POST /api/github/notifications/send` and `/preview` with
  `{policy, allowedDomains?, retryFailed?, onlyRepository?, force?}`.
- Policies: `DIGEST` (open alerts at or above `minSeverity`, default HIGH, with a NON_DECREASE
  section), `NON_DECREASE` (the existing 30-day rule; existing endpoint stays), `NEW_CRITICAL`
  (critical alerts first seen since the previous send of that policy).
- Recipients: contacts at the highest present level (MEDIUM or above), filtered by
  `EmailAddressValidator`, the optional server ceiling `secman.github.notify.allowed-recipient-domains`
  and the per-call `allowedDomains` (intersection when both are set).
- **Oversight mail** (decision 4) to every enabled user with ADMIN or SECCHAMPION
  (`UserRepository.findByRolesContainingAny`): unowned repos, repos whose recipients were all
  rejected by the domain filter, escalated non-decreasing repos, repos with non-OK alert status.
  The domain filter applies to these users too.
- Outbox `github_repo_notification` (V324) with unique event key; `retryFailed` resends failed rows.
- CLI `notify-github-repo-owners --policy … [--dry-run] [--allowed-domains a,b] [--retry-failed]`;
  existing `alert-github-repo-owners` keeps working and gains `--allowed-domains`.
- MCP: `preview_github_repo_notifications`, `send_github_repo_notifications`,
  `list_github_repo_notifications`; existing `send_github_repo_alerts` gains `allowedDomains`;
  exceptions `list_/create_/delete_github_repo_alert_exception`.
- **Acceptance**: preview equals the real run; a second send in the same period sends nothing;
  a recipient outside `--allowed-domains` is reported, not mailed, and its repo appears in the
  oversight mail.

### Phase 5: webhooks (secman)

- `POST /api/public/github/webhooks/{connectionId}`: HMAC-SHA256 with a per-connection secret,
  delivery-id dedupe, 1 MiB body limit, enqueue only; a worker refreshes the repo through the API.
- Events: `dependabot_alert`, `repository`, `installation_repositories`, `custom_property_values`.
- MCP: `list_github_webhook_deliveries`, `get_github_webhook_status` (no secret exposure).
- **Acceptance**: a signed `dependabot_alert.created` updates the repo within one worker cycle;
  bad signature → 401 and nothing queued; a replayed delivery id is ignored.

### Phase 6: secman_source standalone (secman_source)

Full logic without SecMan (decision 7). See the secman_source design.

- New entry point `secman-dependabot` with `collect`, `owners`, `notify`, `status`,
  `identities` sub-commands; local SQLite state (stdlib `sqlite3`, no new dependency).
- Mail via stdlib `smtplib` (STARTTLS or TLS), credentials from Proton Pass **and** AWS Secrets
  Manager (both providers in the same change, per secman_source AGENTS.md).
- Unowned and escalated repos → `--unowned-recipient EMAIL` (required in standalone `notify`).
- Passes the same Phase 3a vectors.
- Launchers `startdependabot.sh`, `startdependabot-pass.sh`, `startdependabot-aws.sh`.

### Phase 7: connected mode / edge collector (secman + secman_source)

- secman: `POST /api/integrations/v1/dependabot-snapshots` (assigned service user, scanner kind
  `DEPENDABOT_COLLECTOR`), same persistence path as Phase 1; MCP `list_github_collectors`.
- secman_source: `secman-dependabot collect --submit` posts snapshots and owner evidence.
  In connected mode `notify` refuses to run (SecMan notifies, so no double mails) unless
  `--standalone` is given explicitly.
- Contract fixture `dependabot-snapshot-v1.json` in both repos; `/integration-contract-test`.

## 7. Documentation deliverables

| Phase | Document |
|---|---|
| 0–5 | `docs/GITHUB_REPOS.md` rewritten from the design doc as phases land; `docs/CLI.md`, `docs/MCP.md`, `docs/ENVIRONMENT.md`, `docs/DATAPRIVACY.md`, `docs/TESTING.md`; CLAUDE.md API table, MCP list and Recent Changes |
| 3a | `docs/contracts/README` section on the owner-resolution vectors and how to add a case |
| 5 | Webhook setup in `GITHUB_REPOS.md` (GitHub side and SecMan side) |
| 6 | secman_source `README.md`, `docs/dependabot.md` (user guide), `docs/dependabot-architecture.md`, `docs/secret-providers.md` (new fields for both providers) |
| 7 | `docs/INTEGRATION_RESULTS.md` (collector endpoint), secman_source `docs/secman-integration.md` |
| all | Operator runbook (design §13), coworker onboarding: "How the owner is found" one-pager in `GITHUB_REPOS.md` |

## 8. Test deliverables

| Repo | Test | Content |
|---|---|---|
| secman | unit/service tests (`*Github*Test`) | classifier, link pinning, CODEOWNERS parser, commit verification filter, ranking, recipients, outbox keys, templates |
| secman | `GithubOwnerResolutionVectorsTest` | runs every case of `github-owner-resolution-v1.json` |
| secman | integration tests (disposable MariaDB) | migrations V321–V325, lease, outbox dedupe, paging |
| secman | controller + MCP tests | RBAC matrix per endpoint and per tool (LISTING, CALLING, guard) |
| secman | `scripts/test/github-api-stub.py` | stdlib stub of the GitHub REST API: installations, repos, org/repo alerts, properties, CODEOWNERS, collaborators, teams, commits, SCIM; scenario switches for rate limit, disabled, foreign `Link` host |
| secman | `scripts/test/test-e2e-github-dependabot.sh` | through `run-isolated-e2e.sh`: connection to the stub, import job, owner discovery, preview, send to `smtp-sink.py`, assertions on received mails, oversight mail to ADMIN/SECCHAMPION, `--allowed-domains`, cleanup |
| secman | `scripts/test/test-e2e-mcp-github-dependabot.sh` | calls **every** GitHub MCP tool once with an allowed and a forbidden delegated user |
| secman | `scripts/test/test-e2e-github-webhooks.sh` | signed, unsigned, replayed and oversized deliveries |
| secman | skill `/github-dependabot-e2e` in `.claude/skills/` **and** `.agents/skills/` | wraps the three scripts; `check-skill-sync.sh` must pass |
| secman_source | `tests/test_dependabot_*.py` | collector, classifier, link pinning, resolver, notifier, state store, CLI, both secret launchers with fake secrets |
| secman_source | `tests/test_owner_resolution_vectors.py` | same vectors as SecMan |
| secman_source | `scripts/e2e-dependabot-standalone.sh` | stub GitHub (copied stub) + local SMTP sink, full collect → owners → notify, unowned to `--unowned-recipient` |
| secman_source | `scripts/e2e-dependabot-connected.sh` | collector submit against the SecMan isolated stack (run from secman's runner) |

No test calls real GitHub or sends real mail. Fixtures use `example.com`/`corp.example`.

## 9. Example deliverables

| Repo | Path | Shows |
|---|---|---|
| secman | `scripts/examples/github-dependabot/import.sh` | start an import job, wait, print run summary |
| secman | `scripts/examples/github-dependabot/notify-preview.sh` | preview each policy with `--allowed-domains` |
| secman | `scripts/examples/github-dependabot/notify-send.sh` | send after preview, then `--retry-failed` |
| secman | `scripts/examples/github-dependabot/owners.sh` | discovery, list contacts, confirm one, add identity link |
| secman | `scripts/examples/github-dependabot/mcp.sh` | JSON-RPC calls for every tool, API key from `pass-cli`, `X-MCP-User-Email` set |
| secman | `scripts/examples/github-dependabot/identity-links.example.csv`, `owner-mappings.example.csv` | CSV formats |
| secman | `scripts/examples/github-dependabot/webhook-test.sh` | signs a sample payload locally and posts it to a dev stack |
| secman_source | `examples/dependabot/standalone-pass.sh`, `standalone-aws.sh` | collect → owners → notify with both secret providers |
| secman_source | `examples/dependabot/connected.sh` | collector submit to SecMan |
| secman_source | `examples/dependabot/secman-dependabot.timer`, `.service`, `crontab.example` | automatic collection without SecMan |
| secman_source | `examples/dependabot/identities.example.csv` | manual identity links |

All examples use placeholders, read secrets at runtime only, and default to `--dry-run`.

## 10. Remaining questions

1. **Private keys over MCP** (decision 11 exception): connection tools can list, test, enable,
   disable, update and delete, but setting a **private key or webhook secret** stays UI/REST-only,
   because a key sent through MCP passes through the AI client's context and logs (A02).
   Please confirm this exception.
2. **Standalone mail transport**: SMTP only (stdlib), or also AWS SES? Proposal: SMTP first;
   SES via the same SMTP interface (SES offers SMTP endpoints), so no new dependency.
3. **Standalone state**: SQLite file (proposal) or the existing optional MariaDB of secman_source?

## 11. Cross-cutting rules (secman CLAUDE.md, secman_source AGENTS.md)

- Flyway migrations plus `@GeneratedValue(strategy = GenerationType.IDENTITY)` on new entities.
- No HTTP inside a transaction; per-repo persistence stays a short `@Transactional` on the self proxy.
- Every endpoint `@Secured`; the webhook is the only public one, justified by the HMAC.
- Every MCP tool: `McpToolPermissions.LISTING` + `.CALLING` + `McpToolGuards` check.
- Secrets: `EncryptedStringConverter`, masked as `***HIDDEN***`; never logged.
- Logs: actor + target + outcome; recipient domains in logs, full addresses only in the outbox.
- `extensions/`: Phases 0–6 change no existing contract; Phase 7 adds one (contract test).
- secman_source: Proton Pass and AWS Secrets Manager together, README review, commit guard,
  `.venv/bin/python -m pytest`, no new runtime dependency.
- Gates per secman phase: `./scripts/runbackendtests.sh --tests "*Github*"`, `./gradlew :cli:test`,
  frontend `npm test && npm run build`, `./scripts/owasp-check.sh`, `./scripts/optimizer-scan.sh`,
  `/security-review`; `/finalizer` before merge.

## 12. Hand-off notes for the implementation model

- Read the design docs first; they list tables, columns, config keys, endpoints and MCP tools.
- Order: 0 → 1 → 2 → 3a → 3b → 4 → 5 → 6 → 7. Phase 6 can start after 3a in parallel with 3b–5.
- Reuse: `OutboundUrlPolicy`, `EmailAddressValidator`, `EmailService`, `EmailTemplateRenderer`,
  `DeadlockRetry`, the self-provider pattern in `GithubRepoImportService`, the reserve/send
  pattern in `OwnerMailDeliveryService`, the scheduler shape in
  `CrowdStrikeStaleAssetCleanupScheduler`, `scripts/test/smtp-sink.py`, secman_source
  `GitHubEndpoint`, `GithubAppClient`, and its `start*-pass.sh`/`start*-aws.sh` launchers.
- Use `/secure-code` before each endpoint, outbound call, MCP tool or mail sink.
- Never put a real token, key, org name or email address in tests or examples.
