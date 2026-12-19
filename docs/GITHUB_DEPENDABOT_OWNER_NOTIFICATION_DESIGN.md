# Technical design: Dependabot ingestion and repository-owner notification (SecMan)

Status: **implemented (2026-12-19) — see docs/GITHUB_REPOS.md; this document records the design rationale**. Revision 2 (2026-12-19). The sections
below are kept as the record of why the feature is built this way; the operating documentation is `docs/GITHUB_REPOS.md`.

- Plan, decisions and phase order: [`GITHUB_DEPENDABOT_OWNER_NOTIFICATION_PLAN.md`](GITHUB_DEPENDABOT_OWNER_NOTIFICATION_PLAN.md)
- secman_source (standalone and collector): [`GITHUB_DEPENDABOT_SECMAN_SOURCE_DESIGN.md`](GITHUB_DEPENDABOT_SECMAN_SOURCE_DESIGN.md)

Audience: SecMan developers and operators who build, deploy or support the feature.
Sections 4.4, 5 and 6 are **normative for both implementations** (SecMan and secman_source);
the executable form is `docs/contracts/github-owner-resolution-v1.json`.

## Implementation notes (where the code differs from the text below)

The design was followed; these points changed or were added while building it. When this document and the code disagree, the code and `docs/GITHUB_REPOS.md` win.

- **Migrations** are V321 to **V326**, not V321 to V325: V326 (`github_collector_source`) adds `integration_scanner.github_instance`, `github_repository.collector_scanner_id`, `github_import_run.collector_scanner_id` and `collected_at` (unique per scanner and `collectedAt`) and the idempotency table `github_collector_report`.
- **Identity links** are unique per `(github_instance, github_login, source)`, so one login can hold an OAUTH, MANUAL, SCIM and SIGNED_COMMIT row and the resolver applies the precedence; `github_user_id` is known only for OAUTH and signed-commit links.
- **Contacts** use empty strings instead of NULL in `email` and `github_login` so the plain unique key works on MariaDB; there is no LOW confidence anywhere.
- **Mapping behaviour change:** owner email mappings are the ORG_MAPPING candidate source and no longer write `ownerEmail`; V323 carried over the values that equalled a mapping.
- **Webhook delivery status** has a fourth working state, `PROCESSING` (`QUEUED`, `PROCESSING`, `DONE`, `IGNORED`, `FAILED`): a guarded update claims each row for one instance and rows stuck for 15 minutes are queued again. Besides the 401 of section 9 the receiver answers **411** without `Content-Length`, 413 over the limit, 400 for malformed headers, 200 `duplicate` / `ignored`, **503** with `Retry-After` when 1000 deliveries are already queued, and 404 while switched off (also from a request filter, before the body is read). Only routing facts are stored, never the payload or the signature.
- **Notification outbox** statuses in use are `PENDING`, `SENT`, `FAILED`; `REJECTED_DOMAIN` is reserved because a recipient the filter removes is never reserved (it appears in the oversight mail instead). The period of `new-critical` is the send id. `low` is never notified. A notification send needs ADMIN or SECCHAMPION; preview also VULN.
- **Collector removal scoping** is stricter than "complete page": a `complete=true` final page marks a repository removed only when this collector wrote it, its owner login was reported in the run and it was not reported at that `collectedAt`; it never touches APP or WEBHOOK rows and is skipped when any repository of the run failed. Run rows are shared per (scanner, `collectedAt`) with trigger `COLLECTOR`.
- **MCP:** `import_github_repos` is asynchronous (`wait`, `timeoutSeconds`); `send_github_repo_notifications` needs `confirm: true`; `update_github_owner_email_mapping` and `import_github_owner_email_mappings` were added in the final parity pass. Of the six existing tools that wrote under `VULNERABILITIES_READ`, only `import_github_repos` accepts both permissions so far; the mapping tools (`create_/delete_/discover_`) still need `VULNERABILITIES_READ` and the new mapping tools need `INTEGRATIONS_WRITE`. There is no tool that creates a connection or accepts a private key or webhook secret (approved exception), and none for the public webhook receiver.
- **REST:** `GET /api/github-config/active` was removed; `/activate` stays as an alias of `/enable`; `GET /api/github/repositories/summary` (legacy totals) stays next to `/api/github/summary`; `POST /api/github/import` (synchronous) stays next to `/import/jobs`.
- **E2E:** the isolated backend reaches the fake GitHub only because the stub listens on **port 443** (the host policy refuses other ports), the host `localhost` is named in `SECMAN_GITHUB_ALLOWED_API_HOSTS` and `SECMAN_GITHUB_PRIVATE_API_HOSTS`, and the stub certificate is trusted through a trust store copy passed in `JAVA_TOOL_OPTIONS`. The production policy is unchanged. See `docs/GITHUB_REPOS.md` (Testing).

---

## 1. Concepts

| Term | Meaning |
|---|---|
| **Instance** | One GitHub deployment, identified by its web host: `github.com`, `<tenant>.ghe.com`, or a GHES host such as `ghe.corp.example.com`. Stored as `github_instance` on every repo. |
| **Connection** | One GitHub App on one instance: App ID + private key + API base URL. A row in `github_app_config`. Several can be enabled at once. |
| **Installation** | The App installed on one org or user account. SecMan discovers them. |
| **Repository** | `github_repository`, unique per `(github_instance, github_repo_id)`. GitHub's numeric id survives renames and transfers. |
| **Alert** | One open Dependabot alert, `github_repo_dependabot_alert`, unique per `(repo, alert_number)`. |
| **Snapshot** | Counts per repo per successful read, `github_repo_finding_snapshot`. |
| **Contact** | A candidate owner of a repo with source, confidence and evidence, `github_repo_contact`. |
| **Identity link** | A GitHub user (instance + user id + login) mapped to a verified email, `github_identity_link`. |
| **Policy** | A notification rule: `DIGEST`, `NON_DECREASE`, `NEW_CRITICAL`. |
| **Oversight recipients** | In SecMan: every enabled user holding ADMIN or SECCHAMPION. In standalone secman_source: the `--unowned-recipient` address. |

