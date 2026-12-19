# Plan: automatic Dependabot ingestion and repository-owner notification

Status: **proposal, not implemented**. Written 2026-12-19 against `dev` at `f9aeb61`.
Companion design (data model, algorithms, API, configuration, runbook):
[`GITHUB_DEPENDABOT_OWNER_NOTIFICATION_DESIGN.md`](GITHUB_DEPENDABOT_OWNER_NOTIFICATION_DESIGN.md).

## 1. Goal

1. Ingest the number of open Dependabot alerts per GitHub repository (all severities) into
   SecMan **automatically**, without a cron job on someone's laptop.
2. Do it for **public github.com** and for **company tenants** at the same time: GitHub
   Enterprise Cloud (incl. Enterprise Managed Users), GHE.com data-residency tenants
   (`api.<tenant>.ghe.com`) and GitHub Enterprise Server (`https://<host>/api/v3`).
3. Mail each repository's owner about the open alerts, even when SecMan has no owner
   metadata, by working out a contact from what GitHub does know: custom properties,
   CODEOWNERS, repository admins, and the people who recently committed.
4. Leave coworkers a technical reference good enough to operate and extend it.

## 2. What already exists (do not rebuild it)

SecMan already has a working first version (`docs/GITHUB_REPOS.md`, Flyway V238–V241):

| Piece | Where | Notes |
|---|---|---|
| GitHub App auth (RS256 JWT → installation token), GHES API base URL | `service/GithubAppClientService.kt`, `domain/GithubAppConfig.kt` | **One** active config, **one** installation |
| Repo inventory + open alert import | `service/GithubRepoImportService.kt` → `github_repository`, `github_repo_dependabot_alert`, `github_repo_finding_snapshot` | Counts **critical/high only**; manual trigger (UI, CLI, MCP) |
| `github_instance` column on repos | unique key `uk_github_instance_repo_id` | Multi-instance is half-prepared already |
| 30-day "not decreasing" owner mail | `service/GithubRepoAlertService.kt`, `email-templates/github-repo-alert.*` | Pure DB; triggered by CLI/MCP only |
| Owner email: per-repo field, owner-login → email mapping, CSV, public-profile discovery | `GithubOwnerEmailMappingService`, `GithubOwnerEmailDiscoveryService` | Org-level only; no per-repo person |
| Alert exceptions | `github_repo_alert_exception` | Keep, reuse for every policy |
| UI | `/github-repos` (`GithubRepoTabs.tsx`, `GithubRepoManagement.tsx`, `GithubOwnerEmailMappings.tsx`), `/admin/github-config` | |
| Link from source scanner | `integration_subject.github_repository_id` | secman_source scans `GithubRepository` subjects via REST v1 |
| App-register link | `application_register.github_repository_url`, `business_owner`, `application_manager` | Not used for ownership yet |
| GitHub OAuth login | `OAuthService.getUserInfo` reads GitHub `id`/`login` | Login is not stored, so it cannot be used for identity matching |

**secman_source** (separate repo) already authenticates to github.com, GHES and GHE.com with a
PAT or GitHub App (`github_repos.py`, `github_endpoint.py`), clones repos and posts
`SOURCE_CODE` runs. It holds **no** Dependabot code. Its role in this plan is optional (Phase 5).

**Decision: the SecMan backend remains the importer.** It already owns the App credentials
(encrypted at rest), the transaction model, mail delivery and RBAC. Moving collection into
a client would add a second credential store and a new public contract for no gain where
the backend can reach GitHub. secman_source becomes an *edge collector* only for tenants the
backend cannot reach.

## 3. Gap analysis

### 3.1 Defects in the current code (fix first: Phase 0)

