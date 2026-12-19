# GitHub Repository Vulnerability Management

secman can inventory all GitHub repositories accessible via one or more **GitHub App connections** (github.com, GHE.com tenants and GitHub Enterprise Server side by side), track each repo's open **Dependabot alerts of all four severities** (critical, high, medium, low) over time, and **alert repo owners whose high/critical counts have not decreased in 30 days** — with per-repo exceptions.

The GitHub calls happen **server-side** using GitHub App credentials stored (encrypted) in secman — no personal access token management. The CLI and MCP tools only trigger backend operations.

Concepts: a **connection** is one GitHub App on one **instance** (the web host: `github.com`, `<tenant>.ghe.com` or a GHES host); an **installation** is that App installed on one organisation or user account. secman discovers the installations of every enabled connection (`GET /app/installations`) and imports all of them.

## Architecture

```
Admin → GitHub App (UI)  ──▶ github_app_config  (one row per connection, several enabled;
                                    │              private key + webhook secret encrypted at rest)
CLI import-github-repos ─┐          ▼
MCP import_github_repos ─┼─▶ POST /api/github/import ──▶ for each enabled connection, each installation:
UI  "Import now"        ─┘          │                       ├─ GET /app/installations         (App JWT)
                                    │                       ├─ GET /installation/repositories (installation token,
                                    │                       │                                   cached per connection+installation)
                                    │                       ├─ org: GET /orgs/{org}/dependabot/alerts?state=open (Link-paged stream)
                                    │                       └─ user, or org answering 403/404: GET /repos/{o}/{r}/dependabot/alerts
                                    ▼
                    github_repository (counts, lastImportAt, lastHighCriticalFindingAt)
                    github_repo_finding_snapshot (one row per repo per import run)
                                    │
CLI alert-github-repo-owners ─┬─▶ POST /api/cli/github-repo-alerts/send
MCP send_github_repo_alerts ──┘     │  (pure DB — compares current counts vs the snapshot ≥30 days old,
                                    │   skips repos with an active github_repo_alert_exception)
                                    ▼
                    one consolidated email per repo ownerEmail
```

## GitHub App setup

1. Create a GitHub App (org **Settings → Developer settings → GitHub Apps**) with **Repository permissions**:
   - **Metadata: Read-only** (list repositories) — *required*
   - **Dependabot alerts: Read-only** (count open alerts) — *required*
   - Optional, used by later owner-resolution phases and by the alerts-enabled check: **Contents**, **Administration** (repository, read-only) and **Members** (organization, read-only). **Test connection** reports them separately as "optional missing".
