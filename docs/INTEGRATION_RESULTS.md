# Central integration results

SecMan is the system of record for security scanner output. GitHub AI Check
(`secman_ai_github`), Visual Check (`secman_visual_check`), and Web Check
(`secman_web_check`) share the version-1 interface described here.

## Contract

Base path: `/api/integrations/v1`.

| Operation | REST | MCP |
|---|---|---|
| Discover assigned subjects | `GET /scanners/{id}/subjects` | `list_integration_subjects` |
| Read one subject | `GET /subjects/{id}` | - |
| Server limits and supported sources/modes | `GET /capabilities` | - |
| Submit one terminal snapshot | `POST /runs` | `submit_integration_run` |
| Health summary | `GET /summary` | `get_integration_summary` |
| Current findings | `GET /findings[/{id}]` | `list_integration_findings`, `get_integration_finding` |
| Run history | `GET /runs[/{id}]` | `list_integration_runs`, `get_integration_run` |
| Web exposure summary | `GET /web-exposure/summary` | `get_web_exposure_summary` |
| Web exposure observations | `GET /web-exposures` | `list_web_exposures` |
| Web software components | `GET /web-components` | `list_web_components` |

Every MCP tool requires delegated identity. Writes require
`INTEGRATIONS_WRITE`; the read tools require `INTEGRATIONS_READ`. REST and MCP
delegate to the same services, so asset access is identical on both transports.
The three web-inventory reads additionally require `ADMIN`, `VULN`, or
`SECCHAMPION`. SecMan has no SOAP integration boundary; adding a second transport
without a concrete consumer would duplicate authentication and authorization logic,
so scanner integrations use the existing REST and MCP contracts.

The canonical request fixture is `docs/contracts/integration-run-v1.json`. The
three checker repositories keep an exact copy under `tests/fixtures/`; verify all
clients with:

```bash
./scripts/check-integration-contract.sh --run
```

The mirrored `/integration-contract-test` skill documents the complete gate for
Claude Code and Codex. CI accepts immutable 40-character extension revisions
through `.github/workflows/integration-contract.yml`.

## Single-subject lookup, capabilities and paging

- `GET /api/integrations/v1/subjects/{id}` returns one `IntegrationSubjectDto` with the same
  stored-record asset scope as the listing and 404 outside it. Clients that already know the
  subject ID (queued deliveries, `--secman-target`) use it instead of paging through every
  subject. It does not check the scanner: the client compares `scannerId` itself.
- `GET /api/integrations/v1/capabilities` (any authenticated caller, no data) returns
  `{contractVersion, maxFindingsPerRun, maxComponentsPerRun, maxAttachmentsPerFinding,
  maxAttachmentBytes, maxEvidenceBytesPerRun, maxPageSize, sources[], directModes[]}`. The
  numbers come from the same constants the validator enforces. They let a client refuse a
  request early; they never replace server validation, and a client treats a 404 as an
  older server and keeps its built-in limits.
- `IntegrationPage` repeats its index as `page` next to `number`, matching the PQC pages.
- Stored-record reads of subjects and runs (`GET /scanners/{id}/subjects`, `GET /runs`) no
  longer load and bind every asset ID for `ADMIN` and `SECCHAMPION`; those two roles use an
  `unscoped` predicate (`IntegrationAccessService.storedScope`). Everyone else still
  filters by the exact ID list from `AssetFilterService`. Current-only reads (findings,
  web exposure) keep their existing scope calls.

Both checkers cache one subject listing per delivery run, use the single-subject lookup
where they know the ID, read the capabilities once per run, and renew an expired session
with one new login per run (same persisted body and run key). See the clients' own docs
(`extensions/secman_source/docs/secman-integration.md`,
`extensions/secman_web_check/docs/SECMAN.md`).

## Lifecycle and retained evidence

A run is an atomic terminal snapshot with status `SUCCESS`, `PARTIAL`, `FAILED`,
or `SKIPPED`. `runKey` makes retries idempotent: identical content replays the
acknowledgement; different content under the same key is rejected. Only a newer
`SUCCESS` run with `completeCoverage=true` resolves findings absent from that
snapshot. Partial, filtered, failed, or skipped scans never close missing
findings.