| # | Defect | Effect | Location |
|---|---|---|---|
| D1 | A primary rate-limit response (403/429 with `x-ratelimit-remaining: 0`, no `retry-after`) is treated as "Dependabot disabled" | Repo written as 0/0 and its alert rows **deleted** until the next good run, so an alert run in between skips it silently. A 0/0 snapshot is also stored; 30 days later it can be picked as the baseline, and every repo then counts as "not decreased" | `GithubAppClientService.countOpenDependabotAlerts`, `send` |
| D2 | Disabled/inaccessible repos also store a 0/0 snapshot | Corrupts the baseline used for the non-decrease rule | `GithubRepoImportService.persistRepo` |
| D3 | The `Link: rel="next"` URL is fetched with the bearer token without checking its host | A misbehaving proxy or GHES front end can redirect the installation token to another host (A10) | `countOpenDependabotAlerts` (`url = response.nextLink`) |
| D4 | `apiBaseUrl` accepts `http://` and any host | JWT and installation token could go out in clear text; no SSRF boundary (A02/A10) | `GithubAppConfig.validate` |
| D5 | `htmlUrl` goes unescaped into `<a href="…">` in the mail | HTML injection if the value is ever not from GitHub (A03) | `GithubRepoAlertService.renderHtmlEmail` |
| D6 | `findAll()` plus two queries per repo in the alert run | Unbounded load and N+1 queries (A04, optimizer gate) | `GithubRepoAlertService.sendGithubRepoAlerts` |
| D7 | Repos removed from the installation stay forever with their last counts | Stale repos keep being alerted | import service |
| D8 | Single-slot installation token cache | Thrashes once more than one installation/connection exists | `GithubAppClientService.cachedToken` |
| D9 | `owner`/`repo` path segments are not validated before interpolation | Low risk today (values come from GitHub) but this is the only guard | `countOpenDependabotAlerts` |

### 3.2 Missing capabilities

| Need | Today | Phase |
|---|---|---|
| github.com **and** company tenant(s) at once | One active config | 1 |
| Every org the App is installed in | One installation | 1 |
| All severities (critical/high/medium/low) | critical + high only | 1 |
| Efficient collection (1 stream per org instead of 1 call per repo) | per-repo calls | 1 |
| Automatic import | CLI cron, documented as "future work" | 2 |
| Run history, concurrency guard, async trigger | Synchronous request, no lease | 2 |
| Owner when no metadata exists | Org-level mapping, public profile mail | 3 |
| Per-person evidence and confidence, reviewable in the UI | none | 3 |
| Notification policies other than "30-day non-decrease"; dedup and retry | one policy, no outbox | 4 |
| Recipient domain allowlist | none | 4 |
| Tenants SecMan cannot reach | none | 5 (optional) |
| Near-real-time updates | none | 6 (optional) |

## 4. Target architecture (summary)

```
                ┌──────────── GitHub connections (N, one per App × instance) ────────────┐
                │ github.com App │ GHEC/EMU App │ <tenant>.ghe.com App │ GHES App (/api/v3) │
                └───────┬──────────────────────────────────────────────────────────────────┘
                        │ installations (all orgs, optional allowlist)
 Scheduler 05:40 ──▶ GithubImportCoordinator ─(lease)─▶ per installation:
 UI/CLI/MCP job  ──▶        │                           ├ /installation/repositories
                            │                           ├ /orgs/{org}/dependabot/alerts?state=open (stream)
                            │                           └ per-repo fallback (user installs, errors)
                            ▼
      github_repository (+medium/low/status/lastSeen)  github_repo_dependabot_alert (upsert, firstSeenAt)
      github_repo_finding_snapshot (only on OK)          github_import_run (history)
                            │
 after import ──▶ GithubOwnerResolver ── collectors: MANUAL │ CUSTOM_PROPERTY │ APP_REGISTER │
                            │           CODEOWNERS │ REPO_ADMIN │ COMMIT_ACTIVITY │ ORG_MAPPING │ PUBLIC_PROFILE
                            │           identity: OAuth link │ manual link │ SCIM (GHEC) │ trusted-domain commit mail
                            ▼
                    github_repo_contact (candidate, source, confidence, evidence, status)
                            │
 Scheduler Mon 07:10 ─▶ GithubRepoNotificationService ── policies: DIGEST │ NON_DECREASE │ NEW_CRITICAL
                            │   recipient filter: confidence ≥ min, domain allowlist, exceptions
                            ▼
                    github_repo_notification (outbox, event key, retries) ──▶ EmailService
```

Details, schemas and algorithms: see the design document.

## 5. Phases

Each phase is one PR into `dev` from its own `task/github-dependabot-<phase>` branch (CLAUDE.md
branch rule), independently deployable, with its own tests. Phases 0–4 are the core;
5 and 6 are optional.

### Phase 0: hardening of the existing import (small, ship first)

- D1: classify responses in one place (`GithubResponseClassifier`): `OK`, `DISABLED`
  (404, or 403 with "disabled" message), `FORBIDDEN` (403 without that message),
  `RATE_LIMITED` (403/429 with `x-ratelimit-remaining: 0` or `retry-after`), `ERROR`.
  Only `OK` replaces alert rows and writes a snapshot. `RATE_LIMITED` stops the run and
  leaves untouched repos as they are.
