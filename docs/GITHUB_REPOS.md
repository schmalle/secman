# GitHub Repository Vulnerability Management

secman can inventory all GitHub repositories accessible via one or more **GitHub App connections** (github.com, GHE.com tenants and GitHub Enterprise Server side by side), track each repo's open **Dependabot alerts of all four severities** (critical, high, medium, low) over time, and **alert repo owners whose high/critical counts have not decreased in 30 days** — with per-repo exceptions. Who the owner of a repository is, is worked out from evidence in GitHub (see [How the owner is found](#how-the-owner-is-found)); GitHub does not have to carry any owner metadata.

The GitHub calls happen **server-side** using GitHub App credentials stored (encrypted) in secman — no personal access token management. The CLI and MCP tools only trigger backend operations.

Concepts: a **connection** is one GitHub App on one **instance** (the web host: `github.com`, `<tenant>.ghe.com` or a GHES host); an **installation** is that App installed on one organisation or user account. secman discovers the installations of every enabled connection (`GET /app/installations`) and imports all of them.

## Contents

[Modes](#modes) · [Architecture](#architecture) · [GitHub App setup](#github-app-setup) · [Setup by deployment type](#setup-by-deployment-type) · [Configuration reference](#configuration-reference) · [Data model](#data-model-v238-v239-v241-v321-v322-v323-v324-v325-v326) · [30-day rule](#the-30-day-non-decrease-rule) · [Manual notifications](#manual-notifications-digest-non-decrease-new-critical-oversight) · [Owner mappings](#owner-email-mappings-organisation-wide-default) · [How the owner is found](#how-the-owner-is-found) · [UI](#ui) · [REST API](#rest-api) · [CLI](#cli) · [MCP tools and parity](#mcp-tools) · [Import behaviour](#import-behaviour-outcomes-and-rate-limits) · [Webhooks](#webhooks) · [Edge collector](#edge-collector) · [Scheduling and runbook](#scheduling-lease-and-runs) · [Security notes](#security-notes) · [Troubleshooting](#troubleshooting-1) · [Testing](#testing) · [Files](#files)

## Modes

The feature has three ways to get alerts into one place and one way to mail owners. Pick by what SecMan can reach.

| Mode | When | Who reads GitHub | Who mails owners |
|---|---|---|---|
| **Server-side import** (this document) | SecMan can reach the GitHub API (github.com, GHE.com, or a GHES host listed in `SECMAN_GITHUB_ALLOWED_API_HOSTS`) | the backend, with the GitHub App credentials stored (encrypted) in SecMan; optional [webhooks](#webhooks) refresh single repositories within seconds | SecMan, only on a manual command ([Manual notifications](#manual-notifications-digest-non-decrease-new-critical-oversight)) |
| **Edge collector** (`secman_source collect --submit`) | an instance SecMan cannot reach (air-gapped or segmented GHES) | `secman-dependabot` inside that network, which posts snapshots to `POST /api/integrations/v1/dependabot-snapshots` ([Edge collector](#edge-collector)) | SecMan, same command as above |
| **Standalone** (`secman-dependabot`, no SecMan) | no SecMan server at all, or a tenant that should stay separate | `secman-dependabot` with a local SQLite state file | `secman-dependabot notify` over the SMTP relay in its own configuration; unowned repositories go to the address given with `--unowned-recipient` because the checker does not know SecMan's ADMIN and SECCHAMPION users |

The owner rules are the same in all three modes: both implementations run the executable specification `docs/contracts/github-owner-resolution-v1.json` and the same mail templates (byte-identical, compared by `scripts/check-integration-contract.sh`). Documentation of the checker (separate repository `extensions/secman_source`, gitignored here): `docs/dependabot.md` (commands, credentials, owner rules, notification, connected mode, scheduling), `docs/dependabot-architecture.md` (design), `docs/github-apps.md`, `docs/github-enterprise.md` and `docs/secman-integration.md` (service user and scanner). Design records here: [`GITHUB_DEPENDABOT_OWNER_NOTIFICATION_PLAN.md`](GITHUB_DEPENDABOT_OWNER_NOTIFICATION_PLAN.md), [`GITHUB_DEPENDABOT_OWNER_NOTIFICATION_DESIGN.md`](GITHUB_DEPENDABOT_OWNER_NOTIFICATION_DESIGN.md), [`GITHUB_DEPENDABOT_SECMAN_SOURCE_DESIGN.md`](GITHUB_DEPENDABOT_SECMAN_SOURCE_DESIGN.md).

## Architecture

```
 GitHub (github.com | <tenant>.ghe.com | GHES)                       secman_source (separate repository)
   │  REST: installations, repositories, Dependabot alerts,            collect --submit ── POST /api/integrations/v1/
   │        owner evidence (property, CODEOWNERS, admins, commits)     │                        dependabot-snapshots
   │  Webhooks ─▶ POST /api/public/github/webhooks/{connectionId}      │                        (assigned service user)
   ▼                (HMAC, queue, worker re-reads GitHub)              ▼
 ┌──────────────────────────── SecMan backend ──────────────────────────────────────────────┐
 │ github_app_config (connections) ─▶ GithubImportCoordinator (lease + run) ─▶ github_repository,        │
 │ github_repo_dependabot_alert, github_repo_finding_snapshot                                              │
 │ owner resolution ─▶ github_repo_contact, github_identity_link, recipients on the repository             │
 │ notification plan ─▶ outbox github_repo_notification ─▶ EmailService ─▶ owners + ADMIN/SECCHAMPION     │
 └───────────────▲───────────────────────▲───────────────────────▲──────────────────────────────────────────┘
                 │ REST /api/github*     │ MCP tools (delegation)│ CLI ./scripts/secman …  + UI /github-repos
```

### Import and 30-day alert flow

```
Admin → GitHub App (UI)  ──▶ github_app_config  (one row per connection, several enabled;
                                    │              private key + webhook secret encrypted at rest)
Scheduler (opt-in) ──────┐          ▼
CLI import-github-repos ─┤   GithubImportCoordinator ── lease (github_import_lease) + run row (github_import_run)
MCP import_github_repos ─┼─▶ POST /api/github/import[/jobs] ──▶ for each enabled connection, each installation:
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
   - Optional, used by the owner resolution and by the alerts-enabled check: **Contents** (CODEOWNERS and commit history), **Administration** (teams with access, alerts-enabled check) and **Members** (organization, read-only: team maintainers, SCIM on Enterprise Cloud). Custom property values need only Metadata. **Test connection** reports them separately as "optional missing"; without one of them only that evidence source is skipped.
2. Install the App on your organization(s) (all repos or a selection — secman sees exactly what the App sees). An App installed on several organisations or on user accounts is imported with **all** its installations.
3. Note the **App ID** and generate/download a **private key** (`.pem`, PKCS#1 `BEGIN RSA PRIVATE KEY`; PKCS#8 also accepted).
4. In secman: **Admin → GitHub App** → *Add Connection* → enter App ID + private key (and the API base URL for a GHE.com tenant or GHES). `Installation ID`, `Organization` and `Allowed organizations` are optional: with none set every installation is imported; **Installation ID** or **Organization** pins one installation (as before); **Allowed organizations** (comma list of account logins) narrows the import and applies on top of a pin. Use **Test connection** to validate.

Any number of connections can be **enabled** at once (one per App per instance: `(instance_host, app_id)` is unique). Enabling a connection does not disable the others; `POST /api/github-config/{id}/activate` stays as an alias of `/enable`. The private key and the webhook secret (verifies webhook deliveries, see Webhooks) are encrypted at rest (`EncryptedStringConverter`) and every API response masks them as `***HIDDEN***`; sending the mask back keeps the stored value.

**Connection test.** `POST /api/github-config/{id}/test` signs an App JWT, lists the installations and returns, per installation: account login and type, repository selection, whether the connection's pin/filter imports it, `permissionsGranted`, `permissionsMissing` (required: Metadata, Dependabot alerts) and `optionalMissing` (Contents, Administration, Members for organisations). It never calls repository endpoints.

**GitHub Enterprise Server (corporate tenants)**: set `API Base URL` to your GHES REST API root, e.g. `https://ghe.corp.example.com/api/v3` (note the `/api/v3` suffix — GHES doesn't serve the API at the bare hostname the way github.com does). Leave it empty for public github.com. Every GitHub API call the App client makes — import, alerts, and owner-email discovery — uses this URL.

**API host rule.** The API base URL must be `https` (default port, no credentials, no query) and its host must appear in `secman.github.allowed-api-hosts` (env `SECMAN_GITHUB_ALLOWED_API_HOSTS`, default `api.github.com`). GHE.com tenants (`https://api.<tenant>.ghe.com`) and GHES appliances are simply hosts in that list. A host that resolves to loopback, private or link-local addresses is refused unless it is also in `secman.github.private-api-hosts` (env `SECMAN_GITHUB_PRIVATE_API_HOSTS`, default empty); even then link-local and metadata addresses stay refused. The rule is enforced when the configuration is created or updated, on **Test connection**, and before each import and owner discovery, so tightening the allowlist takes effect without editing stored configurations. Pagination (`Link: rel="next"`) is followed only to the same scheme, host and port as the API base; owner and repository names are validated (`^[A-Za-z0-9][A-Za-z0-9_-]*$`, `^[A-Za-z0-9_.-]+$`, not `.`/`..`) and URL-encoded before they enter a request path.

**Client ID / Client secret are not needed.** The App's settings page also shows a Client ID and a "Client secrets" section — those are a separate credential pair for the *user-to-server* OAuth flow (signing users in through the App; see [GitHub's docs](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/identifying-and-authorizing-users-for-github-apps)) and are unrelated to this integration, which only [authenticates as the App itself](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/authenticating-as-a-github-app) (App ID + private key → signed JWT → installation access token). The client secret is a plain opaque bearer string, not a cryptographic key — do not paste it into the private key field.

## Setup by deployment type

| Deployment | API base URL (leave empty for github.com) | `SECMAN_GITHUB_ALLOWED_API_HOSTS` | Private network | Instance shown as |
|---|---|---|---|---|
| **github.com** (public) | empty | default `api.github.com` | no | `github.com` |
| **GHE.com tenant** (data residency) | `https://api.<tenant>.ghe.com` | add `api.<tenant>.ghe.com` | no | `<tenant>.ghe.com` |
| **GitHub Enterprise Server** (own appliance) | `https://ghe.corp.example/api/v3` | add `ghe.corp.example` | if the host resolves to a private address also add it to `SECMAN_GITHUB_PRIVATE_API_HOSTS` | `ghe.corp.example` |
| **GHES SecMan cannot reach** | not used | not used | not used | use the [edge collector](#edge-collector) |

Steps are the same everywhere: create the App on that instance and install it, add the API host to the allowlist and restart, **Admin → GitHub App → Add Connection → Test**, then `./scripts/secman import-github-repos`. A company GitHub in its own tenant is simply a second connection next to github.com; every repository row carries its `github_instance`, so the two never mix. Any number of connections can be enabled at once.

## Configuration reference

| Setting (`secman.github.…`) | Environment variable | Default | Meaning |
|---|---|---|---|
| `allowed-api-hosts` | `SECMAN_GITHUB_ALLOWED_API_HOSTS` | `api.github.com` | exact API hosts a connection may use (https, default port) |
| `private-api-hosts` | `SECMAN_GITHUB_PRIVATE_API_HOSTS` | empty | hosts from the list above that may resolve to private or loopback addresses; link-local stays refused |
| `import.enabled` / `import.cron` | `SECMAN_GITHUB_IMPORT_ENABLED` / `SECMAN_GITHUB_IMPORT_CRON` | `false` / `0 40 5 * * ?` | opt-in scheduled import of all enabled connections |
| `import.rate-limit-reserve` | `SECMAN_GITHUB_IMPORT_RATE_LIMIT_RESERVE` | `500` | stop an installation below this many remaining API calls; the run ends `PARTIAL` |
| `import.lease-ttl` | `SECMAN_GITHUB_IMPORT_LEASE_TTL` | `2h` | how long a crashed run blocks the next one |
| `import.status-refresh-days` | `SECMAN_GITHUB_IMPORT_STATUS_REFRESH_DAYS` | `7` | how often the alerts-enabled check repeats per repository (needs the Administration permission) |
| `owner-discovery.enabled` | `SECMAN_GITHUB_OWNER_DISCOVERY_ENABLED` | `false` | run the owner discovery after every import (on-demand runs always work) |
| `owner-discovery.custom-property-names` | `SECMAN_GITHUB_OWNER_PROPERTIES` | `owner-email,security-contact` | organisation properties read as the owner |
| `owner-discovery.trusted-email-domains` | `SECMAN_GITHUB_TRUSTED_EMAIL_DOMAINS` | empty (any) | domains an identity address must be in |
| `owner-discovery.commit-lookback-days`, `max-commit-pages`, `bot-logins`, `refresh-days`, `retention-days`, `max-codeowners-bytes` | none (`application.yml`) | `180`, `3`, `dependabot,renovate,github-actions`, `7`, `180`, `131072` | evidence limits |
| `webhooks.enabled` | `SECMAN_GITHUB_WEBHOOKS_ENABLED` | `false` | the receiver answers 404 until `true` |
| `webhooks.max-body-bytes` | `SECMAN_GITHUB_WEBHOOKS_MAX_BODY_BYTES` | `1048576` | largest accepted delivery (1 KiB to 8 MiB) |
| `webhooks.max-queued`, `drain-batch`, `drain-interval`, `retention-days` | none | `1000`, `50`, `10s`, `7` | queue bounds and cleanup |
| `notify.allowed-recipient-domains` | `SECMAN_GITHUB_NOTIFY_ALLOWED_DOMAINS` | empty (no ceiling) | server-side ceiling intersected with every `--allowed-domains` |
| `notify.min-severity`, `non-decrease-days`, `escalate-after-days`, `max-repos-per-mail` | none | `HIGH`, `30`, `60`, `100` | notification defaults |

The checker's own settings (state file, SMTP, GitHub tokens) are described in `extensions/secman_source/docs/dependabot.md`; `SECMAN_PRIVACY_NOTIFICATION_ALLOWED_DOMAINS` belongs to the unrelated personal-data mail. All variable names are also listed in `docs/ENVIRONMENT.md`.

## Data model (V238, V239, V241, V321, V322, V323, V324, V325, V326)

| Table | Purpose | Key fields |
|---|---|---|
| `github_app_config` | Connections (one App on one instance) | `app_id`, `private_key_pem` (encrypted), `installation_id?`, `organization?`, `api_base_url?` (V241 — GHES REST root, e.g. `https://ghe.corp.example.com/api/v3`; blank/null = public github.com), `is_active` (= enabled; several may be true), V321: `display_name`, `instance_host` (derived on save: `api.github.com` → `github.com`, `api.<t>.ghe.com` → `<t>.ghe.com`, GHES host[:port]), `allowed_organizations?`, `owner_discovery_enabled`, `webhook_secret?` (encrypted); unique `(instance_host, app_id)` |
| `github_repository` | Repo inventory | `github_repo_id` + `github_instance` (unique pair, rename-safe upsert key), `full_name`, `owner`, `owner_email?` (the **manual override**), `critical_count`, `high_count`, V321: `medium_count`, `low_count`, `github_connection_id?`, `installation_id?`, `alerts_status`, `last_alerts_ok_at`, `alerts_status_checked_at`, `last_import_error`, `last_seen_at`, `removed_at`, `visibility`, `default_branch`, `pushed_at`, `source` (`APP`), plus `last_import_at`, `last_high_critical_finding_at`, `archived`; V323: `recipients` (effective recipients, comma separated, at most three, before any domain filter), `unowned` (true when there are none; an indexed column so the Unowned filter stays a query), `owner_property_invalid`, `owner_discovered_at` (start of the last successful discovery), `recipients_resolved_at` |
| `github_repo_finding_snapshot` | Per-import count history | FK → repo (cascade), `snapshot_at`, `critical_count`, `high_count`, V321: `medium_count`, `low_count` |
| `github_repo_alert_exception` | Alerting exceptions | FK → repo (cascade), `reason`, `expiration_date?` (null = permanent), `created_by`, `created_at` |
| `github_repo_dependabot_alert` (V239) | Current open per-alert detail | FK → repo (cascade), unique `(repo, alert_number)` (V243), `package_name`, `ecosystem`, `manifest_path?`, `severity`, `ghsa_id?`, `cve_id?`, `summary?`, `vulnerable_version_range?`, `first_patched_version?`, `html_url?`, `alert_created_at?`, `alert_updated_at?`, V321: `first_seen_at` (when secman first saw it open; survives re-imports) |
| `github_import_run` (V322) | One row per import execution | `trigger_type` (`SCHEDULER`/`UI`/`CLI`/`MCP`), `actor`, `started_at`, `finished_at`, `status` (`RUNNING`/`SUCCESS`/`PARTIAL`/`FAILURE`), `repos_seen`, `repos_ok`, `repos_failed`, `repos_removed`, `alerts_open`, `rate_limited`, `errors` (JSON array, at most 200 one-line sanitised entries, never a response body) |
| `github_import_lease` (V322) | The cross-instance import lock | one seeded row `name = 'github-import'`: `holder` (`proc-<id>/run-<runId>`), `run_id`, `locked_until` |
| `github_repo_contact` (V323) | A candidate owner of a repository with its evidence | FK → repo (cascade), `email` and `github_login` (both `NOT NULL DEFAULT ''`, so the plain unique key works on MariaDB), `github_user_id?`, `source` (`CUSTOM_PROPERTY`, `APP_REGISTER`, `CODEOWNERS`, `REPO_ADMIN`, `COMMIT_ACTIVITY`, `ORG_MAPPING`), `confidence` (`AUTHORITATIVE`, `HIGH`, `MEDIUM`; there is no LOW), `evidence_key`, `evidence`, `status` (`SUGGESTED`, `CONFIRMED`, `REJECTED`), `decided_by`, `decided_at`, `first_seen_at`, `last_seen_at`; unique `(repo, source, email, github_login)` |
| `github_identity_link` (V323) | GitHub login → verified e-mail | `github_instance`, `github_login` (lower case), `github_user_id?`, `email`, `user_id?` (FK → `users`, `ON DELETE SET NULL`), `source` (`OAUTH`, `MANUAL`, `SCIM`, `SIGNED_COMMIT`), `created_by`, `updated_at`; unique `(github_instance, github_login, source)` so one login can hold several sources and the resolver applies its precedence |
| `github_webhook_delivery` (V325) | Received webhook deliveries | `delivery_id` (unique), `connection_id`, `event`, `action?`, `received_at`, `status` (`QUEUED`/`PROCESSING`/`DONE`/`IGNORED`/`FAILED`), `routing`, `repo_github_id?`, `installation_id?`, `repo_ids?` (at most 50, installation events), `claimed_at?`, `processed_at?`, `detail?` (short code); no payload and no signature are stored; rows older than 7 days are deleted |
| `github_repo_notification` (V324) | The notification outbox | `event_key` (unique, SHA-256 of policy, recipient, period, repo ids, content hash), `policy`, `period`, `kind` (owner or oversight), `recipient`, `status` (`PENDING`/`SENT`/`FAILED`), `attempts`, `repo_ids`, subject and bodies (kept only while retryable), `actor`, `send_id`, `sent_at` |
| `github_collector_report` (V326) | Idempotency rows of the edge collector | unique `(scanner_id, instance, collected_at, github_repo_id)`, `owner_login`, `run_id`; `github_repository.collector_scanner_id`, `github_import_run.collector_scanner_id` / `collected_at` (unique per scanner and `collectedAt`), `integration_scanner.github_instance` |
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
4. **Alerts** when `current ≥ baseline` (not decreased), grouped into **one email per recipient** listing all of that recipient's non-decreasing repos (the repository's effective recipients, see below; the manual `ownerEmail` is one of them) with current-vs-baseline counts.
5. Repos that qualify but have **no effective recipient** are reported in `unmappedRepos` (the same repos as the Unowned tab) — run the owner discovery, confirm a candidate, set the email in the UI (or via `PUT /api/github/repositories/{id}/owner-email`), or map the owner once (see below). `alertedRepos[].ownerEmail` is the first recipient (kept for existing consumers) and `alertedRepos[].recipients` lists all of them; `onlyEmail` selects the repos that list that address as a recipient.

The alert run reads only the secman DB — no GitHub round-trip — so it is fast and works even when GitHub is unreachable. Run the **import regularly** (e.g. daily cron) to build accurate history.

## Manual notifications (digest, non-decrease, new-critical, oversight)

There is **no notification scheduler**. Mail goes out only when someone presses **Send** in the Notifications tab, runs `notify-github-repo-owners`, or calls the MCP tool `send_github_repo_notifications`; the older `alert-github-repo-owners` / `send_github_repo_alerts` are the NON_DECREASE policy with the same outbox. Every call can be previewed first (`--dry-run`, `preview_github_repo_notifications`, the Preview button): the preview builds the same plan as the send and stops before the outbox, so it writes nothing and shows exactly who would be mailed.

**Policies.**

| Policy | Selects | Owner mail |
|---|---|---|
| `digest` | repos with open alerts at or above `--min-severity` (default `high`; `critical`, `high`, `medium` only, **`low` is never notified**) | one mail per repository and recipient: counts by severity, change since the previous digest (from the snapshot taken then), oldest open critical in days, the top 10 alerts (package, fix version, age, link), a "not improving for 30 days" line, and the link to the repository's Dependabot page |
| `non-decrease` | the 30-day rule above (`current >= baseline`, baseline = newest OK snapshot at least `non-decrease-days` old); `--force` keeps its meaning | the existing `github-repo-alert` mail, one per recipient covering all their repos |
| `new-critical` | critical alerts whose `first_seen_at` is after the previous **successful** `new-critical` send | one mail per repository and recipient listing the new alerts |

All policies skip archived repositories, repositories a complete listing no longer contained, repositories with an **active alert exception**, and repositories whose alert status is not `OK` (the unreadable ones go to the oversight mail). Selection pages the repositories and batch-loads exceptions, snapshots, alerts and contacts once per page (no query per repository).

**Oversight mail.** In the same command, every enabled user with **ADMIN or SECCHAMPION** whose address passes the domain filter gets one message with: repositories without any recipient (with the best suggested candidate and a link to the SecMan page where it is confirmed), repositories whose recipients were all rejected by the domain filter (the rejected **domains** only, not the addresses), repositories with an invalid owner custom property, repositories whose alerts have not decreased for `escalate-after-days` (default 60), and repositories with alert status `DISABLED`, `FORBIDDEN` or `ERROR`. Each section shows at most `max-repos-per-mail` (default 100) lines and summarises the rest. If there is oversight content and no ADMIN/SECCHAMPION address passes the filter, the result has `oversightUndeliverable: true` and the CLI exits 1.

**Domain filter.** `--allowed-domains a.example,b.example` (REST `allowedDomains`) matches the exact domain after `@`; subdomains must be listed. Omitted = no restriction, **an empty list allows nothing** (contract rules R12/R13 of `docs/contracts/github-owner-resolution-v1.json`). The list is intersected with the optional server ceiling `secman.github.notify.allowed-recipient-domains` (env `SECMAN_GITHUB_NOTIFY_ALLOWED_DOMAINS`); the same filter applies to owner mails, the oversight recipients and `--retry-failed`. A repository whose recipients are all removed counts as unowned and appears in the oversight mail. At most three recipients per repository.

**Outbox.** Each mail is a row in `github_repo_notification` (V324) with a unique `event_key` = SHA-256 of `policy | recipient | period | sorted repo ids | content hash`. The period is the ISO week (`2026-W51`) for `digest` and `non-decrease` and the send id for `new-critical`. A send reserves rows with `INSERT IGNORE` (each in its own short transaction), claims a row with a conditional update, sends **outside any transaction** through `EmailService` and marks `SENT` or `FAILED` with a short code (`NOT_ACCEPTED`, `SEND_ERROR`; never a server message). An identical second send in the same period reserves nothing and mails nobody (`alreadySent`); changed content (a new alert, different counts) is a new event. The content hash covers counts and alert numbers, not the ages, so it is stable for a day. The subject and bodies of a row are kept only while it can still be retried and are cleared when it is `SENT`. `--retry-failed` resends the `FAILED` rows of the current period (for `new-critical`: of the latest send), at most 5 attempts each, and respects the domain filter; it plans nothing new. The log shows `PENDING` (claimed, outcome unknown: not retried automatically), `SENT`, `FAILED`; a recipient the domain filter removes is never reserved (it appears in the oversight mail), so `REJECTED_DOMAIN` is reserved for future use. Logs carry the actor, policy, counts and the recipient **domains** only.

**Templates.** `email-templates/github-repo-digest`, `github-repo-new-critical`, `github-repo-oversight` (`.txt` and `.html`) are byte-identical to the ones `secman_source` ships (`${name}` placeholders; `scripts/check-integration-contract.sh` runs `cmp` on all six). `EmailTemplateRenderer.renderDollar` substitutes in one pass, HTML-escapes every value, never re-expands a value, and fails on a missing one; links are rendered only for `https://<instance host>/...` and the SecMan base URL. The oversight footer names the secman_source command; in SecMan the same fix is the Unowned tab or `github-repo-contacts`.

## Owner email mappings (organisation-wide default)

`github_repository.owner` (the GitHub org/user login, filled on import) is unrelated to the repository's recipients. `github_owner_email_mapping` maps an **owner login → default email once**; the owner discovery uses it as the **ORG_MAPPING** source (MEDIUM): every repo under that owner gets that address as a candidate when nothing better exists.

**Behaviour change (V323).** Mappings no longer write `ownerEmail`. Earlier versions copied the address into `ownerEmail` on import and on every mapping create/update, which made an inferred value indistinguishable from a decision an admin took. Now `ownerEmail` is only the manual override. Consequences:

- Creating, updating or deleting a mapping changes nothing on the repositories until the next owner discovery (`github-owner-discovery`, **Find owners** in the UI, or the run after an import). The import no longer fills `ownerEmail` either.
- V323 released every `ownerEmail` that equalled its owner's mapping from the manual slot and carried it over as the repository's recipient, so the 30-day alert keeps its recipients until the first discovery recomputes them. All other `ownerEmail` values stay what they were: manual.
- Without any discovery run, only the manual owner and confirmed contacts count. Run the discovery once after upgrading (`./scripts/secman github-owner-discovery`), or set `SECMAN_GITHUB_OWNER_DISCOVERY_ENABLED=true` so it follows each import.
- Deleting a mapping removes the ORG_MAPPING candidate at the next discovery (until then the stored suggestion still counts).
- Managed in the UI under **Vulnerability Management → GitHub → Owner email mappings** (ADMIN/VULN create/edit/delete; ADMIN/VULN/SECCHAMPION view) or in bulk via CSV (`owner,email`): `POST /api/github/owner-email-mappings/upload-csv`.

### Auto-discovery (best-effort, opt-in)

The mapping table above is otherwise entirely manual. `GithubOwnerEmailDiscoveryService` adds an **explicitly-triggered** complement: for every already-imported repo with **no `ownerEmail` set**, it calls `GET /users/{owner}` — the same endpoint for both org and user accounts — and reads the account's **public email**, if any. Most GitHub accounts don't expose one (orgs have none by default; user emails are usually private), so this is genuinely best-effort, not a replacement for the manual/CSV workflow.

- **Scope**: only repos already imported into secman (never calls GitHub's repo-listing API), grouped by owner, and only owners that don't already have a mapping.
- **On a hit**: creates a `github_owner_email_mapping` row exactly as the manual/CSV path does — same validation (no repository is changed; the owner discovery picks the mapping up).
- **On a miss** (404, or an account with no public email): the owner is reported, not retried automatically — set it manually or via CSV if you have another source for that address.
- **Dry-run**: preview discovered owner → email pairs without writing anything.
- **Import is unaffected**: `import-github-repos` still never calls GitHub for emails — discovery is a separate, explicit action, run via CLI (`manage-github-owner-mappings discover`) or MCP (`discover_github_owner_email_mappings`).
- Works against GitHub Enterprise Server tenants via the App config's `API Base URL` (see GitHub App setup, above).

## How the owner is found

A plain-language summary for everyone who gets (or wants to avoid) a Dependabot mail. SecMan decides **per repository** who to write to, in this order. The first rule that produces an address wins; the rest is shown as suggestions.

**Option A — put the owner on the repository (recommended, and optional).** If your organisation defines a **custom property** on its repositories (GitHub: organisation *Settings → Repository → Custom properties*, e.g. a text property `owner-email`; `security-contact` is also read), SecMan reads it and uses exactly those addresses (one to three, separated by comma or semicolon). Nothing else is guessed for that repository. Nothing in SecMan needs the property to exist: if it is not defined, empty or invalid, SecMan falls through to Option B. A repository whose property exists but holds no valid address is flagged to the administrators so someone fixes it.

**Option B — no metadata at all.** SecMan looks at the evidence a repository already has and only uses what it can verify (there is no "low confidence" guessing):

1. **A person decided.** The manual owner e-mail on the repository, or a candidate an admin or security champion confirmed, always wins. A rejected candidate is never suggested again.
2. **Application register.** If the register entry of an application names this repository (GitHub repository URL), its business owner and application manager are used.
3. **CODEOWNERS** (`.github/CODEOWNERS`, `CODEOWNERS` or `docs/CODEOWNERS` on the default branch): the owners of the last catch-all rule (`*`), or without one the two owners that appear most. Team owners (`@org/team`) are expanded to the team's maintainers.
4. **Repository admins.** People with direct admin access and the maintainers of teams with admin or maintain access.
5. **Recent committers.** People who made at least three of the commits of the last 180 days (recent ones count more), bots excluded.
6. **Organisation mapping.** The default address configured for the owner login (Owner email mappings).

A GitHub **login** is only turned into an **address** through a verified link (see below); a commit's e-mail field alone proves nothing and is never used. Levels 1 and the property are authoritative, 2 and 3 are HIGH, 4 to 6 are MEDIUM. The recipients are the candidates of the highest level present, at most three. If there are none, the repository is **unowned**: it shows up on the Unowned tab and, when notifications are added, in the administrators' oversight mail.

**Identity links (login → address).** SecMan learns that `jdoe` is `jane.doe@corp.example` from, in this order of trust: (1) **GitHub sign-in** — when someone signs in to SecMan through the GitHub identity provider, SecMan stores the GitHub account id, login and the SecMan user's address; (2) **manual links** from admins (Identity links tab, `manage-github-identities`, MCP); (3) **SCIM** on GitHub Enterprise Cloud organisations (the SCIM `userName` must equal the GitHub login — pilot this in your tenant before relying on it; it applies to Enterprise Managed Users where the login is the SCIM user name); (4) **signature-verified commits** — a commit that GitHub marks as validly signed proves the committer account owns that committer address. If `secman.github.owner-discovery.trusted-email-domains` is set, an address outside those domains is ignored.

**Review workflow.** *Vulnerability Management → GitHub → Unowned* lists the repositories without recipients with the best suggestion. Expand a repository to see all candidates with source, confidence and evidence and press **Confirm** or **Reject** (ADMIN, VULN, SECCHAMPION; every decision is logged with who, which repository and the outcome). **Find owners** runs the discovery on demand (**Preview** shows the result without storing it). Missing GitHub App permissions do not stop it: without *Contents* there is no CODEOWNERS or commit evidence, without *Administration* no teams, without *Members* no team maintainers; each source is skipped and the run reports which one (`missingPermission`).

**When it runs.** On demand (UI, `github-owner-discovery`, MCP `run_github_owner_discovery`, `POST /api/github/owner-discovery/jobs`) and, when `SECMAN_GITHUB_OWNER_DISCOVERY_ENABLED=true`, after every import. A repository is resolved when it is new, was pushed since its last resolution or its resolution is older than `refresh-days` (7). A connection can opt out (`owner_discovery_enabled`). One run at a time per backend instance (a second call answers 409); an on-demand call handles at most `limit` repositories (default 200, at most 1000) or the given ids (at most 200) — run it again for the rest. A repository whose evidence cannot be read (GitHub errors) is reported `FAILED` and retried next time; a rate limit (fewer than `rate-limit-reserve` calls left) ends the run early. About eight to ten API calls are needed per repository (fewer for repositories not pushed within the lookback), so on a very large fleet let the scheduled run spread over several nights or raise the budget.

**What is stored and for how long.** Suggestions not seen for `retention-days` (180) are deleted; confirmed and rejected contacts, identity links and the manual owner stay until an admin removes them. See `docs/DATAPRIVACY.md`.

## UI

- **Vulnerability Management → GitHub** (`/github-repos`), visible to ADMIN, VULN, SECCHAMPION, with these tabs:
  - **Repositories**: repository (link), instance, owner, **critical**, **high**, **medium**, **low**, status badge (OK / Disabled / No access / Error / Unknown; tooltip = stored error), last import, last high/critical finding, **recipients** with a source/confidence chip each (or "unowned" with the best suggestion), manual owner email edit (ADMIN/VULN), exception badge. Filters: search, instance, status, minimum severity, "unowned only". Toolbar: **Import now** (ADMIN/VULN): starts a background run, follows it until it ends and reports the outcome; when another import already holds the lease it waits for that run instead of failing. Per-row: create/remove an alert exception (reason + optional expiry) — ADMIN/VULN; expand (chevron) to show the **owner candidates** (evidence, Confirm/Reject for ADMIN/VULN/SECCHAMPION) and that repo's open Dependabot alerts — severity, package/ecosystem, CVE/GHSA advisory link, vulnerable range, patched version, last updated.
  - **Unowned**: the same view with the unowned filter on; **Find owners** and **Preview** (ADMIN/VULN) run the owner discovery.
  - **Owner email mappings**: owner, default email (inline edit — ADMIN/VULN), repo count, created by, updated. Add-row form + CSV upload (ADMIN/VULN).
  - **Identity links** (ADMIN): login → verified address with its source; add form, remove, CSV upload (`instance,login,email`).
  - **Notifications**: policy picker (digest, not decreasing, new critical), minimum severity, **allowed recipient domains** (comma separated; blank = no restriction), optional repository id, **Preview** (ADMIN/VULN/SECCHAMPION: owner mails, the oversight content, rejected domains, a warning when the oversight mail is undeliverable), **Send** with a confirm dialog and **Retry failed** (ADMIN/SECCHAMPION only), and the outbox log (status, policy, period, recipient, attempts, sent, actor). The controller enforces the roles; the UI only mirrors them.
  - **Import runs**: the history of every import (scheduler, UI, CLI, MCP): run id, status (Running / Success / Partial / Failed, plus a *rate limited* badge), trigger and actor, start, duration, repositories seen, failed, removed, open alerts, and the expandable error list. While a run is running the list refreshes every few seconds.
- **Admin → GitHub App** (`/admin/github-config`), ADMIN only: connection list (name, instance, App ID, scope, **enabled switch**), create/edit (display name, App ID, private key, API base URL with instance preview, allowed organizations, installation/organization pin, webhook secret, owner discovery flag — secret fields show a mask and send a value only when a new one is typed), delete, and **Test** (installations with granted / missing / optional-missing permissions).

## REST API

| Endpoint | Method | Roles | Purpose |
|---|---|---|---|
| `/api/github-config` | GET / POST | ADMIN | List connections / create one (private key and webhook secret accepted here only, always masked in responses) |
| `/api/github-config/{id}` | GET / PUT / DELETE | ADMIN | One connection; PUT keeps a stored secret when the mask or nothing is sent; blank text fields clear a pin or filter |
| `/api/github-config/{id}/enable`, `/disable` | POST | ADMIN | Toggle one connection; `/activate` is a kept alias of `/enable` (no longer disables the others). `GET /api/github-config/active` was removed |
| `/api/github-config/{id}/test` | POST | ADMIN | Installations with granted / missing permissions |
| `/api/github/repositories` | GET | ADMIN, VULN, SECCHAMPION | Paged repo list incl. four severity counts, alerts status, instance and active exception. Filters: `instance`, `status` (OK, DISABLED, FORBIDDEN, ERROR, UNKNOWN), `unowned=true` (no effective recipients), `minSeverity` (critical, high, medium, low), `q` (alias `search`; full name, owner, owner email), `includeRemoved`; `page`, `size` (max 200), `sort` limited to known columns. Removed repos (no longer listed) are hidden unless `includeRemoved=true` |
| `/api/github/repositories/{id}` | GET | ADMIN, VULN, SECCHAMPION | One repository incl. `recipients` (`[{email, source, confidence}]`), `unowned`, `ownerPropertyInvalid`, `ownerDiscoveredAt` and `bestSuggestion` (the list carries the same fields) |
| `/api/github/repositories/summary` | GET | ADMIN, VULN, SECCHAMPION | Legacy totals `{criticalTotal, highTotal, totalCount}` (removed repos excluded) |
| `/api/github/summary` | GET | ADMIN, VULN, SECCHAMPION | Totals per instance and severity, unowned and not-OK repository counts |
| `/api/github/repositories/{id}/alerts` | GET | ADMIN, VULN, SECCHAMPION | A repository's current open Dependabot alerts (`?severity=critical\|high\|medium\|low`, `firstSeenAt` per alert) |
| `/api/github/repositories/{id}/owner-email` | PUT | ADMIN, VULN | Set/clear the **manual** owner (`{"ownerEmail": "x@y.z"}`, blank/null clears); recipients are recomputed and the change is audited |
| `/api/github/owner-discovery/jobs` | POST | ADMIN, VULN | Resolve owners (`{dryRun?, repositoryIds?, limit?}`), synchronously, bounded by `limit` (default 200, max 1000) or at most 200 ids; **409** while another discovery runs on this instance, **400** without a connection that has owner discovery on |
| `/api/github/repositories/{id}/contacts` | GET | ADMIN, VULN, SECCHAMPION | Candidates best first with source, confidence, evidence, status and `current` |
| `/api/github/repositories/{id}/contacts/{contactId}/confirm`, `/reject` | POST | ADMIN, VULN, SECCHAMPION | Decision; audited (actor, repository, contact, outcome); 404 when the contact belongs to another repository |
| `/api/github/identity-links[/{linkId}]` | GET / POST / DELETE | ADMIN | Links (`?search=` login or e-mail, paged); POST `{instance, login, email}` creates or updates the MANUAL link (domain filter applies) |
| `/api/github/identity-links/import` | POST | ADMIN | `{rows: [{instance, login, email}]}`, at most 1000 rows; invalid rows are reported with their number |
| `/api/github/identity-links/upload-csv` | POST (multipart `csvFile`) | ADMIN | CSV `instance,login,email`, at most 5000 rows and 2 MB; size, `.csv` extension and content type are checked before parsing |
| `/api/github/import` | POST | ADMIN, VULN | Run the import synchronously (kept for older CLIs); goes through the lease, **409** `{error, runningRunId}` while another import runs. Response shape unchanged |
| `/api/github/import/jobs` | POST | ADMIN, VULN | Start the import in the background: **202** `{runId, status}`; **409** `{error, runningRunId}` while the lease is held; **400** without an enabled connection. `?source=cli` records the run as started by the CLI |
| `/api/github/import/runs`, `/api/github/import/runs/{id}` | GET | ADMIN, VULN, SECCHAMPION | Run history, newest first, paged (`page`, `size` max 100; envelope `{content, totalElements, totalPages, size, number}`); one run (404 when unknown) |
| `/api/github/webhooks/deliveries` | GET | ADMIN | Received webhook deliveries, newest first (`page`, `size` max 100); routing facts only, no payload, no secret |
| `/api/github/webhooks/status` | GET | ADMIN | `{webhooksEnabled, maxBodyBytes, queued, connections: [{connectionId, displayName, enabled, endpointPath, secretConfigured, lastDeliveryAt, lastDeliveryStatus}]}`; `?connectionId=` narrows it; `secretConfigured` is a boolean, the secret is never returned |
| `/api/public/github/webhooks/{connectionId}` | POST | public, HMAC | GitHub's delivery endpoint, see Webhooks; **`IS_ANONYMOUS` by explicit decision** |
| `/api/integrations/v1/dependabot-snapshots` | POST | the scanner's assigned service user | Edge collector pages (`dependabot-snapshot-v1`), see Edge collector |
| `/api/integrations/v1/dependabot-collectors` | GET | ADMIN | Registered collectors with last submission and run status |
| `/api/github/repo-alert-exceptions[/{id}]` | GET / POST / DELETE | read: +SECCHAMPION; write: ADMIN, VULN | Alerting exceptions |
| `/api/github/owner-email-mappings[/{id}]` | GET / POST / PUT / DELETE | read: +SECCHAMPION; write: ADMIN, VULN | Owner → default email mappings (the ORG_MAPPING source; they no longer write `ownerEmail`) |
| `/api/github/owner-email-mappings/upload-csv` | POST (multipart) | ADMIN, VULN | Bulk-create mappings from a CSV of `owner,email` rows |
| `/api/github/owner-email-mappings/discover` | POST | ADMIN, VULN | Auto-discover owner emails via the GitHub API (`{"dryRun": bool}`) |
| `/api/github/notifications/preview` | POST | ADMIN, VULN, SECCHAMPION | `{policy, minSeverity?, allowedDomains?, onlyRepositoryId?}`: the exact plan of a send, nothing written; **400** for an unknown policy, `low`, or a malformed domain |
| `/api/github/notifications/send` | POST | ADMIN, SECCHAMPION | Same body plus `{retryFailed?, force?}`: reserves, sends, marks; `retryFailed` resends only the failed mails of the current period |
| `/api/github/notifications` | GET | ADMIN, VULN, SECCHAMPION | The outbox log, newest first (`policy`, `status`, `page`, `size` max 200; envelope `{content, totalElements, page, size}`) |
| `/api/cli/github-repo-alerts/send` | POST | ADMIN | Run the 30-day alert (`{"dryRun": bool, "thresholdDays": int, "force": bool, "onlyEmail": string?, "allowedDomains": [string]?}`); goes through the outbox as `NON_DECREASE` |

Import response (synchronous endpoint): `{reposDiscovered, reposNew, reposUpdated, totalCritical, totalHigh, totalMedium, totalLow, reposRemoved, reposWithAlertsDisabled[], errors[], importedAt, connections: [{connectionId, displayName, instanceHost, installations, reposDiscovered, errors}], rateLimited, reposOk, reposFailed}` (the last three are additive). The import runs over **all enabled connections**; a failing connection or installation is reported in `errors` and does not stop the others. Repos with Dependabot alerts disabled/inaccessible keep their previous counts and are listed — they do not fail the run.

Notification result: `{status: SUCCESS|DRY_RUN|PARTIAL_FAILURE|FAILURE, policy, dryRun, sendId, period, minSeverity, reposSelected, ownerMails, oversightMails, sent, failed, alreadySent, skippedFailed, retried, oversightUndeliverable, oversightRecipients[], unownedRepos[], rejectedByDomain[], exceptedRepos[], oversight: {section: [lines]}, mails: [{kind, recipient, subject, repositories[], status}]}`. The alert response gains `alreadySent` (additive).

Discovery job response: `{status: SUCCESS|PARTIAL|FAILURE|DRY_RUN, dryRun, reposEvaluated, reposResolved, reposFailed, reposUnowned, contactsWritten, rateLimited, staleSuggestionsDeleted, outcomes: [{repositoryId, repository, status, contacts[], recipients[], unowned, propertyInvalid, missingPermission[], error?}] (first 200), errors[]}`.

Alert response: `{status: SUCCESS|DRY_RUN|PARTIAL_FAILURE|FAILURE, thresholdDays, reposEvaluated, reposAlerted, reposExcepted[], reposSkippedInsufficientHistory[], unmappedRepos[], emailsSent, emailsFailed, recipients[], failedRecipients[], alertedRepos[]}`.

Discovery response: `{status: SUCCESS|DRY_RUN|PARTIAL_FAILURE|FAILURE, ownersEvaluated, ownersDiscovered, discoveredMappings: [{owner, email, repoCount}], ownersSkippedNoPublicEmail[], errors[]}`.

## CLI

See `docs/CLI.md` for the full option tables.

```bash
# Import repos + alert counts (backend does the GitHub calls; waits for the run, exit 1 for PARTIAL/FAILURE):
./scripts/secman import-github-repos
./scripts/secman import-github-repos --no-wait          # only start it, print the run id
./scripts/secman import-github-repos --timeout 2h

# Resolve owners (preview first), review candidates, manage identity links:
./scripts/secman github-owner-discovery --dry-run
./scripts/secman github-owner-discovery --repo acme/payments
./scripts/secman github-repo-contacts --repo acme/payments
./scripts/secman github-repo-contacts --repo acme/payments confirm --contact 17
./scripts/secman manage-github-identities add --login jdoe --email jane.doe@corp.example
./scripts/secman manage-github-identities import --file links.csv   # instance,login,email

# Import history:
./scripts/secman github-import-runs
./scripts/secman github-import-runs --id 42 --verbose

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

# The manual notification command: preview first (nothing written), then send. Roles: preview ADMIN/VULN/SECCHAMPION, send ADMIN/SECCHAMPION.
./scripts/secman notify-github-repo-owners --policy digest --dry-run --allowed-domains corp.example
./scripts/secman notify-github-repo-owners --policy digest --allowed-domains corp.example
./scripts/secman notify-github-repo-owners --policy new-critical --allowed-domains corp.example,other.example
./scripts/secman notify-github-repo-owners --policy non-decrease --repo acme/payments --force
./scripts/secman notify-github-repo-owners --policy digest --retry-failed
./scripts/secman notify-github-repo-owners --policy digest --min-severity medium --format json

# Restrict the 30-day alert to your domains, and manage alert exceptions:
./scripts/secman alert-github-repo-owners --allowed-domains corp.example
./scripts/secman github-exceptions add --repo acme/legacy --reason "retired in Q2" --until 2027-06-30T00:00:00Z
./scripts/secman github-exceptions list
./scripts/secman github-exceptions remove --id 3

# Manage owner -> default email mappings:
./scripts/secman manage-github-owner-mappings add --owner acme-corp --email security@acme-corp.example.com
./scripts/secman manage-github-owner-mappings list
./scripts/secman manage-github-owner-mappings remove --owner acme-corp
./scripts/secman manage-github-owner-mappings import --file mappings.csv

# Auto-discover owner emails via the GitHub API (preview, then run):
./scripts/secman manage-github-owner-mappings discover --dry-run
./scripts/secman manage-github-owner-mappings discover
```

Runnable walk-throughs of the import, the notification policies, owner resolution and every MCP tool are in `scripts/examples/github-dependabot/` (see its README).

All commands authenticate with `SECMAN_ADMIN_NAME` / `SECMAN_ADMIN_PASS` against `SECMAN_HOST` (ADMIN required; import also accepts VULN via the REST endpoint). Exit codes: 0 success, 1 failure/partial failure (for `notify-github-repo-owners` also an oversight mail nobody can receive), 2 usage error.

## MCP tools

See `docs/MCP.md`. All require **User Delegation** (`X-MCP-User-Email`).

- `import_github_repos` — `{wait?: boolean, timeoutSeconds?: number}` (default no wait; timeout 1-900 s, default 300). **Asynchronous**: starts a background run and returns it (`{runId, run, timedOut, message}`); with `wait: true` it polls until the run ends or the timeout passes (`timedOut: true` and the run still `RUNNING`; read it later with `get_github_import_run`). Delegated user must be ADMIN or VULN; API key needs `VULNERABILITIES_READ` **or** `INTEGRATIONS_WRITE` (either is accepted for one release; `INTEGRATIONS_WRITE` becomes the only one afterwards). Errors: `NO_GITHUB_CONFIG` when no enabled connection exists, `IMPORT_RUNNING` (with `details.runningRunId`) while another import holds the lease.
- **Webhooks** (delegated user ADMIN; API key `INTEGRATIONS_READ`): `list_github_webhook_deliveries {page?, size?}` and `get_github_webhook_status {connectionId?}` (whether webhooks are enabled, the queue length, per connection the endpoint path, whether a secret is configured as a boolean, last delivery time and status). Neither returns a secret or a payload; setting the secret stays UI/REST only.
- **Import runs** (delegated user ADMIN, VULN or SECCHAMPION; API key `VULNERABILITIES_READ`): `get_github_import_run {runId?}` (the latest run when omitted), `list_github_import_runs {page?, size?}` (newest first, size max 100).
- **Connections** (delegated user must be ADMIN, like the REST controller): `list_github_connections`, `get_github_connection {id}`, `test_github_connection {id}` (API key `INTEGRATIONS_READ`); `update_github_connection {id, displayName?, apiBaseUrl?, allowedOrganizations?, installationId?, organization?, ownerDiscoveryEnabled?}`, `delete_github_connection {id, confirm: true}`, `set_github_connection_enabled {id, enabled}` (API key `INTEGRATIONS_WRITE`). **Secrets stay out of MCP by decision**: no tool creates a connection or accepts a private key or webhook secret (a key sent through an AI client would pass through its context and logs); `update_github_connection` rejects `privateKey*`, `webhookSecret` and any unknown argument, and no tool returns a key or secret (`privateKeyConfigured` / `webhookSecretConfigured` booleans only). Creating a connection and rotating secrets is UI/REST only.
- **Repositories** (delegated user ADMIN, VULN or SECCHAMPION; API key `VULNERABILITIES_READ`): `list_github_repositories {instance?, status?, unowned?, minSeverity?, q?, includeRemoved?, page?, size?}`, `get_github_repository {id}`, `list_github_repo_alerts {repositoryId, severity?}`, `get_github_summary`.
- **Owner resolution** (delegated roles as the REST endpoints; reads API key `VULNERABILITIES_READ`, writes `INTEGRATIONS_WRITE`): `run_github_owner_discovery {dryRun?, repositoryIds?, limit?}` (ADMIN, VULN), `list_github_repo_contacts {repositoryId}`, `confirm_github_repo_contact {repositoryId, contactId}`, `reject_github_repo_contact {repositoryId, contactId}` (ADMIN, VULN, SECCHAMPION), `set_github_repo_owner_email {repositoryId, ownerEmail|null}` (ADMIN, VULN), `list_github_identity_links {search?, page?, size?}`, `create_github_identity_link {instance, login, email}`, `delete_github_identity_link {id}`, `import_github_identity_links {rows: [{instance, login, email}]}` (at most 1000; ADMIN).
- **Notifications** (delegated roles as the REST endpoints): `preview_github_repo_notifications {policy, minSeverity?, allowedDomains?, onlyRepositoryId?}` and `list_github_repo_notifications {policy?, status?, page?, size?}` (ADMIN, VULN, SECCHAMPION; API key `VULNERABILITIES_READ`); `send_github_repo_notifications {policy, minSeverity?, allowedDomains?, onlyRepositoryId?, retryFailed?, force?, confirm: true}` (ADMIN, SECCHAMPION; API key `NOTIFICATIONS_SEND`; **`confirm: true` is required**, otherwise `CONFIRMATION_REQUIRED`). Alert exceptions: `list_github_repo_alert_exceptions {repositoryId?, page?, size?}` (ADMIN, VULN, SECCHAMPION; `VULNERABILITIES_READ`), `create_github_repo_alert_exception {repositoryId, reason, expirationDate?}` and `delete_github_repo_alert_exception {id}` (ADMIN, VULN; `INTEGRATIONS_WRITE`).
- `send_github_repo_alerts` — `{dryRun?: boolean, thresholdDays?: number, force?: boolean, onlyEmail?: string, allowedDomains?: string[]}` (defaults false / 30 / false / all owners / no restriction). Delegated user must be ADMIN; API key needs `NOTIFICATIONS_SEND`.
- `list_github_owner_email_mappings` — no arguments. Delegated user must be ADMIN, VULN, or SECCHAMPION; API key needs `VULNERABILITIES_READ`.
- `create_github_owner_email_mapping` — `{owner: string, email: string}`. Delegated user must be ADMIN or VULN; API key needs `VULNERABILITIES_READ`. Does not change repositories; the owner discovery uses the mapping.
- `delete_github_owner_email_mapping` — `{id: number}`. Delegated user must be ADMIN or VULN; API key needs `VULNERABILITIES_READ`.
- `update_github_owner_email_mapping` — `{id, email}`; `import_github_owner_email_mappings` — `{rows: [{owner, email}]}`, 1 to 1000 rows, owners that already have a mapping are skipped and invalid rows are reported by number. Delegated user must be ADMIN or VULN; API key needs `INTEGRATIONS_WRITE`.
- **Collector** (delegated user ADMIN): `list_github_collectors` (API key `INTEGRATIONS_READ`), `submit_github_dependabot_snapshot` (the scanner's assigned service user, API key `INTEGRATIONS_WRITE`; see Edge collector).
- `discover_github_owner_email_mappings` — `{dryRun?: boolean}` (default false). Delegated user must be ADMIN or VULN; API key needs `VULNERABILITIES_READ`. Errors: `NO_GITHUB_CONFIG` when no active configuration exists.

### MCP parity

Every REST endpoint of the feature has a tool, with the same roles, except two approved exceptions: **creating a connection or setting a private key or webhook secret** (a secret sent through an AI client would pass through its context and logs) and **the public webhook receiver** (GitHub calls it, not a user). Each tool needs User Delegation, an entry in both `McpToolPermissions.LISTING` and `.CALLING` and a role guard in `execute()`; `GithubOwnerEmailMappingWriteToolsTest` fails when a GitHub tool is missing from one table or the two disagree.

| REST endpoint | MCP tool | Roles (delegated user) · API-key permission |
|---|---|---|
| `GET /api/github-config`, `GET .../{id}` | `list_github_connections`, `get_github_connection` | ADMIN · `INTEGRATIONS_READ` |
| `POST /api/github-config` | none (exception: secrets) | |
| `PUT /api/github-config/{id}` | `update_github_connection` (no key, no secret) | ADMIN · `INTEGRATIONS_WRITE` |
| `DELETE /api/github-config/{id}` | `delete_github_connection` (`confirm: true`) | ADMIN · `INTEGRATIONS_WRITE` |
| `POST .../{id}/enable`, `/disable`, `/activate` | `set_github_connection_enabled` | ADMIN · `INTEGRATIONS_WRITE` |
| `POST .../{id}/test` | `test_github_connection` | ADMIN · `INTEGRATIONS_READ` |
| `POST /api/github/import`, `/import/jobs` | `import_github_repos` | ADMIN, VULN · `VULNERABILITIES_READ` or `INTEGRATIONS_WRITE` |
| `GET /api/github/import/runs`, `.../{id}` | `list_github_import_runs`, `get_github_import_run` | ADMIN, VULN, SECCHAMPION · `VULNERABILITIES_READ` |
| `GET /api/github/repositories`, `.../{id}` | `list_github_repositories`, `get_github_repository` | ADMIN, VULN, SECCHAMPION · `VULNERABILITIES_READ` |
| `GET /api/github/summary`, `/repositories/summary` | `get_github_summary` (the legacy totals are a subset of it) | ADMIN, VULN, SECCHAMPION · `VULNERABILITIES_READ` |
| `GET /api/github/repositories/{id}/alerts` | `list_github_repo_alerts` | ADMIN, VULN, SECCHAMPION · `VULNERABILITIES_READ` |
| `PUT /api/github/repositories/{id}/owner-email` | `set_github_repo_owner_email` | ADMIN, VULN · `INTEGRATIONS_WRITE` |
| `POST /api/github/owner-discovery/jobs` | `run_github_owner_discovery` | ADMIN, VULN · `INTEGRATIONS_WRITE` |
| `GET .../repositories/{id}/contacts` | `list_github_repo_contacts` | ADMIN, VULN, SECCHAMPION · `VULNERABILITIES_READ` |
| `POST .../contacts/{cid}/confirm`, `/reject` | `confirm_github_repo_contact`, `reject_github_repo_contact` | ADMIN, VULN, SECCHAMPION · `INTEGRATIONS_WRITE` |
| `GET /api/github/identity-links` | `list_github_identity_links` | ADMIN · `VULNERABILITIES_READ` |
| `POST /api/github/identity-links`, `DELETE .../{id}` | `create_github_identity_link`, `delete_github_identity_link` | ADMIN · `INTEGRATIONS_WRITE` |
| `POST .../identity-links/import`, `/upload-csv` | `import_github_identity_links` (rows; a file upload has no MCP form) | ADMIN · `INTEGRATIONS_WRITE` |
| `GET/POST/DELETE /api/github/repo-alert-exceptions` | `list_/create_/delete_github_repo_alert_exception` | read ADMIN, VULN, SECCHAMPION (`VULNERABILITIES_READ`); write ADMIN, VULN (`INTEGRATIONS_WRITE`) |
| `GET/POST/DELETE /api/github/owner-email-mappings` | `list_/create_/delete_github_owner_email_mapping` | read +SECCHAMPION; write ADMIN, VULN · `VULNERABILITIES_READ` |
| `PUT .../owner-email-mappings/{id}` | `update_github_owner_email_mapping` | ADMIN, VULN · `INTEGRATIONS_WRITE` |
| `POST .../owner-email-mappings/upload-csv` | `import_github_owner_email_mappings` (rows) | ADMIN, VULN · `INTEGRATIONS_WRITE` |
| `POST .../owner-email-mappings/discover` | `discover_github_owner_email_mappings` | ADMIN, VULN · `VULNERABILITIES_READ` |
| `POST /api/github/notifications/preview` | `preview_github_repo_notifications` | ADMIN, VULN, SECCHAMPION · `VULNERABILITIES_READ` |
| `POST /api/github/notifications/send` | `send_github_repo_notifications` (`confirm: true`) | ADMIN, SECCHAMPION · `NOTIFICATIONS_SEND` |
| `GET /api/github/notifications` | `list_github_repo_notifications` | ADMIN, VULN, SECCHAMPION · `VULNERABILITIES_READ` |
| `POST /api/cli/github-repo-alerts/send` | `send_github_repo_alerts` | ADMIN · `NOTIFICATIONS_SEND` |
| `GET /api/github/webhooks/deliveries`, `/status` | `list_github_webhook_deliveries`, `get_github_webhook_status` | ADMIN · `INTEGRATIONS_READ` |
| `POST /api/public/github/webhooks/{connectionId}` | none (exception: GitHub's own call, HMAC-protected) | |
| `POST /api/integrations/v1/dependabot-snapshots` | `submit_github_dependabot_snapshot` | the scanner's service user (ADMIN) · `INTEGRATIONS_WRITE` |
| `GET /api/integrations/v1/dependabot-collectors` | `list_github_collectors` | ADMIN · `INTEGRATIONS_READ` |

Tools that write under `VULNERABILITIES_READ` (`create_/delete_/discover_github_owner_email_mapping*`) are the remaining ones to move to `INTEGRATIONS_WRITE`; the announcement and the one-release window are described in `docs/MCP.md`.

## Email

Templates in `src/backendng/src/main/resources/email-templates/`: `github-repo-alert.{html,txt}` (NON_DECREASE: one email per recipient, a table of their non-decreasing repos with current vs baseline counts and the baseline date) and `github-repo-digest`, `github-repo-new-critical`, `github-repo-oversight` (`.html`, `.txt`; see "Manual notifications"). Every value is escaped; only `https` links are rendered.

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

## Webhooks

GitHub can tell SecMan when a Dependabot alert, a repository or an installation changes, so a repository is
refreshed within seconds instead of at the next scheduled import. Webhooks only **speed up** the import: nightly
imports stay the source of truth, and nothing breaks if a delivery is lost.

**Off by default.** The endpoint answers `404` until `SECMAN_GITHUB_WEBHOOKS_ENABLED=true` (`secman.github.webhooks.enabled`).

### Setup

GitHub side (per GitHub App, repeat per connection/instance):

1. App settings, **General**, *Webhook*: tick **Active**.
2. **Webhook URL**: `https://<secman host>/api/public/github/webhooks/<connection id>`. The URL with the right id is shown on the connection card (Admin, GitHub App) and in GitHub, Webhook deliveries. GHES and GHE.com need a SecMan URL reachable from the GitHub instance.
3. **Content type**: `application/json` (not form-encoded).
4. **Secret**: a long random value (for example `openssl rand -hex 32`). Enter the same value on the SecMan connection (SecMan side, step 2).
5. App settings, **Permissions & events**, *Subscribe to events*: **Dependabot alerts**, **Repository**, **Installation repositories** and, for owner discovery, **Custom property**. Subscribing to more is harmless: other events are stored as `IGNORED`. The App needs the permissions of the import (Dependabot alerts: read, Metadata: read).

SecMan side:

1. Set `SECMAN_GITHUB_WEBHOOKS_ENABLED=true` and restart. Optional: `SECMAN_GITHUB_WEBHOOKS_MAX_BODY_BYTES` (default 1 MiB, bounded 1 KiB to 8 MiB).
2. Admin, GitHub App: edit the connection and enter the same **Webhook secret**. It is encrypted at rest, masked in every response and never offered over MCP; a connection without a secret refuses every delivery.
3. Check with `scripts/examples/github-dependabot/webhook-test.sh <URL>` (signs a sample with `GITHUB_WEBHOOK_SECRET`; `--dry-run` shows the command with the signature redacted), then in GitHub: App, *Advanced*, *Recent Deliveries*, **Redeliver**. GitHub's `ping` is answered `200` and stored as `IGNORED`.

### How a delivery is handled

`POST /api/public/github/webhooks/{connectionId}` is **`IS_ANONYMOUS` by explicit decision** (A01): GitHub cannot present a SecMan session, cookie or API key, so the HMAC-SHA256 signature over the exact body bytes with the connection's secret is the only control. The checks run in this order and nothing is parsed or stored before the signature is verified:

| Input | Answer |
|---|---|
| webhooks switched off | `404` (also from the request filter, before the body is read) |
| no `Content-Length` (chunked) | `411` |
| body over `max-body-bytes` (declared or received) | `413` `{"error":"Payload too large"}` |
| unknown or disabled connection, connection without secret, missing or malformed `X-Hub-Signature-256` (must be `sha256=` plus 64 hex digits), signature mismatch | `401` `{"error":"Unauthorized"}`, one generic body for every cause, nothing stored |
| authentic, missing or malformed `X-GitHub-Delivery` / `X-GitHub-Event`, or a payload that is not a JSON object | `400` |
| authentic, delivery id seen before (GitHub's Redeliver reuses the id) | `200` `{"status":"duplicate"}`, nothing queued |
| authentic, unsupported event or action, or the ids needed are missing | `200` `{"status":"ignored"}`, stored as `IGNORED` |
| authentic, supported, queue already holds `max-queued` (1000) deliveries | `503` with `Retry-After: 60`, nothing stored (GitHub can redeliver) |
| authentic and supported | `202` `{"status":"queued"}` |

The body is bound as raw bytes (`byte[]`), never as JSON, so the signature covers exactly what GitHub sent; the digests are compared with `MessageDigest.isEqual`. No CSRF protection applies (there is no ambient credential for a cross-site request to use, and a browser cannot produce the signature). `GithubWebhookRequestFilter` runs inside the security-headers filter, so every answer carries the security headers. Logs name delivery id, event, connection id and outcome only, never the body or the signature; client-supplied header values are reduced to `[A-Za-z0-9_.-]` before they are logged.

Supported events: `dependabot_alert` (created, reopened, fixed, dismissed, auto_dismissed, auto_reopened, reintroduced), `repository` (archived, unarchived, renamed, transferred, deleted), `installation_repositories` (added, removed), `custom_property_values`.

### The worker

Only routing facts are kept (event, action, repository id, installation id, up to 50 repository ids for installation events). The payload is **never trusted for counts, names or owners**: the worker reads GitHub itself. Every instance runs `GithubWebhookDrainScheduler` every `drain-interval` (10 s); a guarded `UPDATE` claims each `QUEUED` row for exactly one instance (`PROCESSING`; rows stuck for 15 minutes after a restart are queued again). Per delivery, with HTTP outside any transaction:

| Routing | Worker action |
|---|---|
| `dependabot_alert`, `repository` | installation token, `GET /repositories/{id}`, per-repository alert read, then the import's `persistRepo` (the per-repository row lock). If GitHub answers `404` the repository is marked **removed** (`removed_at`), that one only |
| `installation_repositories` | re-lists the installation; named repositories that are listed are refreshed, named repositories that are not listed are marked removed; other repositories are untouched. More than 50 named ids are left to the next import |
| `custom_property_values` | clears `owner_discovered_at` of that repository so the next owner discovery resolves it again; no GitHub read |

Several deliveries for one repository in a pass refresh it once. A delivery of a disabled connection, or of an installation the connection does not import (installation pin, allowed organizations), ends `IGNORED`, so a webhook cannot widen what the import reads. A GitHub error or rate limit ends the delivery `FAILED` with a short code; the next scheduled import repairs it. The worker does **not** take the import lease: single-repository writes already serialise on the repository row lock and each writes a fresher read than the one it replaces, so it is allowed while a full run holds the lease. Deliveries older than `retention-days` (7) are deleted by the drain.

### Troubleshooting

| Symptom | Cause |
|---|---|
| GitHub shows `401` | the secret in the GitHub App differs from the connection's, the connection id in the URL is wrong or disabled, or the connection has no secret; content type must be `application/json` and a proxy must not alter the body |
| GitHub shows `413` | body over `max-body-bytes` (raise `SECMAN_GITHUB_WEBHOOKS_MAX_BODY_BYTES`) |
| GitHub shows `404` | `SECMAN_GITHUB_WEBHOOKS_ENABLED` is not `true`, or the URL path is wrong |
| GitHub shows `411` | a proxy forwards the request chunked; make it send `Content-Length` |
| `503` | `max-queued` deliveries are waiting; check that the worker runs (Webhook deliveries tab) |
| deliveries stay `QUEUED` | webhooks off, or no backend instance runs the scheduler; look for `GitHub webhook drain` in the log |
| `FAILED` "GitHub read failed (HTTP 4xx)" | the App lost the installation or a permission; use **Test connection** |

## Edge collector

For a GitHub instance SecMan cannot reach, `secman-dependabot collect --submit` (secman_source) reads GitHub where it can and posts
the result to `POST /api/integrations/v1/dependabot-snapshots`. Register a scanner of kind **Dependabot collector** on the Integrations
page (bound to one instance, assigned to a service user); the GitHub page's **Collectors** tab (ADMIN) lists each collector with its
last submission and run status. Repositories it writes carry `source=COLLECTOR`, appear in the inventory and the Unowned view like
imported ones, and the owner mails are still sent only by the manual command. A complete run removes what the collector no longer
reports, never repositories written by the App import. Run history shows the runs with trigger `COLLECTOR`. Details, limits and
removal rules: `docs/INTEGRATION_RESULTS.md` (Dependabot edge collector). MCP: `submit_github_dependabot_snapshot`, `list_github_collectors`.

## Scheduling, lease and runs

**Scheduler (opt-in).** `GithubDependabotImportScheduler` imports all enabled connections on `secman.github.import.cron` (default `0 40 5 * * ?`, daily 05:40 server time). It does nothing unless `secman.github.import.enabled=true` (env `SECMAN_GITHUB_IMPORT_ENABLED`), never throws out of the scheduled method and logs the outcome. With several backend instances every one fires; the lease lets exactly one run and the others log "skipped". Without an enabled connection it skips quietly and records nothing.

**Lease.** `github_import_lease` has one row. A run takes it with a single conditional `UPDATE ... WHERE name='github-import' AND (locked_until IS NULL OR locked_until < now)`, so two instances (or a scheduled and a manual trigger) cannot both win. The holder renews it after every repository and installation (throttled to once a minute) and releases it in a `finally`. If the process dies, the lease expires after `secman.github.import.lease-ttl` (default `2h`); the next run then marks the orphaned `RUNNING` row `FAILURE` ("abandoned"). If a holder finds its lease gone while running, it stops and the run ends with an error.

**Runs.** Every trigger (scheduler, UI, CLI, MCP, the synchronous endpoint) writes a `github_import_run` row: `RUNNING` while it works, then `SUCCESS` (nothing failed), `PARTIAL` (some repository failed, some error was reported, or the rate-limit reserve stopped an installation) or `FAILURE` (an exception, or errors and nothing discovered). A trigger that finds the lease held writes no row and gets 409 with the running run id. The run row is written in short repository calls; no GitHub call happens inside a database transaction.

**Rate-limit reserve.** After each repository the importer reads the `x-ratelimit-remaining` of the latest answer (the installation token's budget; reset per installation). Below `secman.github.import.rate-limit-reserve` (default `500`) it stops that installation, lists the repositories not processed in `errors`, sets `rate_limited` and the run ends `PARTIAL`; other installations continue with their own budget. Such an installation is never used to mark repositories removed. ETag / `If-None-Match` on the repository listing is **deferred**: the listing is a small share of the calls compared with one alert stream per organisation.

**Hook for later phases.** After a `SUCCESS` or `PARTIAL` run the coordinator calls `GithubPostImportHook.afterImport(run)` (default: a no-op bean). A failing hook is logged and never changes the run's status.

**Cron fallback.** Without the in-backend scheduler the CLI still works from cron (it waits for the run; exit 1 for PARTIAL/FAILURE):

```cron
15 6 * * *  pass-cli run --env-file secman.env -- /path/to/scripts/secman import-github-repos
30 7 * * 1  pass-cli run --env-file secman.env -- /path/to/scripts/secman alert-github-repo-owners
```

Do not run both the scheduler and a cron entry for the same time: the second one only gets 409 and exits 1.

**Runbook.**

| Symptom | Check |
|---|---|
| Run `PARTIAL`, `rate_limited` | another consumer shares the App's API budget; move the cron or lower `rate-limit-reserve`; the next run continues from scratch (the import is idempotent) |
| `409 {runningRunId}` | an import is running; `github-import-runs --id <run>`; if it is a run that never ends, the lease frees itself after the TTL |
| Run stuck `RUNNING` after a restart | the next run marks it `FAILURE` when it takes over the lease; before that, wait for the TTL |
| Nothing at 05:40 | `SECMAN_GITHUB_IMPORT_ENABLED` is not `true`, no connection is enabled (log "skipped"), or another instance holds the lease |
| Run `FAILURE`, no repositories | read the run's `errors`: host not allowed, App credentials rejected, or no installation matches the connection's filters |
| Owner mail missing | run the preview: the repository may be excepted, unreadable, below `--min-severity`, unowned, or its recipients rejected by `--allowed-domains` (listed under "rejected by the domain filter"); the Notifications log shows `FAILED` (then `--retry-failed`) and a resend in the same period reports `alreadySent` |
| Oversight undeliverable (exit 1) | no enabled ADMIN or SECCHAMPION user has an address inside `--allowed-domains` (and the server ceiling) |

**Runbook step 8 (first notification).** After the Unowned tab is reviewed (confirm candidates, add identity links): `./scripts/secman notify-github-repo-owners --policy digest --dry-run --allowed-domains corp.example`, read the owner mails and the oversight content, then send without `--dry-run`. Repeat per policy. The command never runs by itself; schedule it from cron only if you want a regular digest (for example weekly), and use `--dry-run` in a second cron entry to be told what it would do.

Multi-tenant connections, all-severity counts, owner resolution, manual notifications, webhooks, the edge collector and the standalone source scanner are all implemented. The plan and the two design documents record the reasoning and remain useful background: [`GITHUB_DEPENDABOT_OWNER_NOTIFICATION_PLAN.md`](GITHUB_DEPENDABOT_OWNER_NOTIFICATION_PLAN.md), [`GITHUB_DEPENDABOT_OWNER_NOTIFICATION_DESIGN.md`](GITHUB_DEPENDABOT_OWNER_NOTIFICATION_DESIGN.md), [`GITHUB_DEPENDABOT_SECMAN_SOURCE_DESIGN.md`](GITHUB_DEPENDABOT_SECMAN_SOURCE_DESIGN.md).

## Security notes

- **Outbound URLs (A10).** Every GitHub request goes to the connection's API base URL, which must be https on the default port, in `SECMAN_GITHUB_ALLOWED_API_HOSTS`, and public unless also in `SECMAN_GITHUB_PRIVATE_API_HOSTS`. The check runs on create, update, test, import and discovery. `Link` pagination and evidence URLs must stay on the API origin; owner and repository names are validated and encoded before they enter a path.
- **Secrets.** The App private key and the webhook secret are encrypted at rest (`EncryptedStringConverter`), masked as `***HIDDEN***` in every response and never accepted or returned over MCP. Logs never carry a token, key, secret, payload, signature or recipient address (recipient domains only).
- **The one public endpoint.** `POST /api/public/github/webhooks/{connectionId}` is `IS_ANONYMOUS` by explicit decision; the HMAC-SHA256 signature over the raw body, the size limit and the off-by-default switch are its controls (see Webhooks). Nothing from a payload is trusted for counts, owners or names.
- **Mail.** Recipients come from verified evidence only (a login becomes an address through an identity link; a commit's e-mail field alone is never used). The domain filter is applied server-side, intersected with the operator ceiling. Sending needs ADMIN or SECCHAMPION, `confirm: true` over MCP, and every send is idempotent through the outbox. Templates escape every value and render only `https` links.
- **Authorization.** Every endpoint carries `@Secured` with the roles in the REST table; every MCP tool needs delegation, the same role check and both permission-table entries. The UI mirrors the roles; the controller is the boundary.
- **Privacy.** Candidate owners and identity links are personal data: retention and deletion are in the "What is stored and for how long" paragraph and `docs/DATAPRIVACY.md`.

## Troubleshooting

| Symptom | Where to look |
|---|---|
| Connection test fails with "API base URL rejected" | the host is not in `SECMAN_GITHUB_ALLOWED_API_HOSTS`, the URL has a port, query or credentials, or it resolves privately without being in `SECMAN_GITHUB_PRIVATE_API_HOSTS` |
| Connection test fails on TLS | a GHES appliance with a company CA: add the CA to the backend JVM trust store (`javax.net.ssl.trustStore`) |
| Run `PARTIAL` with `rate_limited` | the App's hourly budget is shared with another consumer; see the runbook below |
| Repository `FORBIDDEN` or `DISABLED` | the [statuses table](#statuses-at-a-glance) |
| Repository unowned | the Unowned tab, `github-repo-contacts`, an identity link, an owner mapping or the `owner-email` custom property ([How the owner is found](#how-the-owner-is-found)) |
| Owner mail missing, exit 1, or `alreadySent` | the Notifications preview and the outbox log; the runbook below |
| Webhook answers 401, 404, 411, 413 or 503 | the webhook troubleshooting table |
| A collector shows no submission | the Collectors tab and `docs/INTEGRATION_RESULTS.md` (Dependabot edge collector) |
| `mcp.sh` or an MCP client gets a permission error | the tool's API-key permission in the parity table; the key also needs delegation |

The import runbook (stuck runs, lease, missing 05:40 run) is under [Scheduling, lease and runs](#scheduling-lease-and-runs); the webhook table is under [Webhooks](#troubleshooting); the checker's own troubleshooting is in `extensions/secman_source/docs/dependabot.md`.

## Testing

| Tier | What | Run |
|---|---|---|
| Unit and contract | owner rules, response classification, link and name safety (`GithubOwnerResolutionVectorsTest`, `GithubContractVectorsTest`), notification policies, outbox, webhook signature and worker, collector validation, MCP guards and permission tables (`McpToolPermissionsTest`, `GithubOwnerEmailMappingWriteToolsTest`), CLI commands | `./scripts/runbackendtests.sh --tests "*Github*"`, `./gradlew :cli:test` |
| Contract gate | the shared fixtures and the three mail templates are byte-identical in secman_source, and its parity tests pass | `./scripts/check-integration-contract.sh --run` (skill `/integration-contract-test`) |
| Frontend | tab logic in `utils/github*.ts` | `cd src/frontend && npm test && npm run build` |
| E2E (isolated runner) | full flow against a fake GitHub into the SMTP sink: `test-e2e-github-dependabot.sh`; every MCP tool as an allowed and a forbidden user: `test-e2e-mcp-github-dependabot.sh`; the webhook receiver: `test-e2e-github-webhooks.sh`; the collector endpoint: `test-e2e-github-collector.sh` | skill `/github-dependabot-e2e` |
| Examples | `scripts/examples/github-dependabot/` (see its README); `webhook-test.sh` signs a sample delivery | run by hand |

**The fake GitHub.** `scripts/test/github-api-stub.py` is a stdlib HTTPS stub of the endpoints SecMan reads (installations, access tokens, installation repositories, organization and repository alerts with `Link` paging, properties, CODEOWNERS, collaborators, teams, commits, SCIM) with scenario switches (`rate-limit`, `disabled`, `forbidden`, `foreign-link`); it accepts any bearer token and never logs one. The two flow drivers need a one-time `--prepare` that generates a throwaway certificate and a copy of the JDK trust store plus that certificate; the runner command then carries `SECMAN_GITHUB_ALLOWED_API_HOSTS=localhost`, `SECMAN_GITHUB_PRIVATE_API_HOSTS=localhost` and `JAVA_TOOL_OPTIONS` with the trust store. The production host policy is not relaxed. It does require the stub to listen on port 443 (the policy refuses other ports), so the user running the test must be allowed to bind it (root, `net.ipv4.ip_unprivileged_port_start=443` on Linux, or macOS). The scripts and the stub were written without access to `pass-cli` or MariaDB and are syntax-checked only until the first run in the isolated runner.

## Files

- Entities: `src/backendng/.../domain/GithubAppConfig.kt` (`apiBaseUrl`, `effectiveApiBaseUrl()`, masking), `GithubRepository.kt` (+ `AlertsStatus`), `GithubRepoFindingSnapshot.kt`, `GithubRepoAlertException.kt`, `GithubRepoDependabotAlert.kt`, `GithubOwnerEmailMapping.kt`, `GithubRepoContact.kt`, `GithubIdentityLink.kt` (+ Flyway `V238__github_repos.sql`, `V239__github_repo_dependabot_alerts.sql`, `V240__github_owner_email_mapping.sql`, `V241__github_app_config_api_base_url.sql`, `V321__github_multi_connection.sql`, `V322__github_import_runs.sql`, `V323__github_repo_contacts.sql`, `V324__github_repo_notifications.sql`), `GithubRepoNotification.kt`, `GithubImportRun.kt`, `GithubImportLease.kt`
- Services: `GithubAppClientService.kt` (App JWT via `util/PemUtils.kt`, installation enumeration and tokens per connection+installation, repo/alert queries, organisation alert stream, `fetchPublicEmail`, per-config `apiBaseUrl`), `GithubApiSafety.kt` (response classifier, link/name safety, `GithubInstances`, `GithubPermissions`, API host policy), `GithubConnectionService.kt` (connection rules shared by REST and MCP), `GithubRepoImportService.kt`, `GithubImportCoordinator.kt` (lease, run row, status), `GithubImportLeaseService.kt`, `GithubImportProgress.kt`, `GithubPostImportHook.kt`, `GithubRepositoryQueryService.kt` (filters, paging, summary shared by REST and MCP), `GithubRepoAlertService.kt` (NON_DECREASE rule and mail), `GithubNotificationService.kt` (preview, send, retry, log), `GithubNotificationPlanner.kt` (selection, recipients, oversight), `GithubNotificationOutbox.kt` (reserve, send, mark), `GithubNotificationMailBuilder.kt` (the three templates), `GithubNotificationModels.kt`, `GithubNotifySettings.kt`, `GithubRepoAlertExceptionService.kt`, `GithubOwnerEmailMappingService.kt`, `GithubOwnerEmailDiscoveryService.kt`, `CSVGithubOwnerEmailMappingParser.kt`; owner resolution: `GithubOwnerResolver.kt` (pure rules of the contract), `GithubOwnerModel.kt`, `GithubOwnerEmails.kt` (addresses, CODEOWNERS parser), `GithubEvidenceClient.kt` and `GithubOwnerEvidenceCollector.kt` (the GitHub reads), `GithubOwnerDiscoveryService.kt` (+ opt-in `GithubOwnerDiscoveryHook`), `GithubOwnerDiscoveryStore.kt` (batch transactions), `GithubOwnerDiscoverySettings.kt`, `GithubRepoRecipientService.kt`, `GithubRepoContactService.kt`, `GithubIdentityLinkService.kt` (also captures GitHub sign-ins from `OAuthService`), `CSVGithubIdentityLinkParser.kt`
- Scheduler: `scheduler/GithubDependabotImportScheduler.kt`
- Controllers: `GithubConfigController.kt`, `GithubImportController.kt` (import triggers and run history), `GithubRepositoryController.kt` (also owns `/owner-email-mappings`, incl. `/discover`), `GithubOwnerDiscoveryController.kt` (discovery job, contacts, identity links), `GithubNotificationController.kt` (preview, send, log), `CliController.kt` (`/github-repo-alerts/send`)
- MCP: `mcp/tools/ImportGithubReposTool.kt`, `SendGithubRepoAlertsTool.kt`, `ListGithubOwnerEmailMappingsTool.kt`, `CreateGithubOwnerEmailMappingTool.kt`, `DeleteGithubOwnerEmailMappingTool.kt`, `DiscoverGithubOwnerEmailMappingsTool.kt`, `GithubConnectionTools.kt` (six connection tools), `GithubRepositoryTools.kt` (four repository tools), `GithubImportRunTools.kt` (`get_github_import_run`, `list_github_import_runs`), `GithubOwnerDiscoveryTools.kt` (nine owner-resolution tools), `GithubNotificationTools.kt` (preview, send, log and the three exception tools), `GithubOwnerEmailMappingWriteTools.kt` (update and bulk import of owner mappings), `GithubWebhookTools.kt`, `GithubCollectorTools.kt` (auto-registered as `@Singleton` `McpTool` beans; permissions in `McpToolPermissions.kt`)
- CLI: `src/cli/.../commands/ImportGithubReposCommand.kt`, `AlertGithubRepoOwnersCommand.kt`, `ManageGithubOwnerMappingsCommand.kt` + `AddGithubOwnerMappingCommand.kt`, `ListGithubOwnerMappingsCommand.kt`, `RemoveGithubOwnerMappingCommand.kt`, `ImportGithubOwnerMappingsCommand.kt`, `DiscoverGithubOwnerMappingsCommand.kt`, `GithubOwnerDiscoveryCommand.kt`, `GithubRepoContactsCommand.kt`, `ManageGithubIdentitiesCommand.kt` (+ `GithubOwnerCli.kt`), `NotifyGithubRepoOwnersCommand.kt`, `GithubExceptionsCommand.kt`
- UI: `pages/github-repos.astro` + `components/GithubRepoTabs.tsx` (tab shell), `GithubRepoManagement.tsx`, `GithubOwnerEmailMappings.tsx`, `GithubImportRuns.tsx`, `GithubRepoContacts.tsx`, `GithubIdentityLinks.tsx`, `GithubNotifications.tsx`, `pages/admin/github-config.astro` + `components/GithubConfigManagement.tsx`, `services/githubReposService.ts`, pure logic with `node:test` coverage in `utils/githubConnections.ts`, `utils/githubRepos.ts` and `utils/githubImportRuns.ts` and `utils/githubOwners.ts` and `utils/githubNotifications.ts`
- Tests: `GithubRepoImportServiceTest`, `GithubImportCoordinatorTest`, `GithubImportLeaseServiceTest`, `GithubImportLeaseIntegrationTest` (two threads, one lease; needs MariaDB), `GithubDependabotImportSchedulerTest`, `GithubImportControllerTest`, `GithubImportMcpToolsTest`, `GithubMultiTenantClientTest`, `GithubAppClientServiceTest`, `GithubInstancesTest`, `GithubContractVectorsTest` and `GithubOwnerResolutionVectorsTest` (run `docs/contracts/github-owner-resolution-v1.json`: classification, link, name and all 72 owner cases), `GithubEvidenceClientTest` (stub GitHub server, permission degradation, CODEOWNERS precedence), `GithubOwnerDiscoveryServiceTest`, `GithubOwnerDiscoveryStoreTest`, `GithubRepoRecipientServiceTest`, `GithubRepoContactServiceTest`, `GithubIdentityLinkServiceTest`, `CSVGithubIdentityLinkParserTest`, `CodeownersParserTest`, `GithubOwnerDiscoveryControllerRbacTest`, `GithubOwnerDiscoveryControllerIntegrationTest` (needs MariaDB), `GithubOwnerDiscoveryMcpToolsTest`, `GithubNotificationServiceTest` (every policy, exclusions, oversight recipients, domain intersection, event keys, dedupe, retry cap, dry run equals send), `GithubNotificationMailBuilderTest` (escaping, https-only links, template parity), `GithubNotificationControllerRbacTest`, `GithubNotificationMcpToolsTest` (confirm, roles, permissions), `GithubNotificationOutboxIntegrationTest` (INSERT IGNORE race; needs MariaDB), `GithubMcpToolsTest`, `GithubOwnerEmailMappingWriteToolsTest`, `GithubConfigControllerIntegrationTest`, `GithubRepositoryControllerIntegrationTest`, CLI `NotifyGithubRepoOwnersCommandTest`, `GithubExceptionsCommandTest`, `ListGithubReposCommandTest`, `ImportGithubReposCommandTest`, `GithubImportRunsCommandTest`
- E2E and examples: `scripts/test/test-e2e-github-dependabot.sh`, `test-e2e-mcp-github-dependabot.sh`, `test-e2e-github-webhooks.sh`, `test-e2e-github-collector.sh`, `github-api-stub.py`, `lib/github-stub.sh`, `scripts/examples/github-dependabot/`, skill `/github-dependabot-e2e`; Phase 8d in `scripts/test/test-e2e-vuln-exception-full.sh`