Findings retain descriptions, recommendations, source locations, URL,
confidence, engine/model, commit, issue/PR links, and validated evidence.
Historical run detail preserves the original finding snapshot after the current
finding changes or resolves. Open findings project into SecMan vulnerabilities,
so ownership, asset access, exceptions, ageing, reporting, and notification
behavior remain central.

`WEB_SECURITY` runs may also carry an additive `inventory` object:

```json
{
  "completeCoverage": true,
  "exposure": {
    "configuredUrl": "https://example.test/",
    "effectiveUrl": "https://example.test/login",
    "reachability": "REACHABLE",
    "httpStatus": 200,
    "redirectCount": 1,
    "vantagePoint": "secman-web-check"
  },
  "components": [{
    "componentKey": "javascript_library:stable-hash",
    "category": "JAVASCRIPT_LIBRARY",
    "name": "jQuery",
    "version": "3.7.1",
    "confidence": 0.95,
    "evidenceType": "RESOURCE_URL",
    "evidence": "Matched jQuery resource URL",
    "sourceUrl": "https://cdn.example.test/jquery-3.7.1.min.js"
  }]
}
```

Categories are `JAVASCRIPT_LIBRARY`, `CSS_LIBRARY`, and `WEB_SERVER`.
Reachability is an observation from the scanner's vantage point, not a promise that
the target is reachable from every external network. Component fingerprints are
inventory evidence, not vulnerability findings and not installed-product records.
Inventory has its own coverage flag: only a successful inventory snapshot with
`completeCoverage=true` resolves components absent from the next snapshot. Finding
coverage remains independent.

Limits are enforced atomically:

- 500 findings per run;
- 500 software components per run;
- 10 attachments per finding;
- 1 MiB per attachment and 5 MiB combined evidence per run;
- 100 records per read page;
- URLs are references only; SecMan never fetches finding evidence remotely.

## Administration and rollout

Administrators register a scanner and bind it to existing assets. GitHub
subjects additionally retain GitHub instance and numeric repository identity.
All subject responses expose the asset's nullable `cloudAccountId`, allowing a
scanner to distinguish identical hostnames that belong to different AWS accounts.
The assigned service user must already have access to every bound asset;
registration does not grant access.

### Web checker targets and Proton Pass workflow

The independent `extensions/secman_web_check` repository can import scan results
directly through `POST /api/integrations/v1/runs`. Its `--targets-csv` input associates
each target with a 12-digit AWS account number, which is matched against the authorized
subject's `cloudAccountId` before URI or hostname matching.
Alternatively, `--targets-from-secman` scans the authorized subjects already bound to
the selected scanner. Those targets retain the exact subject and asset IDs, so upload
does not rely on hostname matching and never creates or auto-binds an asset.

For unattended credential resolution, use the extension's
`scripts/scan-with-proton-pass.sh` wrapper and a file containing only Proton Pass
references. The wrapper follows SecMan's `scripts/import.sh` model, resolves values into
the child environment, and enables `--push-to-secman`. Full setup, CSV format, examples,
validation behavior, and override variables are documented in the extension's
`README.md` and `docs/SECMAN.md`.

Recommended rollout:

1. Back up MariaDB and apply the normal migration process.
2. Deploy backend and frontend together.
3. Register each scanner in **Integration Results → Scanner settings** and bind
   only intended inventory subjects.
4. Grant the service user `INTEGRATIONS_WRITE`; grant operator/automation keys
   `INTEGRATIONS_READ` when they need central triage.
5. Configure the scanner ID and explicitly enable upload in each checker.
6. Run `/integration-contract-test` before publishing a client revision.

Operators with a vulnerability-management role can review current exposure and
component inventory under **Analytics → External exposure**. Reads remain asset-scoped.

Disable a scanner to stop ingestion without deleting history. A rejected v1
request never falls back to a legacy write path. Do not delete integration
tables as a rollback shortcut; their foreign keys intentionally retain history.

## Direct import (no scanner registration)

`POST /api/integrations/v1/direct-runs` (`ADMIN` or `VULN`) lets the web checker
push a result without an administrator registering a scanner or binding a subject.
It reuses `IntegrationRunValidator.validate` and `IntegrationRunWriter.apply`, so
size limits, run keys, lifecycle and the vulnerability projection are identical to
`POST /runs`. The canonical request fixture is `docs/contracts/integration-direct-run-v1.json`
(`extensions/secman_web_check` keeps an exact copy; `scripts/check-integration-contract.sh --run`
compares them).