- D2: no snapshot unless `OK`.
- D3: only follow `nextLink` when scheme, host and port equal the connection's API base.
- D4: `https` only; host must be listed in `secman.github.allowed-api-hosts`; private
  addresses only for hosts listed in `secman.github.private-api-hosts` (GHES). Validate on
  save **and** before each run; reuse `OutboundUrlPolicy` (extend it with the private-host
  opt-in, do not write a second policy).
- D5: escape `htmlUrl`; render with `EmailTemplateRenderer` if it fits.
- D6: page the alert run (`Pageable`), batch-load exceptions and baselines.
- D9: validate owner/name with the same regex as secman_source `validate_full_name`, and URL-encode.
- Tests: `GithubAppClientServiceTest` (rate-limit vs disabled, foreign next link refused),
  `GithubRepoImportServiceTest` (no snapshot/no delete on non-OK), `GithubAppConfigTest` (https/host).
- **Acceptance**: a simulated 403 with `x-ratelimit-remaining: 0` leaves counts, alert rows
  and snapshots unchanged and is reported in the import result's `errors`.

### Phase 1: multiple tenants, all installations, all severities

- `github_app_config` becomes a **connection** list: several rows may be enabled at once
  (drop the "only one active" rule in `GithubConfigController.activate`). New columns:
  `display_name`, `instance_host` (derived, stored), `allowed_organizations`,
  `owner_discovery_enabled`. Existing `installation_id`/`organization` stay as optional pins.
- Enumerate installations with `GET /app/installations`; filter by `allowed_organizations`.
- Token cache: `ConcurrentHashMap<(connectionId, installationId), token>`.
- Collection per installation: org accounts stream `GET /orgs/{org}/dependabot/alerts?state=open&per_page=100`
  (cursor pagination through `Link`), grouped by `repository.id`; user accounts and
  org-endpoint failures fall back to the existing per-repo endpoint.
- `github_repository`: add `github_connection_id`, `installation_id`, `medium_count`,
  `low_count`, `alerts_status`, `last_alerts_ok_at`, `last_import_error`, `last_seen_at`,
  `removed_at`, `visibility`, `default_branch`, `pushed_at`. Snapshots gain `medium_count`, `low_count`.
- `github_repo_dependabot_alert`: upsert by `(repo, alert_number)`, add `first_seen_at`, delete
  only alerts that are no longer open. This is what makes "new critical" detectable.
- Repos not seen in a **complete** listing get `removed_at`; they drop out of notifications.
- UI: connection list in `/admin/github-config`; repo table gains medium/low/status/instance columns.
- `POST /api/github-config/{id}/test` reports the installation's **granted permissions**
  against the required set (from `GET /app/installations/{id}` → `permissions`).
- Migration V321 (`github_multi_connection`). Back-fill `github_connection_id` from the single
  active row; existing `github_instance` values stay.
- **Acceptance**: one github.com connection plus one GHES connection import side by side in
  one run; the same `owner/name` on both instances gives two rows.

### Phase 2: automatic import

- `scheduler/GithubDependabotImportScheduler.kt`, `@Scheduled(cron = "\${secman.github.import.cron:0 40 5 * * ?}")`,
  off unless `secman.github.import.enabled=true` (same opt-in style as `CrowdStrikeStaleAssetCleanupScheduler`).
- `github_import_run` (history) and `github_import_lease` (single row, `UPDATE … WHERE locked_until < now`)
  so only one import runs across all backend pods; manual triggers use the same lease and get 409.
- Async API: `POST /api/github/import/jobs` → 202 `{runId}`, `GET /api/github/import/runs[/{id}]`.
  Keep `POST /api/github/import` for old CLIs, routed through the lease.
- Rate-limit budget: stop an installation when `x-ratelimit-remaining` < `rate-limit-reserve`,
  mark run `PARTIAL`, continue next run. Use `If-None-Match`/ETag for repo listings (304s are free).
- After a successful import: incremental owner discovery (Phase 3) runs in the same job.
- CLI `import-github-repos --wait`, MCP `import_github_repos` returns the run, new MCP
  `get_github_import_run` (LISTING + CALLING + guard).
- **Acceptance**: with the scheduler on, two backend instances produce exactly one run per day;
  a manual trigger during a run gets 409 with the running `runId`.