2. Install the App on your organization(s) (all repos or a selection — secman sees exactly what the App sees). An App installed on several organisations or on user accounts is imported with **all** its installations.
3. Note the **App ID** and generate/download a **private key** (`.pem`, PKCS#1 `BEGIN RSA PRIVATE KEY`; PKCS#8 also accepted).
4. In secman: **Admin → GitHub App** → *Add Connection* → enter App ID + private key (and the API base URL for a GHE.com tenant or GHES). `Installation ID`, `Organization` and `Allowed organizations` are optional: with none set every installation is imported; **Installation ID** or **Organization** pins one installation (as before); **Allowed organizations** (comma list of account logins) narrows the import and applies on top of a pin. Use **Test connection** to validate.

Any number of connections can be **enabled** at once (one per App per instance: `(instance_host, app_id)` is unique). Enabling a connection does not disable the others; `POST /api/github-config/{id}/activate` stays as an alias of `/enable`. The private key and the webhook secret (stored for a later webhook phase, no behaviour yet) are encrypted at rest (`EncryptedStringConverter`) and every API response masks them as `***HIDDEN***`; sending the mask back keeps the stored value.

**Connection test.** `POST /api/github-config/{id}/test` signs an App JWT, lists the installations and returns, per installation: account login and type, repository selection, whether the connection's pin/filter imports it, `permissionsGranted`, `permissionsMissing` (required: Metadata, Dependabot alerts) and `optionalMissing` (Contents, Administration, Members for organisations). It never calls repository endpoints.

**GitHub Enterprise Server (corporate tenants)**: set `API Base URL` to your GHES REST API root, e.g. `https://ghe.corp.example.com/api/v3` (note the `/api/v3` suffix — GHES doesn't serve the API at the bare hostname the way github.com does). Leave it empty for public github.com. Every GitHub API call the App client makes — import, alerts, and owner-email discovery — uses this URL.

**API host rule.** The API base URL must be `https` (default port, no credentials, no query) and its host must appear in `secman.github.allowed-api-hosts` (env `SECMAN_GITHUB_ALLOWED_API_HOSTS`, default `api.github.com`). GHE.com tenants (`https://api.<tenant>.ghe.com`) and GHES appliances are simply hosts in that list. A host that resolves to loopback, private or link-local addresses is refused unless it is also in `secman.github.private-api-hosts` (env `SECMAN_GITHUB_PRIVATE_API_HOSTS`, default empty); even then link-local and metadata addresses stay refused. The rule is enforced when the configuration is created or updated, on **Test connection**, and before each import and owner discovery, so tightening the allowlist takes effect without editing stored configurations. Pagination (`Link: rel="next"`) is followed only to the same scheme, host and port as the API base; owner and repository names are validated (`^[A-Za-z0-9][A-Za-z0-9_-]*$`, `^[A-Za-z0-9_.-]+$`, not `.`/`..`) and URL-encoded before they enter a request path.

**Client ID / Client secret are not needed.** The App's settings page also shows a Client ID and a "Client secrets" section — those are a separate credential pair for the *user-to-server* OAuth flow (signing users in through the App; see [GitHub's docs](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/identifying-and-authorizing-users-for-github-apps)) and are unrelated to this integration, which only [authenticates as the App itself](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/authenticating-as-a-github-app) (App ID + private key → signed JWT → installation access token). The client secret is a plain opaque bearer string, not a cryptographic key — do not paste it into the private key field.

## Data model (V238, V239, V241, V321)

| Table | Purpose | Key fields |
|---|---|---|
| `github_app_config` | Connections (one App on one instance) | `app_id`, `private_key_pem` (encrypted), `installation_id?`, `organization?`, `api_base_url?` (V241 — GHES REST root, e.g. `https://ghe.corp.example.com/api/v3`; blank/null = public github.com), `is_active` (= enabled; several may be true), V321: `display_name`, `instance_host` (derived on save: `api.github.com` → `github.com`, `api.<t>.ghe.com` → `<t>.ghe.com`, GHES host[:port]), `allowed_organizations?`, `owner_discovery_enabled`, `webhook_secret?` (encrypted); unique `(instance_host, app_id)` |
| `github_repository` | Repo inventory | `github_repo_id` + `github_instance` (unique pair, rename-safe upsert key), `full_name`, `owner`, `owner_email?`, `critical_count`, `high_count`, V321: `medium_count`, `low_count`, `github_connection_id?`, `installation_id?`, `alerts_status`, `last_alerts_ok_at`, `alerts_status_checked_at`, `last_import_error`, `last_seen_at`, `removed_at`, `visibility`, `default_branch`, `pushed_at`, `source` (`APP`), plus `last_import_at`, `last_high_critical_finding_at`, `archived` |
| `github_repo_finding_snapshot` | Per-import count history | FK → repo (cascade), `snapshot_at`, `critical_count`, `high_count`, V321: `medium_count`, `low_count` |
| `github_repo_alert_exception` | Alerting exceptions | FK → repo (cascade), `reason`, `expiration_date?` (null = permanent), `created_by`, `created_at` |
| `github_repo_dependabot_alert` (V239) | Current open per-alert detail | FK → repo (cascade), unique `(repo, alert_number)` (V243), `package_name`, `ecosystem`, `manifest_path?`, `severity`, `ghsa_id?`, `cve_id?`, `summary?`, `vulnerable_version_range?`, `first_patched_version?`, `html_url?`, `alert_created_at?`, `alert_updated_at?`, V321: `first_seen_at` (when secman first saw it open; survives re-imports) |
| `github_owner_email_mapping` (V240) | Default owner → email | `owner` (unique), `email`, `created_by`, `created_at`, `updated_at` |