Request body: the `POST /runs` fields minus `scannerId`/`subjectId`, plus

| Field | Rule |
|---|---|
| `mode` | `security`, `security-extended`, `visual` or `pqc` (closed list, else 400) |
| `targetUrl` | absolute `http`/`https` URL, host present, no userinfo, query or fragment, at most 2048 characters |
| `awsAccountNumber` | `null` or 9-12 digits; narrows asset matching to `cloudAccountId` |
| `runKey`, `status`, `completeCoverage`, `startedAt`, `completedAt`, `metadataJson`, `findings`, `inventory` | exactly as in `POST /runs` |
| `pqc` | optional, see [Post-quantum TLS readiness](#post-quantum-tls-readiness) |

Response 200: `{ runId, scannerId, subjectId, assetId, assetCreated, status, accepted, resolved, replayed }`.
`assetCreated` is true only when this call created the asset. Errors keep generic
bodies: 400 invalid body (including `pqc` on a `visual` run), 403 wrong role or
disabled scanner, 404 no accessible asset for a non-ADMIN caller, 409 more than one
accessible asset matches, a stale or simultaneous snapshot, or a `runKey` reused with
different content.

Server algorithm:

1. Validate `mode`, `targetUrl`, `awsAccountNumber` and the whole run (evidence is
   decoded once, before anything is created).
2. Find or create the **system scanner** for the mode, identified by the unique
   `integration_scanner.system_key`:

   | mode | `system_key` | source |
   |---|---|---|
   | `security` | `web-check-direct:security` | `WEB_SECURITY` |
   | `security-extended` | `web-check-direct:security-extended` | `WEB_SECURITY` |
   | `visual` | `web-check-direct:visual` | `VISUAL` |
   | `pqc` | `web-check-direct:pqc` | `WEB_SECURITY` |

   Name `secman-web-check direct (<mode>)`, `staleAfterHours` 24, enabled.
   `serviceUserId` is the provisioning caller and is metadata only. Separate scanners
   isolate lifecycles: a complete `pqc` run never resolves baseline `security`
   findings. A creation race is resolved by the unique key.
3. Resolve the asset: lower-cased host of `targetUrl`; candidates are assets whose
   `name` equals it (case-insensitive collation, at most 50) and, when
   `awsAccountNumber` is set, whose `cloudAccountId` equals it. Only candidates
   passing `AssetFilterService.canAccessAsset` count. Exactly one is used; more than
   one is 409; none creates the asset for `ADMIN` (type `SERVER`, owner `CLI-IMPORT` as
   in `POST /api/vulnerabilities/cli-add`, `uri = targetUrl`, `cloudAccountId =
   awsAccountNumber`, `manualCreator` = caller) and is 404 for `VULN`, which reveals
   nothing about assets outside the caller's scope. A creator gets no access from
   `manualCreator`; a `VULN` user later needs a workgroup, account or domain grant.
4. Find or create the `(scanner, asset)` subject.
5. Validate with the real IDs and apply. The writer's direct branch requires `ADMIN`
   or `VULN`, an **enabled** system scanner, and `canAccessAsset` on the subject's asset.

Lifecycle consequences:

- The system scanners appear in **Scanner settings**. An administrator can disable one;
  direct runs for that mode then return 403 until it is re-enabled. History is kept.
- `POST /runs` rejects system scanners with 403 (logged), so the provisioning user
  cannot bypass the role check there. Conversely, direct runs never write to a
  registered scanner.
- The provisioning user cannot be deleted while a system scanner references it
  (`service_user_id` foreign key); this is the existing scanner behaviour.
- The 24-hour stale rule and the `INTEGRATION_STALE` notification apply to system
  scanners like any other scanner.
- Auto-created assets are ordinary assets. Their integration subject keeps the
  existing asset-deletion limits: only bulk deletion clears integration rows today.
- Audit log lines carry actor, mode, target host and outcome (including asset creation
  and denials); CR/LF is stripped from caller strings, and tokens or bodies are never logged.

## Post-quantum TLS readiness

A `WEB_SECURITY` run (via `POST /runs` or `/direct-runs`) may carry one optional
additive `pqc` object. It is rejected with 400 for any other scanner source and is
ignored when the run status is `FAILED` or `SKIPPED`. Existing clients that omit it
are unaffected (the field is also left out of the replay digest when absent, so old
run keys keep replaying).

| Field | Rule |
|---|---|
| `endpoint` | absolute `https` URL, no userinfo/query/fragment, at most 2048; stored as lower-cased host plus port (default 443) |
| `status` | `PQ_PREFERRED`, `PQ_SUPPORTED`, `CLASSICAL_ONLY`, `NO_TLS13`, `INCONCLUSIVE` |
| `ip` | `null` or an IPv4/IPv6 literal (parsed, never resolved), at most 45 |
| `pqGroup`, `preferredGroup` | `null` or `^[A-Za-z0-9_]{1,64}$` |
| `certificateKey`, `certificateSignature` | `null`, at most 100 characters, no control characters |
| `reason` | `null`, at most 500 characters; CR/LF and control characters are stripped on store |
| `tls13`, `draftKyber`, `certificateQuantumVulnerable` | nullable booleans |

Status meaning:

- `PQ_PREFERRED` - server selects a hybrid ML-KEM group even when classical groups are offered.
- `PQ_SUPPORTED` - server accepts hybrid ML-KEM when it is the only offer but prefers classical.
- `CLASSICAL_ONLY` - TLS 1.3 without hybrid ML-KEM ("harvest now, decrypt later" exposure).
- `NO_TLS13` - TLS 1.3 not offered, so no standard PQ key exchange is possible.
- `INCONCLUSIVE` - probe could not decide; never treated as proof either way.

Storage: table `pqc_observation` (V314), the latest observation per
`(asset_id, host, port)` (unique `uk_pqc_observation_endpoint`; foreign keys to asset,
scanner and the last run). A run overwrites a row only when its `completedAt` is newer
than the stored `observed_at`, because two direct modes can report the same endpoint;
`first_seen_at` is kept from creation. The table stores observations, not findings:
the extension still reports a `WEB-TLS-PQC-*` finding for non-ready endpoints, which
follows the normal finding lifecycle. Absence never deletes an observation.

Reads (`ADMIN`, `VULN`, `SECCHAMPION`), stored-record authorization like run history,
filtered and paged in the query (ADMIN/SECCHAMPION are global):

- `GET /api/pqc/summary` returns `{ total, byStatus{all five statuses}, quantumVulnerableCertificates, lastObservedAt }`.
- `GET /api/pqc/observations?page=0&size=50&status=&search=` returns
  `{ content[], page, size, totalElements, totalPages }`. `size` is 1-100, `page` at
  least 0, `status` one of the five values, `search` at most 200 characters and a
  case-insensitive substring of host or asset name (bound parameter, `%`, `_` and the
  escape character are escaped). Violations are 400. Order: `NO_TLS13`, `CLASSICAL_ONLY`,
  `INCONCLUSIVE`, `PQ_SUPPORTED`, `PQ_PREFERRED`, then host and port.

Asset deletion removes the asset's `pqc_observation` rows: bulk deletion clears the
table with the other integration rows and `AssetCascadeDeleteService` removes the rows
of the deleted asset. Rows of other assets are untouched.

How the extension feeds it: `secman_web_check --push-to-secman` (security,
security-extended, visual) and its PQC mode call `POST /direct-runs` with the matching
`mode`; the PQC mode sends the `pqc` block of each probed endpoint.

Rollout: V314 adds the nullable unique `integration_scanner.system_key` and the new
table; both are additive. Deploy the backend first, then the extension and the
frontend. Rollback: older code ignores the new column and table. Do not drop the
tables or the column as a rollback shortcut; their foreign keys retain history, and
dropping `pqc_observation` discards the readiness baseline.

## Personal-data inventory mail

`secman_source --engine personal-data` decides whether a repository potentially processes
personal data: SQL and ORM table names (`customers`, `patients`, `employees`, `kunden`, …),
columns and identifiers, logging and third-party calls. With `--privacy-contact EMAIL` it
notifies the data privacy contact named on its command line through
`POST /api/integrations/v1/privacy-notifications`, so the checker needs no SMTP settings of
its own. `IntegrationPrivacyNotificationService` sends with `EmailSender`, which uses the
active SMTP or Amazon SES configuration from **Admin → Email Configuration** (falling back
to the YAML SMTP settings) and its retry policy. Template: `integration-privacy-inventory`
(text and HTML).

Request: `{scannerId, subjectId, recipients[], revision?, scanStatus?, inventory:
{traces, categories{name: fileCount}, specialCategories, lifecycleEvidence,
dataInRepository}, locations: [{file, line?, rule, category, severity}], tables[]}`.
Response: `{scannerId, subjectId, delivered, failed}`.

Rules, in the order they are checked:

1. Same authorization as `POST /runs`: only the scanner's assigned service user, with
   access to the subject's asset (`IntegrationRunWriter.authorize`; 403/404).
2. The operator must list the allowed mail domains in
   `SECMAN_PRIVACY_NOTIFICATION_ALLOWED_DOMAINS`; without it the endpoint answers 403.
3. Strict validation (422): 1–5 recipients, each a plain address without CR/LF; at most
   500 locations and 100 table names (SQL identifiers, optionally `schema.table`); rule
   `PDP-…`, severity `info|low|medium`, category `[a-z][a-z-]*` (at most 20), revision a
   hex commit ID, `scanStatus` one of the run statuses. No free text (titles, evidence,
   model output) is accepted.
4. Every recipient's domain must be on the allowlist (exact match, case-insensitive; 422
   otherwise). Recipients need not be SecMan users.