### Phase 3: owner resolution without metadata

- New tables `github_repo_contact` (candidate per repo: email, login, source, confidence,
  evidence, status SUGGESTED/CONFIRMED/REJECTED) and `github_identity_link`
  (instance + GitHub user id/login ↔ email, source OAUTH/MANUAL/SCIM/COMMIT).
- `GithubOwnerResolver` with one collector per source. Order and confidence:

  | Source | GitHub API / App permission | Confidence |
  |---|---|---|
  | MANUAL (per-repo field, confirmed contacts) | — | AUTHORITATIVE |
  | CUSTOM_PROPERTY (`owner-email`, `security-contact`, configurable) | `GET /repos/{o}/{r}/properties/values`, Metadata: read | AUTHORITATIVE |
  | APP_REGISTER (`github_repository_url` match) | DB | HIGH |
  | CODEOWNERS catch-all owners (emails, `@user`, `@org/team` → maintainers) | Contents: read, Members: read | HIGH (email or linked user) / MEDIUM |
  | REPO_ADMIN (direct admins; admin/maintain teams) | Metadata: read / Administration: read | MEDIUM |
  | COMMIT_ACTIVITY (default branch, last 180 days, humans only) | `GET /repos/{o}/{r}/commits`, Contents: read | LOW (MEDIUM when login is linked) |
  | ORG_MAPPING (existing owner → email table) | DB | MEDIUM |
  | PUBLIC_PROFILE (existing discovery) | `GET /users/{login}` | LOW |

- Login → email (`GithubIdentityResolver`): OAuth link (store GitHub id/login on GitHub OAuth
  sign-in), manual link table + CSV, SCIM on GHEC orgs (`/scim/v2/organizations/{org}/Users`,
  Members: read), then commit/profile email only if its domain is in
  `secman.github.owner-discovery.trusted-email-domains`.
- Bots, `*[bot]`, `noreply@github.com`, `*@users.noreply.github.com`, `web-flow` are always excluded.
- Personal data: only contacts on trusted domains are stored; others are counted, not kept.
  Update `docs/DATAPRIVACY.md`.
- UI: owner column shows the effective recipient(s) with source and confidence; expand
  panel lists candidates with evidence and **Confirm / Reject / Set manually** (ADMIN/VULN).
- REST/MCP/CLI: see the design doc §7.
- Migration V322 (`github_repo_contacts`). Existing `owner_email` values become `MANUAL` contacts.
- **Acceptance**: a repo with no CODEOWNERS and no mapping, where `alice` (linked via OAuth)
  made 30 of the last 40 commits, gets `alice@corp.example` as a MEDIUM contact with evidence
  "30 commits on main in 180 days".

### Phase 4: notification policies, outbox and schedule

- `GithubRepoNotificationService` with three policies, all honouring alert exceptions,
  archived/removed repos and the recipient filter:
  - **DIGEST** (default, weekly): per recipient, every repo with open alerts at or above
    `min-severity`, counts by severity, trend since last digest, oldest open critical.
  - **NON_DECREASE**: the existing 30-day rule, now a highlighted section of the digest, plus
    escalation (CC the fallback mailbox) after `escalate-after-days`.
  - **NEW_CRITICAL** (opt-in, daily): critical alerts first seen since the last run.
- Recipient filter: confidence ≥ `min-auto-confidence` (default MEDIUM), domain in
  `allowed-recipient-domains` (feature off when unset, same as privacy notifications),
  `EmailAddressValidator.isValidRecipient`. Repos with no eligible recipient go to the
  fallback mailbox in an "unowned repositories" digest.
- Outbox `github_repo_notification` with a unique `event_key` (policy, recipient, period, repo
  set, content hash); reserve, then send, then mark, as `OwnerMailDeliveryService` does.
  Hourly retry. Safety brake: more than `max-recipients-per-run` recipients stops the scheduled
  run and notifies admins (same approach as the CrowdStrike cleanup brake).
- `scheduler/GithubRepoNotificationScheduler.kt` (digest cron, optional new-critical cron).
- New templates `github-repo-digest.{html,txt}`; the old alert template stays for NON_DECREASE calls.
- `/api/cli/github-repo-alerts/send` keeps working (NON_DECREASE, same response shape).
- UI: "Notifications" tab with dry-run preview and the outbox log.
- **Acceptance**: dry-run preview equals what the real run sends; running the digest twice in
  one period sends nothing the second time; a recipient on a non-allowed domain is reported, not mailed.