- `last_import_at` — stamped on every **OK** read of the repo.
- `last_high_critical_finding_at` — stamped on an import **iff** the repo had ≥1 open high/critical alert at that moment.
- One snapshot row per repo per OK import run is the history that makes the 30-day comparison possible; since V321 it also stores medium and low counts. The non-decrease rule still looks at critical + high only.
- `github_repo_dependabot_alert` is **current-state only**: on an OK read a repo's rows are **upserted by alert number** (`first_seen_at` is kept for known alerts, set for new ones) and alerts that are no longer open are deleted — no history table, no retention job. A non-OK read touches nothing. V239 also drops the standalone `dependabot_alert` table it supersedes.
- **Instance identity.** The same `owner/name` on two instances is two rows (`github_instance` is part of both unique keys), so a github.com and a GHES connection import side by side.
- **V321 migration.** Existing connections get `instance_host` from their API base URL and a generated display name; duplicate `(instance, App)` rows (an old inactive copy) are removed keeping the enabled/newest one. Existing repos are linked to the enabled connection of their instance, marked `alerts_status = OK` where they had been imported, and get their `medium_count`/`low_count` from the alert rows that were always stored.

## The 30-day non-decrease rule

For each repository, the alert run:

1. Skips the repo when it has an **active exception** (reported in `reposExcepted`; expired exceptions are ignored but kept for audit).
2. Skips silently when the current `criticalCount + highCount` is **0**.
3. Picks the **baseline**: the newest snapshot with `snapshot_at ≤ now − thresholdDays` (default 30). No such snapshot → the repo is **skipped and reported** in `reposSkippedInsufficientHistory` (prevents false alerts during the first month — keep importing daily and it will age in).
4. **Alerts** when `current ≥ baseline` (not decreased), grouped into **one email per `ownerEmail`** listing all of that owner's non-decreasing repos with current-vs-baseline counts.
5. Repos that qualify but have **no `ownerEmail`** are reported in `unmappedRepos` — set the email in the UI (or via `PUT /api/github/repositories/{id}/owner-email`), or map the owner once (see below) so every repo under it gets covered.

The alert run reads only the secman DB — no GitHub round-trip — so it is fast and works even when GitHub is unreachable. Run the **import regularly** (e.g. daily cron) to build accurate history.

## Owner email mappings (bulk `ownerEmail` coverage)

`github_repository.owner` (the GitHub org/user login, auto-populated on import) is unrelated to `ownerEmail` (the alert recipient, purely manual) — mapping one to the other by hand, repo by repo, doesn't scale when many repos share the same owner. `github_owner_email_mapping` closes that gap: map an **owner login → default email once**, and every repo under that owner picks it up.

- **Auto-fill on import**: `GithubRepoImportService.persistRepo()` fills a repo's `ownerEmail` from this table **only when it is currently blank** — a manually-set (via the per-repo field) or previously auto-filled value is never overwritten. GitHub itself is never queried for emails — its API doesn't reliably expose them (orgs have none; user emails are usually private) — this is a secman-only mapping.
- **Immediate backfill**: creating or updating a mapping also backfills every *existing* repo under that owner whose `ownerEmail` is currently blank, in the same request — you don't have to wait for the next import.
- Deleting a mapping does **not** un-set any `ownerEmail` it already filled.
- Managed in the UI under **Vulnerability Management → GitHub → Owner email mappings** tab (ADMIN/VULN create/edit/delete; ADMIN/VULN/SECCHAMPION view), or in bulk via CSV upload (`owner,email` columns) — same tab, or `POST /api/github/owner-email-mappings/upload-csv`.

### Auto-discovery (best-effort, opt-in)