5. Rate limit: 10 requests per scanner per hour (429), shared limiter
   `AccountOnboardingRateLimiter.Bucket.PRIVACY_NOTIFICATION`.

The log line names actor, scanner, subject, recipient domains and delivered/failed counts,
never full addresses or locations. Nothing is stored. A partially failed delivery returns
200 with `failed > 0`; the client reports it and exits non-zero.

Online help: **Integration results → Scanner settings** shows these rules (allowlist, rate
limit, mail content, example command) in a collapsible panel whenever the source is
*Source code review* (`SourcePrivacyHelp.tsx`). The tab is ADMIN-only, like scanner
configuration. On the checker side, `secman --help` ends with the same examples.

## Dependabot edge collector

`secman_source collect --submit` (the edge collector) reads Dependabot alerts and owner evidence from GitHub itself and
sends them to SecMan, so a GitHub instance SecMan cannot reach (a company tenant behind a firewall) still appears in the
GitHub inventory and notifications. Design: `docs/GITHUB_DEPENDABOT_SECMAN_SOURCE_DESIGN.md` section 6 and
`docs/GITHUB_DEPENDABOT_OWNER_NOTIFICATION_DESIGN.md` section 10. Canonical payload: `docs/contracts/dependabot-snapshot-v1.json`.

**Scanner kind.** Register a scanner of kind `DEPENDABOT_COLLECTOR` (Integrations page, or `POST /api/integrations/v1/scanners`
with `source`, `serviceUserId` and `githubInstance`, the web host such as `github.com` or `ghe.corp.example.com`). It is bound
to exactly one instance; the instance and the kind cannot be changed afterwards and a collector has no subjects.

