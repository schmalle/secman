# Technical design: Dependabot ingestion and repository-owner notification

Status: **target design, not implemented**. Once a phase ships, move its sections into
`docs/GITHUB_REPOS.md` and delete them here. Plan and phase order:
[`GITHUB_DEPENDABOT_OWNER_NOTIFICATION_PLAN.md`](GITHUB_DEPENDABOT_OWNER_NOTIFICATION_PLAN.md).

Audience: SecMan developers and operators who will build, deploy or support the feature.

---

## 1. Concepts

| Term | Meaning |
|---|---|
| **Instance** | One GitHub deployment, identified by its web host: `github.com`, `<tenant>.ghe.com`, or a GHES host such as `ghe.corp.example.com`. Stored as `github_instance` on every repo. |
| **Connection** | One GitHub App on one instance: App ID + private key + API base URL. A row in `github_app_config`. Several can be enabled at once. |
| **Installation** | The App installed on one org or user account. One connection usually has several. SecMan discovers them; it does not need to be told. |
| **Repository** | `github_repository`, unique per `(github_instance, github_repo_id)`. GitHub's numeric id survives renames and transfers. |
| **Alert** | One open Dependabot alert, `github_repo_dependabot_alert`, unique per `(repo, alert_number)`. |
| **Snapshot** | Counts per repo per successful import, `github_repo_finding_snapshot`. History for trends. |
| **Contact** | A candidate owner of a repo with source, confidence and evidence, `github_repo_contact`. |
| **Identity link** | A GitHub user (instance + user id + login) mapped to an email, `github_identity_link`. |
| **Policy** | A notification rule: `DIGEST`, `NON_DECREASE`, `NEW_CRITICAL`. |

### Supported GitHub deployments