The mapping table above is otherwise entirely manual. `GithubOwnerEmailDiscoveryService` adds an **explicitly-triggered** complement: for every already-imported repo with **no `ownerEmail` set**, it calls `GET /users/{owner}` — the same endpoint for both org and user accounts — and reads the account's **public email**, if any. Most GitHub accounts don't expose one (orgs have none by default; user emails are usually private), so this is genuinely best-effort, not a replacement for the manual/CSV workflow.

- **Scope**: only repos already imported into secman (never calls GitHub's repo-listing API), grouped by owner, and only owners that don't already have a mapping.
- **On a hit**: creates a `github_owner_email_mapping` row exactly as the manual/CSV path does — same validation, same immediate backfill of matching repos.
- **On a miss** (404, or an account with no public email): the owner is reported, not retried automatically — set it manually or via CSV if you have another source for that address.
- **Dry-run**: preview discovered owner → email pairs without writing anything.
- **Import is unaffected**: `import-github-repos` still never calls GitHub for emails — discovery is a separate, explicit action, run via CLI (`manage-github-owner-mappings discover`) or MCP (`discover_github_owner_email_mappings`).
- Works against GitHub Enterprise Server tenants via the App config's `API Base URL` (see GitHub App setup, above).

## UI

- **Vulnerability Management → GitHub** (`/github-repos`), visible to ADMIN, VULN, SECCHAMPION, with two tabs:
  - **Repositories**: repository (link), instance, owner, **critical**, **high**, **medium**, **low**, status badge (OK / Disabled / No access / Error / Unknown; tooltip = stored error), last import, last high/critical finding, owner email (inline edit — ADMIN/VULN), exception badge. Filters: search, instance, status, minimum severity, "unowned only". Toolbar: **Import now** (ADMIN/VULN). Per-row: create/remove an alert exception (reason + optional expiry) — ADMIN/VULN; expand (chevron) to show that repo's open Dependabot alerts — severity, package/ecosystem, CVE/GHSA advisory link, vulnerable range, patched version, last updated.
  - **Owner email mappings**: owner, default email (inline edit — ADMIN/VULN), repo count, created by, updated. Add-row form + CSV upload (ADMIN/VULN).
- **Admin → GitHub App** (`/admin/github-config`), ADMIN only: connection list (name, instance, App ID, scope, **enabled switch**), create/edit (display name, App ID, private key, API base URL with instance preview, allowed organizations, installation/organization pin, webhook secret, owner discovery flag — secret fields show a mask and send a value only when a new one is typed), delete, and **Test** (installations with granted / missing / optional-missing permissions).

## REST API

| Endpoint | Method | Roles | Purpose |
|---|---|---|---|
| `/api/github-config` | GET / POST | ADMIN | List connections / create one (private key and webhook secret accepted here only, always masked in responses) |
| `/api/github-config/{id}` | GET / PUT / DELETE | ADMIN | One connection; PUT keeps a stored secret when the mask or nothing is sent; blank text fields clear a pin or filter |
| `/api/github-config/{id}/enable`, `/disable` | POST | ADMIN | Toggle one connection; `/activate` is a kept alias of `/enable` (no longer disables the others). `GET /api/github-config/active` was removed |
| `/api/github-config/{id}/test` | POST | ADMIN | Installations with granted / missing permissions |
| `/api/github/repositories` | GET | ADMIN, VULN, SECCHAMPION | Paged repo list incl. four severity counts, alerts status, instance and active exception. Filters: `instance`, `status` (OK, DISABLED, FORBIDDEN, ERROR, UNKNOWN), `unowned=true` (no owner email), `minSeverity` (critical, high, medium, low), `q` (alias `search`; full name, owner, owner email), `includeRemoved`; `page`, `size` (max 200), `sort` limited to known columns. Removed repos (no longer listed) are hidden unless `includeRemoved=true` |
| `/api/github/repositories/{id}` | GET | ADMIN, VULN, SECCHAMPION | One repository |
| `/api/github/repositories/summary` | GET | ADMIN, VULN, SECCHAMPION | Legacy totals `{criticalTotal, highTotal, totalCount}` (removed repos excluded) |
| `/api/github/summary` | GET | ADMIN, VULN, SECCHAMPION | Totals per instance and severity, unowned and not-OK repository counts |
| `/api/github/repositories/{id}/alerts` | GET | ADMIN, VULN, SECCHAMPION | A repository's current open Dependabot alerts (`?severity=critical\|high\|medium\|low`, `firstSeenAt` per alert) |
| `/api/github/repositories/{id}/owner-email` | PUT | ADMIN, VULN | Set/clear the alert recipient (`{"ownerEmail": "x@y.z"}`, blank/null clears) |
| `/api/github/import` | POST | ADMIN, VULN | Run the GitHub App import |
| `/api/github/repo-alert-exceptions[/{id}]` | GET / POST / DELETE | read: +SECCHAMPION; write: ADMIN, VULN | Alerting exceptions |
| `/api/github/owner-email-mappings[/{id}]` | GET / POST / PUT / DELETE | read: +SECCHAMPION; write: ADMIN, VULN | Owner → default email mappings; create/update backfills blank repo `ownerEmail`s for that owner |
| `/api/github/owner-email-mappings/upload-csv` | POST (multipart) | ADMIN, VULN | Bulk-create mappings from a CSV of `owner,email` rows |
| `/api/github/owner-email-mappings/discover` | POST | ADMIN, VULN | Auto-discover owner emails via the GitHub API (`{"dryRun": bool}`) |
| `/api/cli/github-repo-alerts/send` | POST | ADMIN | Run the 30-day alert (`{"dryRun": bool, "thresholdDays": int, "force": bool, "onlyEmail": string?}`) |

Import response: `{reposDiscovered, reposNew, reposUpdated, totalCritical, totalHigh, totalMedium, totalLow, reposRemoved, reposWithAlertsDisabled[], errors[], importedAt, connections: [{connectionId, displayName, instanceHost, installations, reposDiscovered, errors}]}`. The import is synchronous and runs over **all enabled connections**; a failing connection or installation is reported in `errors` and does not stop the others. Repos with Dependabot alerts disabled/inaccessible keep their previous counts and are listed — they do not fail the run.

Alert response: `{status: SUCCESS|DRY_RUN|PARTIAL_FAILURE|FAILURE, thresholdDays, reposEvaluated, reposAlerted, reposExcepted[], reposSkippedInsufficientHistory[], unmappedRepos[], emailsSent, emailsFailed, recipients[], failedRecipients[], alertedRepos[]}`.

Discovery response: `{status: SUCCESS|DRY_RUN|PARTIAL_FAILURE|FAILURE, ownersEvaluated, ownersDiscovered, discoveredMappings: [{owner, email, repoCount}], ownersSkippedNoPublicEmail[], errors[]}`.

## CLI

See `docs/CLI.md` for the full option tables.

```bash
# Import repos + alert counts (backend does the GitHub calls):
./scripts/secman import-github-repos

# List what was imported (all instances, all severities):
./scripts/secman list-github-repos
./scripts/secman list-github-repos --instance ghe.corp.example --min-severity high
./scripts/secman list-github-repos --unowned --format json

# Preview who would be alerted (nothing sent):
./scripts/secman alert-github-repo-owners --dry-run

# Send the 30-day alerts:
./scripts/secman alert-github-repo-owners

# Custom window:
./scripts/secman alert-github-repo-owners --days 60

# Force-alert every eligible owner, regardless of trend (also covers repos with no baseline yet):
./scripts/secman alert-github-repo-owners --force

# Only notify one owner (e.g. to test the email without spamming everyone):
./scripts/secman alert-github-repo-owners --only-email owner@example.com

# Manage owner -> default email mappings:
./scripts/secman manage-github-owner-mappings add --owner acme-corp --email security@acme-corp.example.com
./scripts/secman manage-github-owner-mappings list
./scripts/secman manage-github-owner-mappings remove --owner acme-corp
./scripts/secman manage-github-owner-mappings import --file mappings.csv

# Auto-discover owner emails via the GitHub API (preview, then run):
./scripts/secman manage-github-owner-mappings discover --dry-run
./scripts/secman manage-github-owner-mappings discover
```

Both authenticate with `SECMAN_ADMIN_NAME` / `SECMAN_ADMIN_PASS` against `SECMAN_HOST` (ADMIN required; import also accepts VULN via the REST endpoint). Exit codes: 0 success, 1 failure/partial failure, 2 usage error.

## MCP tools

See `docs/MCP.md`. All require **User Delegation** (`X-MCP-User-Email`).

- `import_github_repos` — no arguments. Delegated user must be ADMIN or VULN; API key needs `VULNERABILITIES_READ`. Errors: `NO_GITHUB_CONFIG` when no enabled connection exists.
- **Connections** (delegated user must be ADMIN, like the REST controller): `list_github_connections`, `get_github_connection {id}`, `test_github_connection {id}` (API key `INTEGRATIONS_READ`); `update_github_connection {id, displayName?, apiBaseUrl?, allowedOrganizations?, installationId?, organization?, ownerDiscoveryEnabled?}`, `delete_github_connection {id, confirm: true}`, `set_github_connection_enabled {id, enabled}` (API key `INTEGRATIONS_WRITE`). **Secrets stay out of MCP by decision**: no tool creates a connection or accepts a private key or webhook secret (a key sent through an AI client would pass through its context and logs); `update_github_connection` rejects `privateKey*`, `webhookSecret` and any unknown argument, and no tool returns a key or secret (`privateKeyConfigured` / `webhookSecretConfigured` booleans only). Creating a connection and rotating secrets is UI/REST only.
- **Repositories** (delegated user ADMIN, VULN or SECCHAMPION; API key `VULNERABILITIES_READ`): `list_github_repositories {instance?, status?, unowned?, minSeverity?, q?, includeRemoved?, page?, size?}`, `get_github_repository {id}`, `list_github_repo_alerts {repositoryId, severity?}`, `get_github_summary`.
- `send_github_repo_alerts` — `{dryRun?: boolean, thresholdDays?: number, force?: boolean, onlyEmail?: string}` (defaults false / 30 / false / all owners). Delegated user must be ADMIN; API key needs `NOTIFICATIONS_SEND`.
- `list_github_owner_email_mappings` — no arguments. Delegated user must be ADMIN, VULN, or SECCHAMPION; API key needs `VULNERABILITIES_READ`.
- `create_github_owner_email_mapping` — `{owner: string, email: string}`. Delegated user must be ADMIN or VULN; API key needs `VULNERABILITIES_READ`. Backfills blank repo `ownerEmail`s for that owner.
- `delete_github_owner_email_mapping` — `{id: number}`. Delegated user must be ADMIN or VULN; API key needs `VULNERABILITIES_READ`.
- `discover_github_owner_email_mappings` — `{dryRun?: boolean}` (default false). Delegated user must be ADMIN or VULN; API key needs `VULNERABILITIES_READ`. Errors: `NO_GITHUB_CONFIG` when no active configuration exists.

## Email

Template: `src/backendng/src/main/resources/email-templates/github-repo-alert.{html,txt}` — one email per owner, a table of their non-decreasing repos with current vs baseline counts and the baseline date.

## Import behaviour, outcomes and rate limits

**What is read.** For every enabled connection: `GET /app/installations` (paged), narrowed by the connection's Installation ID / Organization pin and `Allowed organizations`; suspended installations are skipped. For each installation an installation token is requested (cached per connection **and** installation until 5 minutes before expiry, so two installations or two connections never share a token), then `GET /installation/repositories`. **Organisation installations** read one stream `GET /orgs/{org}/dependabot/alerts?state=open&per_page=100`, following `Link: rel="next"` only to the same scheme, host and port as the API base, and group the alerts by repository id; a repository missing from the stream has no open alerts and is stored as `OK` with zero counts. **User installations**, and organisations whose stream answers 403/404 (or fails with a non-rate-limit error, or holds more than 200 000 open alerts), are read per repository. All four severities are counted (`moderate` is read as `medium`).

**Alerts-enabled check (optional).** With the **Administration** permission on the installation, a repository that is missing from the stream is checked with `GET /repos/{o}/{r}/vulnerability-alerts` (204 = on, 404 = off → `DISABLED`), at most every `secman.github.import.status-refresh-days` (default 7, env `SECMAN_GITHUB_IMPORT_STATUS_REFRESH_DAYS`) per repository. Without that permission the check never runs. The first import after granting the permission makes one extra call per zero-alert repository.

Each repo's alerts answer is classified; only a successful answer (`OK`) replaces that repo's stored counts and alert rows and writes a snapshot.

| GitHub answer | Class | Stored status | Import behaviour |
|---|---|---|---|
| 2xx | OK | `OK` | counts, alert rows (upsert, closed ones deleted) and snapshot written; `last_alerts_ok_at` set |
| 404, or 403 saying alerts are disabled | DISABLED | `DISABLED` | repo listed in `reposWithAlertsDisabled`; counts, alerts and snapshots untouched |
| other 403 | FORBIDDEN | `FORBIDDEN` | reported in `errors`; `last_import_error` set; data untouched |
| 429, 403 with `x-ratelimit-remaining: 0`, 403 with `retry-after` | RATE_LIMITED | unchanged | `retry-after` up to 30 s is honoured once; otherwise that **installation** stops, the failing repo and every repo not yet processed are listed in `errors`; other installations continue |
| 5xx, timeout, malformed body | ERROR | `ERROR` | retried once after 1 s, then reported as `read failed (HTTP n)` (never the response body); data untouched |

Repository metadata (name, owner, visibility, default branch, pushed time, connection, installation, `last_seen_at`) is refreshed on every outcome that reaches the repo, and the status is stored on the row, so a repo that is `FORBIDDEN` or `ERROR` is visible in the list instead of silently stale. Counts of a non-OK repo are "as of `last_alerts_ok_at`".

**Removal.** A repo is marked `removed_at` only when a **complete** listing of its installation no longer contains it: the installation listing succeeded, no rate limit stopped the run, and every listed repo was persisted. A run that is partial for any reason never marks removals. `removed_at` is cleared when the repo reappears. Removed repos are hidden from the list, summaries and totals unless `includeRemoved=true`.

A repo that is skipped keeps its previous counts and snapshots, so the 30-day baseline is never polluted by a zero that GitHub did not actually report. Troubleshooting: a run whose `errors` end in `not processed (rate limited)` shares the App's hourly budget with another consumer; rerun later or move the cron. Many repos suddenly removed means an installation lost access (check **Test connection**).

## Statuses at a glance

| Status | Meaning | Action |
|---|---|---|
| `OK` | alerts read; counts current | — |
| `DISABLED` | Dependabot alerts off for the repo/org | enable them in GitHub, or leave |
| `FORBIDDEN` | the App lacks *Dependabot alerts* on this repo/org | grant the permission, include the repo in the installation |
| `ERROR` | the last read failed (HTTP status in `lastImportError`) | rerun; check GitHub status |
| `UNKNOWN` | never read | run the import |

## Scheduling

Run the import daily (cron-safe, idempotent upsert) and the alert e.g. weekly:

```cron
15 6 * * *  pass-cli run --env-file secman.env -- /path/to/scripts/secman import-github-repos
30 7 * * 1  pass-cli run --env-file secman.env -- /path/to/scripts/secman alert-github-repo-owners
```

Future work: an in-backend scheduler (following `scheduler/AwsAccountRiskAssessmentReminderScheduler.kt`) could replace the cron entries.
Multi-tenant connections and all-severity counts are implemented (this document); the scheduler and owner discovery without metadata are planned in [`GITHUB_DEPENDABOT_OWNER_NOTIFICATION_PLAN.md`](GITHUB_DEPENDABOT_OWNER_NOTIFICATION_PLAN.md) (designs: [`GITHUB_DEPENDABOT_OWNER_NOTIFICATION_DESIGN.md`](GITHUB_DEPENDABOT_OWNER_NOTIFICATION_DESIGN.md), [`GITHUB_DEPENDABOT_SECMAN_SOURCE_DESIGN.md`](GITHUB_DEPENDABOT_SECMAN_SOURCE_DESIGN.md)).

## Files

- Entities: `src/backendng/.../domain/GithubAppConfig.kt` (`apiBaseUrl`, `effectiveApiBaseUrl()`, masking), `GithubRepository.kt` (+ `AlertsStatus`), `GithubRepoFindingSnapshot.kt`, `GithubRepoAlertException.kt`, `GithubRepoDependabotAlert.kt`, `GithubOwnerEmailMapping.kt` (+ Flyway `V238__github_repos.sql`, `V239__github_repo_dependabot_alerts.sql`, `V240__github_owner_email_mapping.sql`, `V241__github_app_config_api_base_url.sql`, `V321__github_multi_connection.sql`)
- Services: `GithubAppClientService.kt` (App JWT via `util/PemUtils.kt`, installation enumeration and tokens per connection+installation, repo/alert queries, organisation alert stream, `fetchPublicEmail`, per-config `apiBaseUrl`), `GithubApiSafety.kt` (response classifier, link/name safety, `GithubInstances`, `GithubPermissions`, API host policy), `GithubConnectionService.kt` (connection rules shared by REST and MCP), `GithubRepoImportService.kt`, `GithubRepositoryQueryService.kt` (filters, paging, summary shared by REST and MCP), `GithubRepoAlertService.kt`, `GithubOwnerEmailMappingService.kt`, `GithubOwnerEmailDiscoveryService.kt`, `CSVGithubOwnerEmailMappingParser.kt`
- Controllers: `GithubConfigController.kt`, `GithubRepositoryController.kt` (also owns `/owner-email-mappings`, incl. `/discover`), `CliController.kt` (`/github-repo-alerts/send`)
- MCP: `mcp/tools/ImportGithubReposTool.kt`, `SendGithubRepoAlertsTool.kt`, `ListGithubOwnerEmailMappingsTool.kt`, `CreateGithubOwnerEmailMappingTool.kt`, `DeleteGithubOwnerEmailMappingTool.kt`, `DiscoverGithubOwnerEmailMappingsTool.kt`, `GithubConnectionTools.kt` (six connection tools), `GithubRepositoryTools.kt` (four repository tools) (auto-registered as `@Singleton` `McpTool` beans; permissions in `McpToolPermissions.kt`)
- CLI: `src/cli/.../commands/ImportGithubReposCommand.kt`, `AlertGithubRepoOwnersCommand.kt`, `ManageGithubOwnerMappingsCommand.kt` + `AddGithubOwnerMappingCommand.kt`, `ListGithubOwnerMappingsCommand.kt`, `RemoveGithubOwnerMappingCommand.kt`, `ImportGithubOwnerMappingsCommand.kt`, `DiscoverGithubOwnerMappingsCommand.kt`
- UI: `pages/github-repos.astro` + `components/GithubRepoTabs.tsx` (tab shell), `GithubRepoManagement.tsx`, `GithubOwnerEmailMappings.tsx`, `pages/admin/github-config.astro` + `components/GithubConfigManagement.tsx`, `services/githubReposService.ts`, pure logic with `node:test` coverage in `utils/githubConnections.ts` and `utils/githubRepos.ts`
- Tests: `GithubRepoImportServiceTest`, `GithubMultiTenantClientTest`, `GithubAppClientServiceTest`, `GithubInstancesTest`, `GithubContractVectorsTest` (runs `docs/contracts/github-owner-resolution-v1.json`: classification, link and name cases), `GithubMcpToolsTest`, `GithubConfigControllerIntegrationTest`, `GithubRepositoryControllerIntegrationTest`, CLI `ListGithubReposCommandTest`
- E2E: Phase 8d in `scripts/test/test-e2e-vuln-exception-full.sh`