**Endpoint.** `POST /api/integrations/v1/dependabot-snapshots`. Authorization is the one of `POST /runs`: the scanner must be
enabled and of kind `DEPENDABOT_COLLECTOR`, and the caller must be its assigned service user. ADMIN without the assignment is
refused (403), as is any other user or kind; an unknown scanner is 404. The MCP twin `submit_github_dependabot_snapshot` needs
the delegated user to be ADMIN **and** the assigned service user.

| Rule | Answer |
|---|---|
| body over 5 MiB | 413 before parsing |
| unreadable JSON, `schemaVersion` not 1, missing/invalid field, more than 500 repositories, duplicate repository id in a page, `instance` not the scanner's, `collectedAt` more than 5 minutes ahead, alert counts below the alert list | 422 naming the field path (never the value) |
| alert link not https on the scanner's instance | link dropped, alert kept |
| evidence over its bound or invalid (CODEOWNERS over 128 KiB or at an unknown path, bad login, bad address, more than 20 properties / 20 teams / 100 admins / 200 committers) | entry dropped, page accepted |
| alerts per repository over 5000 | list truncated, counts stay authoritative |

Names go through `GithubNames`; severities are `critical|high|medium|low` (case-insensitive, stored lower-case); a status other
than `OK` stores the status only and never replaces counts or alerts.