### 1.1 Modes of operation

| Mode | Collects | Resolves owners | Sends mail | Unowned repos go to |
|---|---|---|---|---|
| SecMan (backend reaches GitHub) | scheduler, webhooks, manual job | SecMan | SecMan, manual CLI/MCP command | ADMIN + SECCHAMPION users |
| SecMan + edge collector | secman_source `collect --submit` | SecMan | SecMan, manual CLI/MCP command | ADMIN + SECCHAMPION users |
| secman_source standalone | secman_source `collect` (cron/timer) | secman_source | secman_source `notify` (manual) | `--unowned-recipient` |

### 1.2 Supported GitHub deployments

| Deployment | API base URL | Notes |
|---|---|---|
| github.com (Free/Team/Enterprise Cloud) | `https://api.github.com` (default) | |
| Enterprise Cloud with Managed Users | `https://api.github.com` | Logins like `jdoe_corp`; SCIM is the best identity source |
| GHE.com data residency | `https://api.<tenant>.ghe.com` | Web host `<tenant>.ghe.com` (already handled by `GithubRepoImportService.githubInstance`) |
| GitHub Enterprise Server | `https://<host>/api/v3` | Usually on a private address; host must be in `secman.github.private-api-hosts`. All endpoints used here exist on GHES 3.19–3.21 |

All use the same REST paths and `X-GitHub-Api-Version: 2022-11-28`.

---

## 2. GitHub App setup (per instance)

**Repository permissions** (read-only):

| Permission | Used for | Endpoints |
|---|---|---|
| Metadata | repo list, collaborators, custom property values | `/installation/repositories`, `/repos/{o}/{r}/collaborators`, `/repos/{o}/{r}/properties/values` |
| Dependabot alerts | counts and detail | `/orgs/{org}/dependabot/alerts`, `/repos/{o}/{r}/dependabot/alerts` |
| Contents | CODEOWNERS, commit history | `/repos/{o}/{r}/contents/{path}`, `/repos/{o}/{r}/codeowners/errors`, `/repos/{o}/{r}/commits` |
| Administration | teams with access, "alerts enabled?" check | `/repos/{o}/{r}/teams`, `/repos/{o}/{r}/vulnerability-alerts` |

**Organization permissions** (read-only):

| Permission | Used for | Endpoints |
|---|---|---|
| Members | team maintainers; SCIM users on GHEC | `/orgs/{org}/teams/{team}/members?role=maintainer`, `/scim/v2/organizations/{org}/Users` (GHEC only) |

Source: GitHub's server-to-server permission data (`github/docs` →
`src/github-apps/data/{fpt,ghec,ghes-3.19..3.21}-2022-11-28/server-to-server-permissions.json`).

Only Metadata + Dependabot alerts are required for counts. The others improve owner resolution;
the connection test lists what is missing. For **webhooks** (Phase 5) also subscribe the App to
the events in §9 and set a webhook secret. Client ID and client secret are not used.

If your org uses a **custom property for the owner** (preferred, §5.2), create it at org level
(Settings → Repository → Custom properties), e.g. `owner-email`, type *text*, and optionally make
it required. The App reads it with Metadata: read; no extra permission.

---

## 3. Data model (SecMan)

New migrations start at V321. Apply order: V321 connections, V322 import runs and lease, V323 contacts and identity links, V324 outbox, V325 webhook deliveries. Every new entity uses `@GeneratedValue(strategy = GenerationType.IDENTITY)`.

### 3.1 `github_app_config` (connection), extended in V321

| Column | New | Meaning |
|---|---|---|
| `id`, `app_id`, `private_key_pem` (encrypted), `installation_id?`, `organization?`, `api_base_url?`, `is_active` | | as today; `is_active` = enabled, several may be true |
| `display_name` | ✓ | label in UI and mails |
| `instance_host` | ✓ | derived from `api_base_url` on save |
| `allowed_organizations` | ✓ | optional comma list; empty = every installation |
| `owner_discovery_enabled` | ✓ | run owner resolution for this connection |
| `webhook_secret` | ✓ | encrypted, masked like the key (Phase 5) |

`installation_id`/`organization` stay as pins (backward compatible). Unique `(instance_host, app_id)`.

### 3.2 `github_repository`, extended in V321

| Column | New | Meaning |
|---|---|---|
| `github_connection_id`, `installation_id` | ✓ | where the repo was last seen |
| `critical_count`, `high_count` | | as today |
| `medium_count`, `low_count` | ✓ | |
| `alerts_status` | ✓ | `OK`, `DISABLED`, `FORBIDDEN`, `ERROR`, `UNKNOWN` |
| `last_alerts_ok_at` | ✓ | counts are as of this time |
| `last_import_error` | ✓ | short, sanitised, no response body |
| `last_seen_at`, `removed_at` | ✓ | removal only after a complete listing |
| `visibility`, `default_branch`, `pushed_at` | ✓ | |
| `source` | ✓ | `APP`, `WEBHOOK`, `COLLECTOR` (last writer) |
| `owner_email` | | kept; the **manual override** (`MANUAL` contact) |