### Phase 5 (optional): secman_source edge collector

Only if a tenant is not reachable from the SecMan backend, or its owners will not hand the
App key to SecMan.

- `secman-repos dependabot --submit` in secman_source collects the same counts and owner
  evidence and posts them to `POST /api/integrations/v1/dependabot-snapshots` (same auth
  as `POST /runs`: assigned service user, new scanner kind `DEPENDABOT_COLLECTOR`).
- Backend reuses the Phase 1 persistence path; `source = COLLECTOR` on the run.
- secman_source rules apply: Proton Pass **and** AWS Secrets Manager paths in the same change,
  README review, commit guard. Contract fixture under `docs/contracts/`, `/integration-contract-test`.
- Bonus: when secman_source has already cloned a repo for review, it can attach CODEOWNERS
  and a `git shortlog` summary as owner evidence to the run, at no API cost.

### Phase 6 (optional): webhooks

`POST /api/public/github/webhooks/{connectionId}` for `dependabot_alert`, `repository`,
`installation_repositories`, `custom_property_values`; HMAC-SHA256 (`X-Hub-Signature-256`)
checked in constant time with a per-connection secret (encrypted), delivery-id dedupe, body
limit, enqueue-only. Polling stays the source of truth. Only worth it where GitHub can reach SecMan.

## 6. Cross-cutting rules (from CLAUDE.md)

- Flyway migrations plus `@GeneratedValue(strategy = GenerationType.IDENTITY)` on every new entity.
- No HTTP inside a transaction; per-repo persistence stays a short `@Transactional` on the self proxy.
- Every new endpoint carries `@Secured`; the webhook is the only public one, and it is justified by the HMAC.
- Every new MCP tool needs `McpToolPermissions.LISTING` + `.CALLING` + a `McpToolGuards` check.
- Secrets: App private keys and webhook secrets use `EncryptedStringConverter`, masked as `***HIDDEN***`.
- Logs: actor + target + outcome for imports, contact confirmations and notification runs;
  recipient **domains** in logs, full addresses only in the outbox table.
- `extensions/`: no existing client calls `/api/github/*` (checked with grep across
  secman_source and secman_web_check), so Phases 0–4 change no extension contract. Phase 5 does.
- Docs: fold the design into `docs/GITHUB_REPOS.md`, update `docs/CLI.md`, `docs/MCP.md`,
  `docs/ENVIRONMENT.md`, `docs/DATAPRIVACY.md`, CLAUDE.md API table and Recent Changes.
- Gates per phase: `./scripts/runbackendtests.sh --tests "*Github*"`, `./gradlew :cli:test`,
  frontend `npm test && npm run build`, `./scripts/owasp-check.sh`, `./scripts/optimizer-scan.sh`,
  `/security-review` (outbound HTTP, mail and auth are all touched). `/finalizer` before merge.

## 7. Decisions needed before implementation

1. **Custom property**: will the GitHub org admins define a required repository custom
   property (e.g. `owner-email`)? This is the only *authoritative* fix for ownership; everything
   else is inference. Recommended: yes, on every company org.
2. **Digest cadence and minimum severity** (proposal: weekly, HIGH and above).
3. **Auto-mail LOW-confidence contacts?** Proposal: no; they appear as suggestions in the UI
   until someone confirms them.
4. **Fallback mailbox** for unowned repos (e.g. the AppSec team list).
5. **Allowed recipient domains** (required for the feature to send at all).
6. **Webhooks** (Phase 6) and **edge collector** (Phase 5): needed now or later?
7. **Repo owners in SecMan**: should a confirmed contact see "my repositories" on the user
   dashboard (read-only, scoped to their own email)? Optional Phase 4b.

## 8. Hand-off notes for the implementation model

- Read the design document first; it lists exact tables, columns, config keys and endpoints.
- Start with Phase 0 on its own branch: it fixes live defects and is small.
- Reuse, do not duplicate: `OutboundUrlPolicy`, `EmailAddressValidator`, `EmailService`,
  `DeadlockRetry`, the self-provider transactional pattern in `GithubRepoImportService`,
  the reserve/send pattern in `OwnerMailDeliveryService`, the scheduler shape in
  `CrowdStrikeStaleAssetCleanupScheduler`.
- Use `/secure-code` before writing each endpoint, outbound call or mail sink.
- Never put a real token, key, org name or email address in tests: use `example.com`/`corp.example`.