**Response** (2xx JSON object): `{scannerId, collectedAt, accepted, duplicates, removed, runId, failed}`. `failed` counts
repositories that could not be written (details on the run).

**Paging and run.** A run is cut into pages of at most 500 repositories and 5 MiB that share `collectedAt`; only the last page may
carry `complete=true`, and only for a full, uninterrupted run. The first page creates one `github_import_run` (trigger `COLLECTOR`)
keyed by (scanner, `collectedAt`); later pages and replays reuse it and add their totals.

**Idempotency.** `github_collector_report` has a unique key (scanner, instance, `collectedAt`, repository). A replayed page writes
nothing (`duplicates`). A repository whose stored `lastSeenAt` is newer than `collectedAt` is left untouched and also counts as a
duplicate, so an old snapshot never overwrites newer data. Report rows older than 14 days are purged.

**Removal.** On a `complete=true` page SecMan marks repositories removed only when all hold: last written by this collector
(`source=COLLECTOR` and `collector_scanner_id`), on this instance, owner login among the owner logins the run reported (an
`--org-filtered` run is complete for its orgs only), and not reported at this `collectedAt`. Repositories written by the App import
or webhooks never match. Removal is skipped when any repository of the run could not be written.

**Owners.** The raw `ownerEvidence` goes through the same pure resolver as server-side discovery with SecMan's own rules, identity
links, application register and organisation mappings; a resolved recipient from the client is never read. Signed committers become
verified commits (at most 100 per committer, dated at their last commit) and create `SIGNED_COMMIT` identity links only for
addresses in `trusted-email-domains`. Teams with admin permission are not in v1.

**Listing.** `GET /api/integrations/v1/dependabot-collectors` (ADMIN) and MCP `list_github_collectors` show each collector, its
instance, last submission, last run status and active repositories.

## Security properties

- All reads are scoped through `IntegrationAccessService` and
  `AssetFilterService`.
- Only the assigned service user can submit a subject run, and it must retain
  asset access. System scanners accept submissions only through `/direct-runs`
  (`ADMIN`/`VULN` with asset access), never through `/runs`.
- Privacy-inventory mail goes only to operator-allowed domains, is off until those are
  configured, carries no free text, and is rate-limited per scanner.
- Evidence is decoded, bounded, validated, and re-encoded before storage.
- Inventory URLs must be credential-free HTTP(S) URLs without queries or fragments;
  raw response bodies and raw header values are never stored in inventory evidence.
- Scanner health notifications carry generic status and an authenticated SecMan
  link, not finding or asset detail.
- Relay/iOS exposes only aggregate integration counts under an `ADMIN` policy;
  snapshot schema version remains 2 because the new section is additive.

## Current asset visibility

See [Current asset inventory](CURRENT_ASSETS.md) for observation sources, cache expiry, and the boundary between current and stored records.


## Optional source and web integration

`SOURCE_CODE` registers the independent source checker. GitHub inventory bindings are
supported for both `GITHUB_AI` and `SOURCE_CODE`; source projects can also bind an
explicit existing asset. Source submissions must set `completeCoverage=false`:
`IntegrationRunWriter` rejects an attempt to resolve findings by source-review absence.

ADMIN-only `GET /binding-target?assetId=…` or `?githubRepositoryId=…` previews a single
stored inventory record before registration. The UI requires its exact numeric ID and
shows URI, account/instance and owner. Preview/binding never grant the service user access.

Run history, finding details and attachments use stored-record authorization, so old
evidence remains available after asset currentness expires. Findings lists retain their
current-only default; REST and MCP accept `includeHistorical=true` for explicit historical
triage. Current summary and web exposure reads continue to require current assets.

Both extensions offer optional private local delivery queues and retry commands. REST v1
idempotency remains unchanged. A stale queued run is blocked rather than timestamp-shifted;
late history-only ingestion and central scan jobs are deferred. No credentials or raw web
response bodies are stored in queues. There are no database migrations in this phase.

Operator guides: `extensions/secman_source/docs/secman-integration.md` and
`extensions/secman_web_check/docs/SECMAN.md`. Local scan state, central delivery state,
GitHub issue state and SecMan exceptions remain independent.