### 3.3 `github_repo_finding_snapshot`: add `medium_count`, `low_count`; written only on `OK`.

### 3.4 `github_repo_dependabot_alert`: unique `(github_repository_id, alert_number)`, add `first_seen_at`;
upsert open alerts, delete closed ones, touch nothing on a non-OK read.

### 3.5 `github_repo_contact` (V323)

| Column | Meaning |
|---|---|
| `github_repository_id` | FK, cascade delete |
| `email` | not null, default `''`; lower-case; empty while only the login is known |
| `github_login` (not null, default `''`), `github_user_id` | when the candidate is a GitHub user |
| `source` | `MANUAL`, `CUSTOM_PROPERTY`, `APP_REGISTER`, `CODEOWNERS`, `REPO_ADMIN`, `COMMIT_ACTIVITY`, `ORG_MAPPING` |
| `confidence` | `AUTHORITATIVE` > `HIGH` > `MEDIUM` (there is no LOW: decision 3) |
| `evidence_key`, `evidence` | stable machine key (used by the test vectors) and human text, e.g. `codeowners.catch_all` / `CODEOWNERS line 4 (*)` |
| `status` | `SUGGESTED`, `CONFIRMED`, `REJECTED` |
| `decided_by`, `decided_at`, `first_seen_at`, `last_seen_at` | |

Unique `(github_repository_id, source, email, github_login)` (empty strings instead of NULL so a
plain MariaDB unique key works). `REJECTED` survives rediscovery. `CONFIRMED` counts as `AUTHORITATIVE`.

### 3.6 `github_identity_link` (V323)

| Column | Meaning |
|---|---|
| `github_instance`, `github_login`, `source` (unique triple), `github_user_id?` | one row per login and source so the resolver can apply OAUTH > MANUAL > SCIM > SIGNED_COMMIT; the id is known for OAUTH and signed-commit links only and survives login renames there (implemented in V323; manual and SCIM entries carry a login only) |
| `email` | verified corporate address |
| `user_id` | FK → `users.id` when known |
| `source` | `OAUTH`, `MANUAL`, `SCIM`, `SIGNED_COMMIT` |
| `updated_at` | |

Only verified sources exist (decision 3). Unverified commit or profile emails are never stored.

### 3.7 `github_import_run`, `github_import_lease` (V322)

`github_import_run`: `trigger` (`SCHEDULER`/`WEBHOOK`/`UI`/`CLI`/`MCP`/`COLLECTOR`), `actor`, times,
`status` (`RUNNING`/`SUCCESS`/`PARTIAL`/`FAILURE`), `repos_seen`, `repos_ok`, `repos_failed`,
`repos_removed`, `alerts_open`, `rate_limited`, `errors` (JSON, ≤ 200 sanitised entries).

`github_import_lease`: one row; acquire with
`UPDATE … SET holder=?, locked_until=now+ttl WHERE name='github-import' AND locked_until < now`.
Renew during the run, release in `finally`; TTL 2 h frees a crashed pod's lease.

### 3.8 `github_repo_notification` (V324, outbox)