| Deployment | API base URL | Notes |
|---|---|---|
| github.com (public, Free/Team/Enterprise Cloud) | `https://api.github.com` (default when empty) | |
| GitHub Enterprise Cloud with Enterprise Managed Users | `https://api.github.com` | Logins look like `jdoe_corp`; SCIM is the best identity source |
| GHE.com data residency | `https://api.<tenant>.ghe.com` | Web host is `<tenant>.ghe.com` (already handled by `GithubRepoImportService.githubInstance`) |
| GitHub Enterprise Server | `https://<host>/api/v3` | Usually on a private address. Its host must be listed in `secman.github.private-api-hosts`. The endpoints used here exist on GHES 3.19–3.21 (checked against GitHub's published permission data). |

All of them use the same REST paths and the `X-GitHub-Api-Version: 2022-11-28` header.

---

## 2. GitHub App setup (per instance)

Create one App per instance (on GHES the App lives on the GHES server). **Repository permissions**,
all read-only:

| Permission | Used for | Endpoints |
|---|---|---|
| Metadata | repo list, collaborators, custom property values | `/installation/repositories`, `/repos/{o}/{r}/collaborators`, `/repos/{o}/{r}/properties/values` |
| Dependabot alerts | counts and detail | `/orgs/{org}/dependabot/alerts`, `/repos/{o}/{r}/dependabot/alerts` |
| Contents | CODEOWNERS, commit history | `/repos/{o}/{r}/contents/{path}`, `/repos/{o}/{r}/codeowners/errors`, `/repos/{o}/{r}/commits` |
| Administration | teams with access, "alerts enabled?" check | `/repos/{o}/{r}/teams`, `/repos/{o}/{r}/vulnerability-alerts` |

**Organization permissions**, read-only:

| Permission | Used for | Endpoints |
|---|---|---|
| Members | team maintainers from CODEOWNERS/teams; SCIM users on GHEC | `/orgs/{org}/teams/{team}/members?role=maintainer`, `/scim/v2/organizations/{org}/Users` (GHEC only) |

Source of the table: GitHub's own server-to-server permission data
(`github/docs` → `src/github-apps/data/{fpt,ghec,ghes-3.19..3.21}-2022-11-28/server-to-server-permissions.json`).

Only Metadata + Dependabot alerts are required for counts. Contents, Administration and Members
only improve owner discovery; the import degrades gracefully when they are missing and the
connection test lists what is missing.

Install the App on every org to cover (all repositories, or a selection). No webhook is needed
unless Phase 6 is enabled. Client ID and client secret are not used.

---

## 3. Data model

New migrations start at V321. Every new entity uses `@GeneratedValue(strategy = GenerationType.IDENTITY)`.

### 3.1 `github_app_config` (connection), extended in V321

| Column | Type | New | Meaning |
|---|---|---|---|
| `id`, `app_id`, `private_key_pem` (encrypted), `installation_id?`, `organization?`, `api_base_url?`, `is_active` | | | as today; `is_active` now means *enabled*, several may be true |
| `display_name` | varchar(100) | ✓ | label in UI and mails, e.g. "Corp GHES" |
| `instance_host` | varchar(255) | ✓ | derived from `api_base_url` on save (`github.com`, `acme.ghe.com`, `ghe.corp.example.com`) |
| `allowed_organizations` | varchar(2000) | ✓ | optional comma list; empty = every installation |
| `owner_discovery_enabled` | boolean | ✓ | run Phase 3 collectors for this connection |
| `webhook_secret` | text, encrypted | ✓ (Phase 6) | HMAC secret, masked like the key |

Rules: `installation_id`/`organization` stay as *pins*: when set, only that installation is used
(backward compatible). Uniqueness: `(instance_host, app_id)`.

### 3.2 `github_repository`, extended in V321

| Column | New | Meaning |
|---|---|---|
| `github_connection_id` | ✓ | FK → `github_app_config.id` (back-filled from the active row) |
| `installation_id` | ✓ | installation the repo was last seen through |
| `critical_count`, `high_count` | | as today |
| `medium_count`, `low_count` | ✓ | other severities |
| `alerts_status` | ✓ | `OK`, `DISABLED`, `FORBIDDEN`, `ERROR`, `UNKNOWN` |
| `last_alerts_ok_at` | ✓ | last time counts were read successfully; counts are as of this time |
| `last_import_error` | ✓ | short, sanitised message, no response body |
| `last_seen_at` | ✓ | last time the repo appeared in a complete installation listing |
| `removed_at` | ✓ | set when a complete listing no longer contains it; cleared if it reappears |
| `visibility`, `default_branch`, `pushed_at` | ✓ | from the repo listing |
| `owner_email` | | kept; becomes the **manual override** (`MANUAL` contact) |

Indexes: `(github_connection_id)`, `(removed_at, archived)`, `(alerts_status)`.

### 3.3 `github_repo_finding_snapshot`: add `medium_count`, `low_count`

Written **only** when `alerts_status = OK`. One row per repo per successful import.

### 3.4 `github_repo_dependabot_alert`: upsert instead of delete-and-insert

Add unique key `(github_repository_id, alert_number)` and `first_seen_at` (set on insert, never
updated). On a successful read: upsert all open alerts, delete the repo's rows whose number is
no longer open. On any non-OK read: touch nothing.

### 3.5 `github_repo_contact` (V322)

| Column | Type | Meaning |
|---|---|---|
| `id` | bigint identity | |
| `github_repository_id` | FK, cascade delete | |
| `email` | varchar(255), not null, default `''` | normalised lower-case; empty while only the login is known |
| `github_login` (not null, default `''`), `github_user_id` (nullable) | | when the candidate is a GitHub user |
| `source` | enum | `MANUAL`, `CUSTOM_PROPERTY`, `APP_REGISTER`, `CODEOWNERS`, `REPO_ADMIN`, `COMMIT_ACTIVITY`, `ORG_MAPPING`, `PUBLIC_PROFILE` |
| `confidence` | enum | `AUTHORITATIVE` > `HIGH` > `MEDIUM` > `LOW` |
| `evidence` | varchar(500) | human-readable, e.g. `CODEOWNERS line 4 (*)`, `31 of 40 commits on main since 2026-06-22` |
| `status` | enum | `SUGGESTED`, `CONFIRMED`, `REJECTED` |
| `decided_by`, `decided_at` | | who confirmed or rejected |
| `first_seen_at`, `last_seen_at` | | refreshed on every discovery run |

`email` and `github_login` are stored as `''` rather than NULL so that the plain unique key
`(github_repository_id, source, email, github_login)` works on MariaDB (no expression indexes).
`REJECTED` survives rediscovery: the same candidate from the same source is not suggested again.
`CONFIRMED` is treated as `AUTHORITATIVE`.

### 3.6 `github_identity_link` (V322)

| Column | Meaning |
|---|---|
| `github_instance`, `github_user_id` (unique pair), `github_login` | GitHub identity; the id survives login renames |
| `email` | corporate address |
| `user_id` | FK → `users.id` when the person is a SecMan user |
| `source` | `OAUTH` (captured at GitHub sign-in), `MANUAL`, `SCIM`, `COMMIT_TRUSTED_DOMAIN`, `PUBLIC_PROFILE` |
| `verified` | true for `OAUTH`, `MANUAL`, `SCIM` |
| `updated_at` | |

### 3.7 `github_import_run` and `github_import_lease` (V323)

`github_import_run`: `id`, `trigger` (`SCHEDULER`/`UI`/`CLI`/`MCP`), `actor`, `started_at`,
`finished_at`, `status` (`RUNNING`/`SUCCESS`/`PARTIAL`/`FAILURE`), `repos_seen`, `repos_ok`,
`repos_failed`, `repos_removed`, `alerts_open`, `rate_limited` (bool), `errors` (JSON array,
at most 200 sanitised entries).

`github_import_lease`: exactly one row `(name='github-import', holder, locked_until)`.
Acquire with `UPDATE … SET holder=?, locked_until=now+ttl WHERE name='github-import' AND locked_until < now`;
1 updated row = owner. Renew every few minutes during the run; release in `finally`.
TTL default 2 h, so a crashed pod frees it automatically.

### 3.8 `github_repo_notification` (V324, outbox)

| Column | Meaning |
|---|---|
| `event_key` | unique; SHA-256 of `policy | recipient | period | sorted repo ids | content hash` |
| `policy`, `period` | e.g. `DIGEST`, `2026-W51` |
| `recipient`, `cc` | lower-case addresses |
| `repo_ids` | comma list |
| `status` | `PENDING`, `SENT`, `FAILED`, `SUPPRESSED` (reason in `detail`) |
| `attempts`, `last_attempt_at`, `sent_at`, `detail` | delivery state |
| `run_id` | notification run that produced it |

Same reserve → send → mark pattern as `OwnerMailDeliveryService`; `INSERT IGNORE` on the
event key makes a rerun in the same period a no-op.

---

## 4. Import algorithm

```
for connection in enabled connections:
    validate api base (https, host allowlist, private-host opt-in)       # fail this connection only
    jwt = app JWT(connection)
    installations = GET /app/installations (paged), filtered by pin / allowed_organizations
    for installation in installations:
        token = installation token (cache per (connection, installation), refresh 5 min early)
        repos = GET /installation/repositories (paged, ETag)            # listing complete? remember
        if installation.account.type == Organization:
            alertsByRepo = stream GET /orgs/{org}/dependabot/alerts?state=open&per_page=100
                           (follow Link rel=next, same host only), group by repository.id
            on 403/404 of the org endpoint -> per-repo mode
        for repo in repos:
            result = alertsByRepo[repo.id] or (per-repo mode: GET /repos/{o}/{r}/dependabot/alerts?state=open)
            classify -> OK | DISABLED | FORBIDDEN | RATE_LIMITED | ERROR
            RATE_LIMITED -> stop this installation, run = PARTIAL
            persist(repo, result)  # short @Transactional via self proxy, DeadlockRetry
        if listing complete: mark repos of this installation not in `repos` as removed
```

Notes:

- **Org stream and "zero alerts"**: a repo missing from the org stream has 0 open alerts *or*
  alerts disabled. When the App has Administration: read, `GET /repos/{o}/{r}/vulnerability-alerts`
  (204 = enabled, 404 = disabled) is checked at most once every `status-refresh-days` per repo;
  without it the status is `OK` with 0 counts.
- **persist on OK**: update counts and metadata, `last_alerts_ok_at = now`, upsert alerts,
  delete closed ones, write a snapshot.
- **persist on DISABLED/FORBIDDEN/ERROR**: update metadata and `alerts_status`,
  `last_import_error`; keep counts, alerts and snapshots.
- **Response classification** (`GithubResponseClassifier`):

  | Response | Class |
  |---|---|
  | 2xx | OK |
  | 429, or 403 with `x-ratelimit-remaining: 0`, or 403 with `retry-after` | RATE_LIMITED (wait for `retry-after` once, up to 30 s, otherwise stop) |
  | 404, or 403 whose message says Dependabot alerts are disabled | DISABLED |
  | other 403 | FORBIDDEN |
  | 5xx, timeout | ERROR (one retry with backoff) |

- **Rate-limit budget**: read `x-ratelimit-remaining`/`x-ratelimit-reset` on every response; stop
  an installation when remaining < `rate-limit-reserve` (default 500) so other SecMan features
  and humans sharing the App keep headroom.
- **Cost**: with the org stream, an org with 2,000 repos and 3,000 open alerts costs about
  20 listing calls + 30 alert pages, instead of 2,000+ per-repo calls today.
- **Never inside a transaction**: all HTTP happens before `persist`; the run row is updated
  in its own short transactions.
- **Pagination safety**: a `Link` next URL is followed only if scheme, host and port equal the
  connection's API base. Otherwise the installation is marked ERROR.

---

## 5. Owner resolution

### 5.1 Pipeline

Runs after each import for repos that are new, changed default-branch head (`pushed_at`), or
whose contacts are older than `owner-discovery.refresh-days` (default 7). It never touches
`MANUAL`, `CONFIRMED` or `REJECTED` rows.

```
candidates = []
candidates += MANUAL           (github_repository.owner_email, confirmed contacts)
candidates += CUSTOM_PROPERTY  GET /repos/{o}/{r}/properties/values  -> values of configured names
candidates += APP_REGISTER     application_register where normalised github_repository_url == repo html url
                               -> business_owner, application_manager (if email or resolvable SecMan user)
candidates += CODEOWNERS       first existing of .github/CODEOWNERS, CODEOWNERS, docs/CODEOWNERS on default branch
                               -> owners of the last catch-all rule (`*` or `/**`); if none, the 2 most frequent owners
                               -> email entries as is; @login via identity; @org/team -> team maintainers
candidates += REPO_ADMIN       collaborators?affiliation=direct&permission=admin; teams with admin/maintain -> maintainers
candidates += COMMIT_ACTIVITY  commits?sha=<default>&since=<now-180d>&per_page=100 (max 3 pages)
                               -> exclude bots/noreply/web-flow, score = Σ 0.5^(age_days/90), keep top 2 with ≥ 3 commits
candidates += ORG_MAPPING      github_owner_email_mapping for repo.owner
candidates += PUBLIC_PROFILE   GET /users/{owner} public email (existing discovery)
for c in candidates with login but no email: c.email = IdentityResolver(instance, user id, login)
drop candidates whose email domain is not trusted (except MANUAL and APP_REGISTER)
upsert into github_repo_contact
```

### 5.2 Identity resolution (GitHub login → email)

Tried in order; the first hit wins and is cached in `github_identity_link`:

1. `github_identity_link` with `verified = true`: from GitHub OAuth sign-in to SecMan (Phase 3
   adds the capture in `OAuthService` for GitHub-type providers: store user id, login,
   instance and the SecMan user), from manual entry/CSV, or from SCIM.
2. **SCIM (GHEC orgs with SAML + SCIM, and EMU)**: `GET /scim/v2/organizations/{org}/Users`
   with Members: read. Match on the SCIM user's `userName`/`emails` and the login. On EMU the
   login is the normalised SCIM `userName` plus `_<shortcode>`. Verify the matching rule in the
   pilot tenant before relying on it; the GraphQL `samlIdentityProvider.externalIdentities` route is
   an alternative that still has to be tested with App tokens.
3. **Trusted-domain commit email**: the login's commit author email, used only if its domain is
   in `trusted-email-domains` and the same address appears on at least 3 of that login's commits.
   Stored as `COMMIT_TRUSTED_DOMAIN`, `verified = false`.
4. **Public profile email** on a trusted domain (`PUBLIC_PROFILE`, unverified). On GHES this is
   often the corporate address.

Commit metadata is self-asserted: anybody can write any email into a commit. That is why commit
emails are never verified identities and are capped at LOW confidence (MEDIUM only when the
login is a verified link).

### 5.3 Confidence and who gets mailed

| Source | Default confidence |
|---|---|
| MANUAL, CONFIRMED, CUSTOM_PROPERTY | AUTHORITATIVE |
| APP_REGISTER | HIGH |
| CODEOWNERS (email entry or verified login) | HIGH |
| CODEOWNERS (unverified login), REPO_ADMIN (verified), ORG_MAPPING | MEDIUM |
| REPO_ADMIN (unverified), COMMIT_ACTIVITY (verified login) | MEDIUM |
| COMMIT_ACTIVITY (unverified), PUBLIC_PROFILE | LOW |

Recipients for a repo = every non-rejected contact at the **highest** confidence level present,
if that level ≥ `min-auto-confidence` (default MEDIUM), at most 3 addresses. Lower-ranked
candidates appear in the UI as suggestions. A repo with no eligible recipient goes into the
fallback mailbox's "unowned repositories" digest, listing the best suggestion so the security
team can confirm it with one click.

### 5.4 Personal data

Commit authors on public github.com can be anyone. Only candidates whose email domain is
trusted are stored; others are counted (`n external contributors ignored`) and discarded.
Rejected contacts are kept for audit; contacts not seen for 180 days and not
`MANUAL`/`CONFIRMED` are deleted. `docs/DATAPRIVACY.md` gets an entry for both new tables.

---

## 6. Notifications

### 6.1 Policies

| Policy | Default schedule | Selects | Mail |
|---|---|---|---|
| `DIGEST` | `0 10 7 * * MON` | repos with open alerts ≥ `min-severity` (default HIGH) | `github-repo-digest`: per repo counts by severity, change since last digest, oldest open critical (days), link to the repo's Dependabot page, top 10 alerts |
| `NON_DECREASE` | part of DIGEST; also callable alone (`/api/cli/github-repo-alerts/send`) | today's 30-day rule (`current ≥ baseline`, baseline = newest OK snapshot ≥ N days old) | highlighted section; after `escalate-after-days` (60) the fallback mailbox is CC'd |
| `NEW_CRITICAL` | opt-in, `0 20 6 * * ?` | critical alerts with `first_seen_at` after the previous run | short mail per recipient |

All policies skip archived repos, removed repos, repos with an active `github_repo_alert_exception`,
and repos whose `alerts_status` is not OK (those go into the admin summary instead).

### 6.2 Run steps

1. Select repos (paged query), compute recipients (5.3), group per recipient.
2. Filter recipients: `EmailAddressValidator.isValidRecipient`, domain in
   `allowed-recipient-domains`. Rejected recipients are reported (domain only), not mailed.
3. Safety brake: if the number of recipients exceeds `max-recipients-per-run` (default 200)
   in a scheduled run, stop, write `SUPPRESSED` rows and mail the admins. `run-now` with
   `force=true` (ADMIN) overrides it.
4. Reserve outbox rows (`INSERT IGNORE` on `event_key`), commit, then send outside the
   transaction, then mark `SENT`/`FAILED`. A scheduled retry (hourly, max 5 attempts) picks up
   `FAILED` rows.
5. Write the summary (sent, failed, suppressed, unowned, excepted) to the log with actor and
   recipient domains, and return it to the caller.

Dry run = steps 1–3 only; the preview API returns exactly what would be sent.

### 6.3 Templates

`email-templates/github-repo-digest.{html,txt}` and `github-repo-new-critical.{html,txt}`,
rendered with `EmailTemplateRenderer`. Every value from GitHub or the DB is HTML-escaped,
including URLs in `href` (only `https://<instance host>/…` URLs are rendered as links).
Mails contain counts, package names, GHSA/CVE ids, severities and GitHub links; no code.

---

## 7. Interfaces

### 7.1 REST

All under `@Secured`, roles as listed. New endpoints only; existing ones keep their shape.

| Endpoint | Method | Roles | Purpose |
|---|---|---|---|
| `/api/github-config` (existing) | CRUD | ADMIN | now several enabled connections; new fields from §3.1 |
| `/api/github-config/{id}/test` (existing) | POST | ADMIN | adds `installations[]` with `account`, `permissionsGranted`, `permissionsMissing` |
| `/api/github/import/jobs` | POST | ADMIN, VULN | start import → 202 `{runId}`; 409 `{runningRunId}` when the lease is held |
| `/api/github/import/runs`, `/{id}` | GET | ADMIN, VULN, SECCHAMPION | run history (paged) and detail |
| `/api/github/import` (existing) | POST | ADMIN, VULN | kept for old CLIs; runs through the lease, synchronous |
| `/api/github/repositories` (existing) | GET | ADMIN, VULN, SECCHAMPION | add paging, filters `instance`, `status`, `hasOwner`, new count fields, `recipients[]` |
| `/api/github/repositories/{id}/contacts` | GET | ADMIN, VULN, SECCHAMPION | candidates with evidence |
| `/api/github/repositories/{id}/contacts/{cid}/confirm`, `/reject` | POST | ADMIN, VULN | decision, audited |
| `/api/github/owner-discovery/jobs` | POST | ADMIN, VULN | `{dryRun, repositoryIds?}`; the old `/owner-email-mappings/discover` remains |
| `/api/github/identity-links[/{id}]` | GET/POST/DELETE | ADMIN | manual login → email; `/upload-csv` (`instance,login,email`) |
| `/api/github/notifications/preview` | POST | ADMIN, VULN | `{policy}` → recipients, repos, rejected recipients |
| `/api/github/notifications/run-now` | POST | ADMIN | `{policy, force?}` |
| `/api/github/notifications` | GET | ADMIN, VULN | outbox log (paged) |
| `/api/github/summary` | GET | ADMIN, VULN, SECCHAMPION | totals per instance and severity, unowned count, last run |
| `/api/cli/github-repo-alerts/send` (existing) | POST | ADMIN | unchanged contract, now `NON_DECREASE` through the outbox |
| `/api/public/github/webhooks/{connectionId}` (Phase 6) | POST | public, HMAC | see §9 |

### 7.2 MCP

New tools, each with `McpToolPermissions.LISTING` + `.CALLING` entries and a `McpToolGuards`
role check (delegation required):

| Tool | Delegated role | API-key permission |
|---|---|---|
| `get_github_import_run` `{runId?}` (latest when omitted) | ADMIN, VULN, SECCHAMPION | `VULNERABILITIES_READ` |
| `list_github_repositories` `{instance?, minSeverity?, unownedOnly?, page, size}` | ADMIN, VULN, SECCHAMPION | `VULNERABILITIES_READ` |
| `list_github_repo_contacts` `{repositoryId}` | ADMIN, VULN, SECCHAMPION | `VULNERABILITIES_READ` |
| `preview_github_repo_notifications` `{policy}` | ADMIN, VULN | `VULNERABILITIES_READ` |

Existing tools: `import_github_repos` starts a job and returns the run; `send_github_repo_alerts`
keeps its contract.

### 7.3 CLI

| Command | Purpose |
|---|---|
| `import-github-repos [--wait] [--timeout 30m]` | start a job, optionally wait and print the run |
| `github-owner-discovery [--dry-run] [--repo owner/name]` | run owner discovery |
| `notify-github-repo-owners --policy digest\|non-decrease\|new-critical [--dry-run] [--force]` | run or preview a policy |
| `manage-github-identities add\|list\|remove\|import --file links.csv` | identity links |
| `alert-github-repo-owners` (existing) | unchanged |

Exit codes as today: 0 success, 1 failure or partial failure, 2 usage error.

### 7.4 UI

- `/admin/github-config`: connection list (display name, instance, App ID, installations,
  missing permissions, enabled toggle, test).
- `/github-repos` tabs: **Repositories** (instance filter, all four severities, status badge,
  recipients with source/confidence chips, expand → alerts and contacts with Confirm/Reject),
  **Unowned** (repos without eligible recipients, best suggestion), **Owner email mappings**
  (existing), **Identity links**, **Import runs**, **Notifications** (preview + log).
- RBAC in the UI mirrors the controller; the controller is the boundary.

---

## 8. Configuration

| Key | Env | Default | Meaning |
|---|---|---|---|
| `secman.github.allowed-api-hosts` | `SECMAN_GITHUB_ALLOWED_API_HOSTS` | `api.github.com` | exact API hosts a connection may use (comma list) |
| `secman.github.private-api-hosts` | `SECMAN_GITHUB_PRIVATE_API_HOSTS` | empty | subset that may resolve to private addresses (GHES) |
| `secman.github.import.enabled` | `SECMAN_GITHUB_IMPORT_ENABLED` | `false` | scheduler on/off |
| `secman.github.import.cron` | `SECMAN_GITHUB_IMPORT_CRON` | `0 40 5 * * ?` | daily import |
| `secman.github.import.rate-limit-reserve` | | `500` | stop an installation below this remaining budget |
| `secman.github.import.lease-ttl` | | `2h` | lease timeout |
| `secman.github.import.status-refresh-days` | | `7` | how often to recheck "alerts enabled" for zero-alert repos |
| `secman.github.owner-discovery.enabled` | `SECMAN_GITHUB_OWNER_DISCOVERY_ENABLED` | `false` | run collectors after import |
| `secman.github.owner-discovery.custom-property-names` | | `owner-email,security-contact` | property names read as owner email |
| `secman.github.owner-discovery.trusted-email-domains` | `SECMAN_GITHUB_TRUSTED_EMAIL_DOMAINS` | empty | company domains; empty = no commit/profile emails are used |
| `secman.github.owner-discovery.commit-lookback-days` | | `180` | |
| `secman.github.owner-discovery.max-commit-pages` | | `3` | ×100 commits per repo |
| `secman.github.owner-discovery.refresh-days` | | `7` | |
| `secman.github.notify.enabled` | `SECMAN_GITHUB_NOTIFY_ENABLED` | `false` | notification schedulers on/off |
| `secman.github.notify.allowed-recipient-domains` | `SECMAN_GITHUB_NOTIFY_ALLOWED_DOMAINS` | empty (**nothing is sent**) | exact domains, no automatic subdomains |
| `secman.github.notify.fallback-recipient` | `SECMAN_GITHUB_NOTIFY_FALLBACK` | empty | security team mailbox for unowned repos and escalations |
| `secman.github.notify.digest-cron` | | `0 10 7 * * MON` | |
| `secman.github.notify.new-critical-cron` | | empty (off) | |
| `secman.github.notify.min-severity` | | `HIGH` | |
| `secman.github.notify.min-auto-confidence` | | `MEDIUM` | |
| `secman.github.notify.non-decrease-days` | | `30` | |
| `secman.github.notify.escalate-after-days` | | `60` | |
| `secman.github.notify.max-recipients-per-run` | | `200` | safety brake |
| `secman.github.notify.max-repos-per-mail` | | `100` | the rest is linked, not listed |

Document every key in `docs/ENVIRONMENT.md`. App keys and webhook secrets are entered in the UI
and stored encrypted; they never go into config files.

---

## 9. Webhooks (Phase 6, optional)

- Endpoint `POST /api/public/github/webhooks/{connectionId}`, `IS_ANONYMOUS` by explicit decision:
  GitHub cannot authenticate any other way. The HMAC is the control.
- Reject before parsing: body > 1 MiB, missing `X-Hub-Signature-256`, unknown connection,
  signature mismatch (compare with `MessageDigest.isEqual`). Log the delivery id and outcome only.
- Dedupe on `X-GitHub-Delivery` (table with 7-day retention).
- Events: `dependabot_alert` (created, reopened, fixed, dismissed, auto_dismissed, auto_reopened),
  `repository` (archived, renamed, transferred, deleted), `installation_repositories`,
  `custom_property_values`. The handler only enqueues "refresh repo X"; a worker calls the API
  with the installation token, so the webhook body is never trusted for counts.

---

## 10. secman_source edge collector (Phase 5, optional)

For tenants that the backend cannot reach.

```
secman_source (inside the tenant network)                 SecMan backend
  secman-repos dependabot --submit ──── HTTPS ───▶ POST /api/integrations/v1/dependabot-snapshots
   (PAT or App, Proton Pass or AWS SM)              @Secured(IS_AUTHENTICATED) + assigned service user
                                                    + scanner kind DEPENDABOT_COLLECTOR
```

Payload (v1, explicit DTO, no polymorphism):

```json
{
  "scannerId": 12,
  "instance": "ghe.corp.example.com",
  "collectedAt": "2026-12-19T05:40:00Z",
  "complete": true,
  "repositories": [
    {
      "githubRepoId": 4711, "fullName": "platform/payments", "archived": false,
      "visibility": "internal", "defaultBranch": "main",
      "alertsStatus": "OK",
      "counts": {"critical": 1, "high": 4, "medium": 9, "low": 2},
      "alerts": [{"number": 31, "severity": "critical", "package": "lodash", "ecosystem": "npm",
                  "ghsaId": "GHSA-xxxx-xxxx-xxxx", "cveId": "CVE-2026-0001", "manifestPath": "package-lock.json",
                  "firstPatchedVersion": "4.17.22", "htmlUrl": "https://ghe.corp.example.com/platform/payments/security/dependabot/31",
                  "createdAt": "2026-11-02T10:00:00Z"}],
      "ownerEvidence": [{"source": "CODEOWNERS", "value": "@platform/payments-maintainers", "evidence": "CODEOWNERS line 2 (*)"}]
    }
  ]
}
```

Limits: 500 repos and 5 MiB per request; the collector pages. The backend validates the
instance against the scanner's registered instance, and maps the payload onto the Phase 1
persistence path. Contract fixture `docs/contracts/dependabot-snapshot-v1.json`, covered by
`/integration-contract-test`. In secman_source, both secret providers (Proton Pass and AWS Secrets
Manager) get the change in the same commit, and its commit guard runs.

---

## 11. Security notes (OWASP mapping)

| Category | Control |
|---|---|
| A01 | Every endpoint `@Secured` with the roles in §7.1; GitHub data stays ADMIN/VULN/SECCHAMPION; MCP tools have LISTING + CALLING + guard |
| A02 | Private keys and webhook secrets encrypted (`EncryptedStringConverter`), masked, never logged; https only to GitHub |
| A03 | Bound parameters only; all mail values escaped; CSV uploads via the existing parser pattern; CR/LF stripped from logged values |
| A04 | Every list paged at the query; recipient domain allowlist; safety brake; no auto-mail below MEDIUM confidence |
| A05 | Generic error messages to clients; GitHub response bodies never returned or stored, only a short classified message |
| A07 | Commit emails never treated as identity proof; identity links from OAuth/SCIM/manual only are `verified` |
| A08 | Webhook HMAC; collector payload parsed into explicit DTOs with size limits |
| A09 | Import runs, contact decisions and notification runs logged with actor, target and outcome; recipient domains in logs |
| A10 | `OutboundUrlPolicy` for API base URLs (allowlist, private-host opt-in); `Link` next URLs pinned to the API host; redirects not followed (JDK client default) |

---

## 12. Testing

| Level | What |
|---|---|
| Unit | response classifier; `Link` host pinning; CODEOWNERS parser (catch-all rule, emails, teams, comments, escaped spaces); commit scoring and bot/noreply filters; confidence ranking; recipient selection; event-key stability; template escaping |
| Service (Mockk) | import with OK/DISABLED/RATE_LIMITED mixes leaves non-OK repos untouched; removed-repo marking only after complete listings; alert upsert keeps `first_seen_at`; NEW_CRITICAL selects only new alerts; dry run equals real selection |
| Integration (`BaseIntegrationTest`, disposable MariaDB) | migrations V321–V324; lease exclusivity with two threads; outbox `INSERT IGNORE` dedupe; paging queries |
| Controller | RBAC matrix per endpoint (403 for USER/REQ, 200 for allowed roles), masked secrets, 409 on held lease |
| MCP | listing visibility and calling guards for each new tool |
| CLI | `:cli:test` for new commands and exit codes |
| Frontend | pure logic (`githubReposService` mapping, confidence chips) as `.ts` with `node:test` |
| E2E | extend Phase 8d of `scripts/test/test-e2e-vuln-exception-full.sh` against a stub GitHub API (loopback, no real GitHub) through `./scripts/test/run-isolated-e2e.sh` |

No test talks to real GitHub. Fixtures use `example.com`/`corp.example` addresses and invented org names.

---

## 13. Operations runbook

**Enable for a new tenant**
1. Create the App on the instance with the permissions in §2, install it on the orgs.
2. Add the API host to `SECMAN_GITHUB_ALLOWED_API_HOSTS` (and `SECMAN_GITHUB_PRIVATE_API_HOSTS`
   for GHES on a private network), restart the backend.
3. Admin → GitHub App → Add connection; Test; fix missing permissions shown by the test.
4. Run an import job by hand; check Import runs.
5. Turn on `SECMAN_GITHUB_IMPORT_ENABLED`, then `SECMAN_GITHUB_OWNER_DISCOVERY_ENABLED`.
6. Review the Unowned tab; confirm suggestions; ask org admins to set the `owner-email` custom property.
7. Set `SECMAN_GITHUB_NOTIFY_ALLOWED_DOMAINS` and `SECMAN_GITHUB_NOTIFY_FALLBACK`, preview the digest,
   then turn on `SECMAN_GITHUB_NOTIFY_ENABLED`.

**Troubleshooting**

| Symptom | Check |
|---|---|
| Run `PARTIAL`, `rate_limited = true` | Another consumer shares the App budget, or the reserve is high; move the cron or lower the reserve |
| Repo `FORBIDDEN` | App lacks Dependabot alerts permission on that repo/org, or the installation excludes the repo |
| Repo `DISABLED` | Dependabot alerts are off in repo or org settings |
| Many repos `removed` at once | An installation lost access; removed repos are only marked after a *complete* listing, so check the installation's repo selection |
| Owner shown as LOW only | No custom property, CODEOWNERS or linked identity; confirm in UI or add an identity link |
| Mail not sent | Notification log: `SUPPRESSED` (brake, domain not allowed) or `FAILED` (SMTP); retries run hourly |
| GHES connection rejected on save | Host missing from `allowed-api-hosts`, or it resolves privately and is not in `private-api-hosts`, or the URL is not https |