`event_key` (unique; SHA-256 of `policy | recipient | period | sorted repo ids | content hash`),
`policy`, `period` (`2026-W51` for DIGEST/NON_DECREASE, the send's run id for NEW_CRITICAL),
`recipient`, `kind` (`OWNER`/`OVERSIGHT`), `repo_ids`, `status` (`PENDING`/`SENT`/`FAILED`/`REJECTED_DOMAIN`),
`attempts`, `last_attempt_at`, `sent_at`, `detail`, `actor`, `send_id`.
Reserve with `INSERT IGNORE`, commit, send outside the transaction, mark: the pattern of
`OwnerMailDeliveryService`.

### 3.9 `github_webhook_delivery` (V325, Phase 5)

`delivery_id` (unique), `connection_id`, `event`, `action`, `received_at`, `status`
(`QUEUED`/`DONE`/`IGNORED`/`FAILED`), `repo_github_id`. Rows older than 7 days are deleted.

---

## 4. Import

### 4.1 Algorithm

```
for connection in enabled connections:
    validate api base (https, host allowlist, private-host opt-in)        # this connection only
    installations = GET /app/installations, filtered by pin / allowed_organizations
    for installation:
        token = installation token (cache per (connection, installation), refresh 5 min early)
        repos = GET /installation/repositories (paged, ETag)              # remember: listing complete?
        if org installation:
            alerts = stream GET /orgs/{org}/dependabot/alerts?state=open&per_page=100
                     (Link rel=next, same host only), grouped by repository.id
            org endpoint 403/404 -> per-repo mode
        for repo: result = alerts[repo.id] or per-repo GET /repos/{o}/{r}/dependabot/alerts?state=open
                  classify (4.2); RATE_LIMITED -> stop installation, run PARTIAL
                  persist(repo, result)   # short @Transactional via self proxy, DeadlockRetry
        if listing complete: mark repos of this installation that were not listed as removed
```

- A repo absent from the org stream has 0 open alerts or alerts disabled. With Administration:
  read, `GET /repos/{o}/{r}/vulnerability-alerts` (204 enabled, 404 disabled) is checked at most
  every `status-refresh-days` per repo; without it, status is `OK` with 0 counts.
- **OK**: update counts and metadata, `last_alerts_ok_at`, upsert alerts, delete closed, snapshot.
- **Not OK**: update metadata, `alerts_status`, `last_import_error`; keep counts, alerts, snapshots.
- Rate-limit budget: stop an installation when `x-ratelimit-remaining` < `rate-limit-reserve`.
- No HTTP inside a transaction. The run row is updated in its own short transactions.

### 4.2 Response classification (normative, both implementations)

| Response | Class |
|---|---|
| 2xx | OK |
| 429; 403 with `x-ratelimit-remaining: 0`; 403 with `retry-after` | RATE_LIMITED (honour `retry-after` once, ≤ 30 s, otherwise stop) |
| 404; 403 whose message says Dependabot alerts are disabled | DISABLED |
| other 403 | FORBIDDEN |
| 5xx, timeout, malformed body | ERROR (one retry with backoff) |

### 4.3 Webhook-triggered refresh

A queued webhook (§9) triggers a single-repo refresh through the same `persist` path, holding the
lease only for that repo's short write (repo-level row lock as today), not the run lease.

### 4.4 Pagination and URL safety (normative)

A `Link` next URL is followed only if scheme, host and port equal the connection's API base.
Owner and repo names must match `^[A-Za-z0-9][A-Za-z0-9_-]*$` and `^[A-Za-z0-9_.-]+$` (not `.`/`..`)
and are URL-encoded. Redirects are not followed.

---

## 5. Owner resolution (normative, both implementations)

### 5.1 Overview

Runs after each import for repos that are new, have a newer `pushed_at`, or whose contacts are
older than `owner-discovery.refresh-days` (default 7), and on demand. It never changes `MANUAL`,
`CONFIRMED` or `REJECTED` rows. Only HIGH and MEDIUM inferences exist (decision 3).

### 5.2 Step 1: the custom property (preferred, may not exist)

```
values = GET /repos/{o}/{r}/properties/values            # Metadata: read
for name in custom-property-names (default: owner-email, security-contact), in order:
    v = values[name]; split on ',' or ';'; trim; lower-case; keep valid addresses (max 3)
    if any: contacts += CUSTOM_PROPERTY/AUTHORITATIVE, evidence "custom property <name>"; stop
```

| Situation | Behaviour |
|---|---|
| Property defined and holds ≥ 1 valid address | **Decisive**: these addresses are the recipients. The inference chain still runs, but only to show candidates in the UI. |
| Property defined but empty, or all values invalid | Treated as absent; repo flagged `property_invalid` in the oversight mail so someone fixes it |
| Property not defined in the org (empty response or 404) | Inference chain decides (5.3). No error. |
| Endpoint 403 | Inference chain decides; connection test reports the missing permission |
| A MANUAL owner or a CONFIRMED contact exists | MANUAL/CONFIRMED wins over the property (a human decided) |
| Property addresses rejected by the domain filter | Repo goes to oversight (no fallback to inferred contacts, the org rule stands) |

### 5.3 Step 2: inference chain (when no usable property exists)

| Order | Source | How | Confidence |
|---|---|---|---|
| 1 | MANUAL | `github_repository.owner_email`, confirmed contacts | AUTHORITATIVE |
| 2 | APP_REGISTER | `application_register.github_repository_url` normalised equal to the repo URL → `business_owner`, `application_manager` when they are valid addresses or resolve to a SecMan user (standalone: an optional `--app-register` CSV) | HIGH |
| 3 | CODEOWNERS | first of `.github/CODEOWNERS`, `CODEOWNERS`, `docs/CODEOWNERS` on the default branch; owners of the **last catch-all rule** (`*`, `/*`, `/**`, `**`); without one, the two owners appearing on most rules. Email entries → as is. `@login` → identity (5.4). `@org/team` → team maintainers → identity | HIGH for email entries and verified logins; MEDIUM for team maintainers |
| 4 | REPO_ADMIN | direct collaborators with `permission=admin`; teams with `admin` or `maintain` → maintainers; each → identity | MEDIUM |
| 5 | COMMIT_ACTIVITY | `GET /repos/{o}/{r}/commits?sha=<default>&since=<now-180d>&per_page=100`, at most 3 pages. Count a commit for a person only if their identity is **verified** (5.4). Exclude bots (`[bot]` suffix, `type == Bot`, configured bot logins), `noreply@github.com`, `*@users.noreply.github.com`, `web-flow`. Score = Σ 0.5^(age_days/90). Keep the top 2 with ≥ 3 commits | MEDIUM |
| 6 | ORG_MAPPING | existing `github_owner_email_mapping` for the repo owner login | MEDIUM |

Removed compared with revision 1: unverified commit emails and public profile emails (LOW).
The existing manual command `manage-github-owner-mappings discover` stays: an admin runs it
deliberately and its result becomes an ORG_MAPPING row.

### 5.4 Identity: GitHub login → verified email

First hit wins and is cached in `github_identity_link`:

1. **OAUTH** (SecMan only): stored when a user signs in to SecMan with a GitHub identity provider
   (`OAuthService` stores instance, GitHub user id, login and the SecMan user).
2. **MANUAL**: admin entry or CSV (`instance,login,email`); standalone: `--identities FILE`.
3. **SCIM** (GHEC orgs with SAML + SCIM, and EMU): `GET /scim/v2/organizations/{org}/Users`
   (Members: read). Match `userName`/`emails` to the login; on EMU the login is the normalised
   SCIM `userName` + `_<shortcode>`. Verify the rule in a pilot tenant before relying on it.
4. **SIGNED_COMMIT**: a commit whose `commit.verification.verified` is `true` and
   `verification.reason == "valid"` proves that the **committer** account owns the commit's
   committer email (GitHub only marks a signature valid when the key belongs to the account and
   the email is one of its verified emails). Link `committer.login` ↔ `commit.committer.email`.
   The author is counted only when author login == committer login.

Every resulting email must pass `trusted-email-domains` when that list is set; otherwise the
identity is ignored (not stored).

### 5.5 Recipient selection

```
if MANUAL or CONFIRMED contacts exist:     recipients = those
elif usable CUSTOM_PROPERTY (5.2):         recipients = property addresses
else:                                      recipients = non-rejected contacts at the highest present level
recipients = valid addresses, deduplicated, at most 3
recipients = recipients ∩ allowedDomains   (per-call flag)  ∩ server ceiling (if configured)
repo is UNOWNED when recipients is empty   -> oversight mail
```

`allowedDomains` matches the exact domain after `@`; subdomains must be listed explicitly.

---

## 6. Notifications (manual only)

There is **no notification scheduler** (decision 2). Mails go out only through:
CLI `notify-github-repo-owners`, CLI `alert-github-repo-owners` (existing), MCP
`send_github_repo_notifications`, MCP `send_github_repo_alerts` (existing), or the UI button
(same endpoint). Every call can be previewed first with identical selection.

### 6.1 Policies

| Policy | Selects | Owner mail |
|---|---|---|
| `DIGEST` | repos with open alerts ≥ `minSeverity` (default `HIGH`) | per repo: counts by severity, change since the previous DIGEST, oldest open critical (days), link to the repo's Dependabot page, top 10 alerts; a "not improving for N days" section from NON_DECREASE |
| `NON_DECREASE` | existing 30-day rule (`current ≥ baseline`, baseline = newest OK snapshot ≥ N days old) | existing template, now escaped |
| `NEW_CRITICAL` | critical alerts with `first_seen_at` after the previous successful NEW_CRITICAL send | short list |

All policies skip archived repos, removed repos, repos with an active `github_repo_alert_exception`
and repos whose `alerts_status` is not `OK` (those are listed in the oversight mail).

### 6.2 Oversight mail (decision 4)

Sent in the same command to every **enabled** user with ADMIN or SECCHAMPION
(`UserRepository.findByRolesContainingAny`) whose address passes the domain filter. Content:

- unowned repos with their best SUGGESTED candidate and a link to confirm it in SecMan;
- repos whose recipients were all rejected by the domain filter (domains only);
- repos with `property_invalid`;
- repos not decreasing for `escalate-after-days` (default 60);
- repos with alert status `DISABLED`/`FORBIDDEN`/`ERROR`.

If no ADMIN/SECCHAMPION address passes the filter, the command reports `oversightUndeliverable`
and exits non-zero (CLI exit 1) so the gap is visible.

### 6.3 Send steps

1. Select repos (paged), compute recipients (5.5), group per recipient; build the oversight list.
2. **Dry run stops here** and returns the full plan.
3. Reserve outbox rows (`INSERT IGNORE` on `event_key`); an identical send in the same period
   reserves nothing and sends nothing (`alreadySent`).
4. Send outside the transaction; mark `SENT`/`FAILED`.
5. `retryFailed=true` resends `FAILED` rows of the policy's current period (max 5 attempts).
6. Log actor, policy, counts and recipient domains; return the summary.

### 6.4 Templates

`email-templates/github-repo-digest.{html,txt}`, `github-repo-new-critical.{html,txt}`,
`github-repo-oversight.{html,txt}`, rendered with `EmailTemplateRenderer`. Every value is
HTML-escaped; links are rendered only for `https://<instance host>/…` and the SecMan base URL.
secman_source ships byte-identical text templates (§12 parity test compares them).

---

## 7. Interfaces

### 7.1 REST

All `@Secured`. Existing endpoints keep their shape; new fields are additive.

| # | Endpoint | Method | Roles | Purpose |
|---|---|---|---|---|
| R1 | `/api/github-config` | GET | ADMIN | list connections (keys masked) |
| R2 | `/api/github-config/{id}` | GET | ADMIN | one connection |
| R3 | `/api/github-config` | POST | ADMIN | create (with private key) |
| R4 | `/api/github-config/{id}` | PUT | ADMIN | update; mask keeps the stored key |
| R5 | `/api/github-config/{id}` | DELETE | ADMIN | delete |
| R6 | `/api/github-config/{id}/enable`, `/disable` (replaces `/activate`, which stays as an alias) | POST | ADMIN | toggle |
| R7 | `/api/github-config/{id}/test` | POST | ADMIN | installations, granted and missing permissions |
| R8 | `/api/github/import/jobs` | POST | ADMIN, VULN | start import → 202 `{runId}`; 409 `{runningRunId}` |
| R9 | `/api/github/import/runs`, `/{id}` | GET | ADMIN, VULN, SECCHAMPION | run history, detail |
| R10 | `/api/github/import` (existing) | POST | ADMIN, VULN | synchronous, through the lease |
| R11 | `/api/github/repositories` | GET | ADMIN, VULN, SECCHAMPION | paged; filters `instance`, `status`, `unowned`, `minSeverity`, `q` |
| R12 | `/api/github/repositories/{id}` | GET | ADMIN, VULN, SECCHAMPION | detail incl. recipients |
| R13 | `/api/github/repositories/{id}/alerts` (existing) | GET | ADMIN, VULN, SECCHAMPION | open alerts |
| R14 | `/api/github/repositories/{id}/owner-email` (existing) | PUT | ADMIN, VULN | manual override |
| R15 | `/api/github/summary` | GET | ADMIN, VULN, SECCHAMPION | totals per instance/severity, unowned, last run |
| R16 | `/api/github/repo-alert-exceptions` (existing) | GET/POST | read +SECCHAMPION; write ADMIN, VULN | exceptions |
| R17 | `/api/github/repo-alert-exceptions/{id}` (existing) | DELETE | ADMIN, VULN | |
| R18 | `/api/github/owner-email-mappings[/{id}]` (existing) | GET/POST/PUT/DELETE | read +SECCHAMPION; write ADMIN, VULN | org mappings |
| R19 | `/api/github/owner-email-mappings/upload-csv` (existing) | POST | ADMIN, VULN | CSV |
| R20 | `/api/github/owner-email-mappings/discover` (existing) | POST | ADMIN, VULN | public-email discovery (manual) |
| R21 | `/api/github/owner-discovery/jobs` | POST | ADMIN, VULN | `{dryRun, repositoryIds?}` |
| R22 | `/api/github/repositories/{id}/contacts` | GET | ADMIN, VULN, SECCHAMPION | candidates + evidence |
| R23 | `/api/github/repositories/{id}/contacts/{cid}/confirm`, `/reject` | POST | ADMIN, VULN, SECCHAMPION | decision, audited |
| R24 | `/api/github/identity-links[/{id}]` | GET/POST/DELETE | ADMIN | identity links |
| R25 | `/api/github/identity-links/upload-csv` | POST | ADMIN | `instance,login,email` |
| R26 | `/api/github/notifications/preview` | POST | ADMIN, VULN, SECCHAMPION | `{policy, minSeverity?, allowedDomains?, onlyRepositoryId?}` |
| R27 | `/api/github/notifications/send` | POST | ADMIN, SECCHAMPION | same + `{retryFailed?, force?}` |
| R28 | `/api/github/notifications` | GET | ADMIN, VULN, SECCHAMPION | outbox log (paged) |
| R29 | `/api/cli/github-repo-alerts/send` (existing) | POST | ADMIN | NON_DECREASE, gains `allowedDomains` |
| R30 | `/api/github/webhooks/deliveries` | GET | ADMIN | recent deliveries |
| R31 | `/api/integrations/v1/dependabot-snapshots` | POST | assigned service user (collector) | Phase 7 |
| R32 | `/api/integrations/v1/dependabot-collectors` | GET | ADMIN | registered collectors, last submission |
| R33 | `/api/public/github/webhooks/{connectionId}` | POST | public, HMAC | GitHub only (§9) |

### 7.2 MCP (decision 11: every function above has a tool)

All tools require user delegation (`X-MCP-User-Email`); each needs `McpToolPermissions.LISTING`,
`.CALLING` and a `McpToolGuards` role check identical to the REST roles. API-key permission:
reads `VULNERABILITIES_READ`, connection reads `INTEGRATIONS_READ`, all writes
`INTEGRATIONS_WRITE`, sends `NOTIFICATIONS_SEND`. The six existing tools that write under
`VULNERABILITIES_READ` accept either permission for one release, then require `INTEGRATIONS_WRITE`
(announce in `docs/MCP.md`).

| REST | Tool | Arguments |
|---|---|---|
| R1, R2 | `list_github_connections`, `get_github_connection` | `{}` / `{id}` |
| R3 | — (exception, see below) | |
| R4 | `update_github_connection` | `{id, displayName?, apiBaseUrl?, allowedOrganizations?, installationId?, organization?, ownerDiscoveryEnabled?}` (no key, no secret) |
| R5 | `delete_github_connection` | `{id, confirm: true}` |
| R6 | `set_github_connection_enabled` | `{id, enabled}` |
| R7 | `test_github_connection` | `{id}` |
| R8, R10 | `import_github_repos` (existing, now async) | `{wait?: boolean, timeoutSeconds?}` → run |
| R9 | `list_github_import_runs`, `get_github_import_run` | `{page,size}` / `{runId?}` |
| R11, R12 | `list_github_repositories`, `get_github_repository` | filters, paging / `{id}` |
| R13 | `list_github_repo_alerts` | `{repositoryId, severity?}` |
| R14 | `set_github_repo_owner_email` | `{repositoryId, ownerEmail \| null}` |
| R15 | `get_github_summary` | `{}` |
| R16, R17 | `list_/create_/delete_github_repo_alert_exception` | `{repositoryId?}` / `{repositoryId, reason, expirationDate?}` / `{id}` |
| R18 | `list_/create_/delete_github_owner_email_mapping` (existing), `update_github_owner_email_mapping` | |
| R19 | `import_github_owner_email_mappings` | `{rows: [{owner, email}]}` (≤ 1000) |
| R20 | `discover_github_owner_email_mappings` (existing) | `{dryRun?}` |
| R21 | `run_github_owner_discovery` | `{dryRun?, repositoryIds?}` |
| R22, R23 | `list_github_repo_contacts`, `confirm_github_repo_contact`, `reject_github_repo_contact` | `{repositoryId}` / `{repositoryId, contactId}` |
| R24, R25 | `list_/create_/delete_github_identity_link`, `import_github_identity_links` | `{rows: [{instance, login, email}]}` |
| R26 | `preview_github_repo_notifications` | `{policy, minSeverity?, allowedDomains?, onlyRepositoryId?}` |
| R27 | `send_github_repo_notifications` | same + `{retryFailed?, force?, confirm: true}` |
| R28 | `list_github_repo_notifications` | `{policy?, status?, page, size}` |
| R29 | `send_github_repo_alerts` (existing) | adds `allowedDomains?` |
| R30 | `list_github_webhook_deliveries` | `{page,size}` |
| R31 | `submit_github_dependabot_snapshot` | snapshot DTO (ADMIN only; same validation as R31) |
| R32 | `list_github_collectors` | `{}` |
| R33 | — | called by GitHub only; not a user function |

**Exception (to confirm):** creating a connection or setting a private key/webhook secret is not
offered over MCP, because the key would pass through the AI client's context and logs (A02).
`update_github_connection` therefore has no key field; R3 stays UI/REST.

### 7.3 CLI (`./scripts/secman`)

| Command | Purpose |
|---|---|
| `import-github-repos [--wait] [--timeout 30m]` | start an import job |
| `github-import-runs [--id N]` | run history |
| `list-github-repos [--instance H] [--unowned] [--min-severity high] [--format table\|json]` | inventory |
| `github-owner-discovery [--dry-run] [--repo owner/name]` | owner resolution |
| `github-repo-contacts --repo owner/name [confirm\|reject --contact ID]` | review candidates |
| `manage-github-identities add\|list\|remove\|import --file links.csv` | identity links |
| `manage-github-owner-mappings …` (existing) | org mappings |
| `notify-github-repo-owners --policy digest\|non-decrease\|new-critical [--dry-run] [--allowed-domains a.example,b.example] [--min-severity high] [--retry-failed] [--repo owner/name]` | **the** manual notification command |
| `alert-github-repo-owners [--allowed-domains …]` (existing) | NON_DECREASE |
| `github-exceptions add\|list\|remove` | alert exceptions |

Exit codes: 0 success, 1 failure/partial failure/oversight undeliverable, 2 usage error.

### 7.4 UI

`/admin/github-config`: connections with installations, missing permissions, webhook status.
`/github-repos` tabs: Repositories, Unowned, Contacts review, Owner email mappings, Identity links,
Import runs, Notifications (preview with an allowed-domains field, send, log), Webhook deliveries.
RBAC in the UI mirrors the controller; the controller is the boundary.

---

## 8. Configuration (SecMan)

| Key | Env | Default | Meaning |
|---|---|---|---|
| `secman.github.allowed-api-hosts` | `SECMAN_GITHUB_ALLOWED_API_HOSTS` | `api.github.com` | exact API hosts |
| `secman.github.private-api-hosts` | `SECMAN_GITHUB_PRIVATE_API_HOSTS` | empty | hosts that may resolve privately (GHES) |
| `secman.github.import.enabled` | `SECMAN_GITHUB_IMPORT_ENABLED` | `false` | import scheduler |
| `secman.github.import.cron` | `SECMAN_GITHUB_IMPORT_CRON` | `0 40 5 * * ?` | |
| `secman.github.import.rate-limit-reserve` | | `500` | |
| `secman.github.import.lease-ttl` | | `2h` | |
| `secman.github.import.status-refresh-days` | | `7` | |
| `secman.github.owner-discovery.enabled` | `SECMAN_GITHUB_OWNER_DISCOVERY_ENABLED` | `false` | resolve after import |
| `secman.github.owner-discovery.custom-property-names` | `SECMAN_GITHUB_OWNER_PROPERTIES` | `owner-email,security-contact` | |
| `secman.github.owner-discovery.trusted-email-domains` | `SECMAN_GITHUB_TRUSTED_EMAIL_DOMAINS` | empty (any) | filter for identity emails |
| `secman.github.owner-discovery.commit-lookback-days` | | `180` | |
| `secman.github.owner-discovery.max-commit-pages` | | `3` | |
| `secman.github.owner-discovery.bot-logins` | | `dependabot,renovate,github-actions` | extra bot logins |
| `secman.github.owner-discovery.refresh-days` | | `7` | |
| `secman.github.notify.allowed-recipient-domains` | `SECMAN_GITHUB_NOTIFY_ALLOWED_DOMAINS` | empty (no ceiling) | optional server ceiling; intersected with the per-call flag |
| `secman.github.notify.min-severity` | | `HIGH` | default for DIGEST |
| `secman.github.notify.non-decrease-days` | | `30` | |
| `secman.github.notify.escalate-after-days` | | `60` | |
| `secman.github.notify.max-repos-per-mail` | | `100` | rest is linked |
| `secman.github.webhooks.enabled` | `SECMAN_GITHUB_WEBHOOKS_ENABLED` | `false` | endpoint answers 404 when off |
| `secman.github.webhooks.max-body-bytes` | | `1048576` | |

No notification schedule exists. Keys and secrets are entered in the UI, never in config.

---

## 9. Webhooks (Phase 5)

- `POST /api/public/github/webhooks/{connectionId}`, `IS_ANONYMOUS` by explicit decision: GitHub
  cannot authenticate otherwise; the HMAC is the control. Off unless `webhooks.enabled`.
- Before parsing: reject body > limit, missing `X-Hub-Signature-256`, unknown or disabled
  connection, or signature mismatch (`MessageDigest.isEqual`) → 401, nothing stored.
- Dedupe on `X-GitHub-Delivery`; unknown events → `IGNORED`.
- Events: `dependabot_alert` (created, reopened, fixed, dismissed, auto_dismissed,
  auto_reopened, reintroduced), `repository` (archived, unarchived, renamed, transferred,
  deleted), `installation_repositories` (added, removed), `custom_property_values`.
- The handler only enqueues "refresh repo X"; a worker reads GitHub with the installation token.
  The webhook body is never trusted for counts or owners.
- GitHub side: App settings → Webhook URL `https://<secman>/api/public/github/webhooks/<id>`,
  secret = the value stored on the connection, subscribe to the events above.
  For GHES on an internal network the SecMan URL must be reachable from GHES.

---

## 10. Edge collector (Phase 7)

`POST /api/integrations/v1/dependabot-snapshots`, same auth as `POST /runs` (assigned service user,
scanner kind `DEPENDABOT_COLLECTOR`, bound to one instance). Payload and limits: see the secman_source
design §6 and `docs/contracts/dependabot-snapshot-v1.json`. The backend validates the instance
against the scanner, persists through §4 `persist`, treats `ownerEvidence` as input to §5 (verified
identities only; evidence from the collector is re-checked against the same rules), and records a
run with trigger `COLLECTOR`.

---

## 11. Security notes (OWASP)

| Category | Control |
|---|---|
| A01 | Every endpoint `@Secured` as in §7.1; MCP LISTING + CALLING + guard; collector bound to its scanner and instance |
| A02 | Keys and webhook secrets encrypted and masked, not offered over MCP; https only |
| A03 | Bound parameters; every mail value escaped; CSV via existing parser pattern; CR/LF stripped in logs |
| A04 | Paging at the query; no LOW inference; manual send with preview; outbox dedupe; recipient cap 3 per repo |
| A05 | GitHub response bodies never returned or stored |
| A07 | Commit metadata never proves identity; only signature-verified commits, OAuth, SCIM and manual links |
| A08 | Webhook HMAC before parsing; collector payload into explicit DTOs with size limits |
| A09 | Imports, contact decisions, identity-link changes and sends logged with actor, target, outcome; recipient domains only |
| A10 | `OutboundUrlPolicy` with allowlist and private-host opt-in; `Link` host pinning; no redirects |

---

## 12. Testing

| Level | What |
|---|---|
| Vectors | `GithubOwnerResolutionVectorsTest` runs every case in `github-owner-resolution-v1.json`; secman_source runs the same file |
| Unit | classifier (§4.2 table as parameterized test), link pinning, name validation, CODEOWNERS parser, signed-commit filter, scoring, recipient selection, domain filter, event keys, template escaping, template parity with secman_source |
| Service | OK/DISABLED/RATE_LIMITED mixes; removal only after complete listing; `first_seen_at` kept; NEW_CRITICAL window; dry run equals send; oversight recipients = enabled ADMIN/SECCHAMPION |
| Integration (disposable MariaDB) | V321–V325; lease with two threads; outbox `INSERT IGNORE`; paged queries |
| Controller / MCP | RBAC matrix for R1–R32 and every tool in §7.2; masked secrets; 409 on held lease |
| CLI | `:cli:test` for all commands and exit codes |
| Frontend | pure logic in `.ts` with `node:test` |
| E2E | `scripts/test/test-e2e-github-dependabot.sh`, `test-e2e-mcp-github-dependabot.sh`, `test-e2e-github-webhooks.sh` against `scripts/test/github-api-stub.py` and `scripts/test/smtp-sink.py` through `run-isolated-e2e.sh`; skill `/github-dependabot-e2e` in both skill trees |

The stub serves HTTPS with a certificate generated at test start; the test passes the trust store
to the isolated backend. No test uses real GitHub or real mail.

---

## 13. Operations runbook

**Enable for a tenant**
1. Create the App (§2), install it, optionally define the `owner-email` custom property.
2. Add the API host to `SECMAN_GITHUB_ALLOWED_API_HOSTS` (GHES on a private network also to
   `SECMAN_GITHUB_PRIVATE_API_HOSTS`); restart.
3. Admin → GitHub App → add connection → Test; fix missing permissions.
4. `./scripts/secman import-github-repos --wait`; check Import runs.
5. Enable `SECMAN_GITHUB_IMPORT_ENABLED` and `SECMAN_GITHUB_OWNER_DISCOVERY_ENABLED`.
6. Optional: webhooks (§9), `SECMAN_GITHUB_WEBHOOKS_ENABLED=true`.
7. Review the Unowned tab; confirm candidates; add identity links.
8. `notify-github-repo-owners --policy digest --dry-run --allowed-domains corp.example`, check, then
   send without `--dry-run`.

**Troubleshooting**

| Symptom | Check |
|---|---|
| Run `PARTIAL`, `rate_limited` | another consumer shares the App budget; move the cron or lower the reserve |
| Repo `FORBIDDEN` | App lacks Dependabot alerts on that repo/org, or the installation excludes it |
| Repo `DISABLED` | Dependabot alerts are off in repo or org settings |
| Many repos removed | an installation lost access (removal happens only after a complete listing) |
| Repo unowned although people commit | their commits are unsigned and they have no OAuth/SCIM/manual link: add an identity link or the custom property |
| Owner mail missing | Notifications log: `REJECTED_DOMAIN`, `FAILED` (then `--retry-failed`) or `alreadySent` |
| Oversight undeliverable | no enabled ADMIN/SECCHAMPION with an address inside `--allowed-domains` |
| Webhook 401 | secret mismatch between GitHub App settings and the connection |
