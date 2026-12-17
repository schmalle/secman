# CrowdStrike Vulnerability Import

## Independent devices and duplicate hostnames

A hostname is a searchable label, not a unique machine identity. Two Falcon AIDs
may share the same hostname, domain and account and remain separate SecMan assets.
Each asset keeps its own findings, addresses, snapshots, permissions and history.
Devices without verified cloud instance/account continuity remain separate by AID.
A shared hostname or IP never authorizes merging or retiring another device.

Only records reporting the same non-empty cloud instance and account are automatic
replacement candidates. Within that identity, latest valid Falcon `last_seen`
selects the active enrollment; `first_seen` remains enrollment continuity evidence.
Missing contact timestamps, future contacts, contacts preceding enrollment, and
latest-contact ties reject selection when ranking is necessary. An explicit AID
lookup does not require ranking against unrelated devices. A failed selected fetch
never falls back to another device. Stale responses cannot overwrite newer contact
or identity observations.

### Short-lived sensors are never imported

A Falcon device whose first-to-last contact spans less than two minutes is skipped
with status `SKIPPED_SHORT_LIVED`. Such a sensor is a bootstrap enrollment, not a
machine (production showed 2,108 stored `EC2AMAZ-*` assets with 0–60 s of contact).
The skip creates no asset, writes no findings and is not a failure: it is absent from
the failed-hostname list and does not block CLI age statistics. A machine enrolled
less than two minutes before the query is imported by a later run. Devices without
a last-contact time follow the sensor retention rules instead. Assets stored before
this rule are kept but are no longer refreshed through such an AID. Delete-on-fail
recovery refuses any skipped replacement import.

### Roaming enrollments and bootstrap sensors

Some Windows fleets carry one long-lived Falcon AID from EC2 instance to EC2
instance. Each new instance first boots as `EC2AMAZ-*` and enrolls a fresh
bootstrap AID that reports for seconds. Then the persistent AID takes the instance
over under its own hostname. The import handles both ways this shows up:

- **The machine arrives on an instance that a bootstrap asset already holds.** If
  Falcon lists that bootstrap AID as superseded on the same instance, its asset is
  this machine's duplicate. The instance change goes ahead, and the bootstrap asset
  is retired through the normal duplicate path. An import-only asset with no links is
  deleted; any other is kept without CrowdStrike findings. A holder bound to any AID
  outside the selection still rejects with `INSTANCE_ALREADY_BOUND`.
- **Falcon still lists the bootstrap AID after the machine has moved on.** The
  device is skipped with status `SKIPPED_SUPERSEDED` when three things hold.
  Enrollment history records it as superseded on that instance, the successor AID is
  currently bound, and the successor reported later than the bootstrap. Enrollment
  order is not evidence: on a fresh machine the persistent AID enrolls seconds after
  its bootstrap. A skip is not an error. It creates no asset, does not block age
  statistics and appears in neither the failed-hostname list nor the reconcile
  exclusions. A bootstrap AID that reports after its successor contradicts that
  evidence and is imported normally. Delete-on-fail recovery never takes this
  shortcut.

The order in which a run processes the two AIDs no longer matters. Previously this
pattern rejected with `INSTANCE_ALREADY_BOUND` or `UNEXPLAINED_AID`.

A hostname-only interactive query defaults to the AID with the most recent valid
contact and reports the other matching identities. This preference does not retire
them. If contact ordering changes, the default may change while asset IDs remain
stable. Asset-scoped queries and synchronization use that asset's stored AID.
For explicit CLI selection:

```bash
./scripts/secman query servers --hostnames ARCGIS
./scripts/secman query servers --hostnames ARCGIS --all-matches
./scripts/secman query servers --aid <falcon-aid>
```

Add `--save` to import the selected devices. Bulk imports preserve all independent
AIDs, including complete zero-finding snapshots; incomplete fetches preserve stored
findings. Activity filters apply per independent identity after selection.

Admins can use `GET /api/crowdstrike/devices?hostname=ARCGIS&allMatches=true`
or `GET /api/crowdstrike/devices?aid=<aid>` for explicit live queries.
Other users use the authorized `/api/vulnerabilities?assetId=<id>` path.
The inventory shows SecMan IDs and AIDs alongside contact and cloud metadata;
links and actions address the SecMan asset ID.

## Legacy conflict review

`GET /api/crowdstrike/identity-preview?hostname=ARCGIS` is ADMIN-only and read-only.
It returns up to 101 matching stored assets, their AIDs and cloud metadata, with
`BOUND_DEVICE_PRESERVE`, `LEGACY_UNBOUND_REVIEW`, `MULTIPLE_BINDINGS_REVIEW`, or
`UNVERIFIED_BINDING_REVIEW`. Compare this inventory with the explicit live-device
query before repairing old bindings. More matches require narrowing the review.
The preview does not prove supersession or perform repairs. Existing ambiguous
bindings, account/domain conflicts and instance-change enrollment mismatches still
require evidence and review; this change does not silently repair all legacy
production errors. No migration or bulk rewrite of existing assets is required.

### Repair independent EC2 devices bound to one legacy asset

Use `reconcile-crowdstrike-identities` for an asset with 2..100 unverified legacy
AID bindings when Falcon confirms distinct EC2 instances. The command defaults to
a read-only preview. It calls the ADMIN-only
`POST /api/crowdstrike/identity-reconcile` endpoint. Preview fetches device metadata
and checks enrollment, account, instance and destination ownership before any
Spotlight download. Apply repeats these checks, then fetches complete, unfiltered
findings for every expected AID and revalidates identity before committing.
No SQL edits or invented Falcon timestamps are needed.

For automatic discovery across the inventory, omit asset IDs and AIDs:

```bash
# Discover candidates and validate each repair without changing data
./scripts/secman reconcile-crowdstrike-identities \
  --all-candidates \
  --reason 'Reconcile legacy Falcon identity bindings'

# Discover and apply each verified repair
./scripts/secman reconcile-crowdstrike-identities \
  --all-candidates --apply \
  --reason 'Reconcile legacy Falcon identity bindings'
```

`--all-candidates` is mutually exclusive with `--asset-id` and `--expected-aids`.
It discovers assets with 2..100 bindings whose Falcon enrollment/contact and
identity-observation timestamps are all null. Discovery is local evidence only;
each candidate must still pass the complete server-side provider and repair
validation described below. Assets with verified bindings or more than 100 AIDs
remain outside this automatic recovery and require separate review.

The ADMIN-only `GET /api/crowdstrike/identity-reconcile/candidates` accepts
`afterId` (default 0), `limit` (default 50, range 1..100), and optional `throughId`.
It returns `candidates[]` (`assetId`, `hostname`, `expectedAids`), `nextAfterId`,
`hasMore`, and `throughId`. The first page captures the highest inventory asset ID;
the CLI reuses it for later pages. New assets above that boundary are handled on
the next invocation. Pages advance by scanned asset ID rather than offset, so
repairs removing earlier candidates do not skip later ones. Concurrently resolved
rows can produce an empty advancing page, which the CLI follows normally.

The CLI uses one authenticated session, fetches one bounded page at a time, and
calls the existing repair endpoint separately for each candidate. There is no
fleet-wide transaction. A rejected or failed candidate leaves that asset unchanged
and does not stop unrelated repairs. Authentication loss stops the run. Complete
discovery failure also stops the run without undoing earlier committed repairs.
After a gateway error or lost response, the CLI performs one read-only lookup of
the durable request status. A confirmed terminal result is reported normally;
an unconfirmed outcome is `UNKNOWN`. No write is retried automatically.

Automatic mode writes one JSON object per line: a `type: request`, `status: STARTED`
event containing the client-generated `requestId` before each POST, a
`type: candidate` result, and finally a `type: summary` event. Candidate statuses are `PREVIEWED`,
`REPAIRED`, `REJECTED`, `ALREADY_RESOLVED`, `FAILED`, and `UNKNOWN`.
`ALREADY_RESOLVED` means the source now has one verified binding and no repair was
performed for this request; it does not independently certify every former device.
The summary includes per-status `totals`, `discovered`, `unresolved`, `complete`,
`throughId`, `lastScannedAssetId`, and `resumeAfterId`. `complete` describes
enumeration, not universal repair success. Exit 0 requires complete enumeration
and zero unresolved candidates; exit 1 reports incomplete processing or any
rejection/failure/unknown result. Invalid command arguments exit 2. No candidates
produces an empty successful summary and no repair requests.

`--batch-size` changes the discovery page size (default 50, range 1..100).
`--after-id` resumes after the given inventory ID. Every candidate event carries
`resumeAfterId`, the last checkpoint before the first unresolved result; it never
advances past a failure. Save stdout if a durable record is needed:

```bash
./scripts/secman reconcile-crowdstrike-identities \
  --all-candidates --apply --batch-size 25 --after-id 0 \
  --reason 'Reconcile legacy Falcon identity bindings' > identity-recovery.jsonl
```

After interruption, reuse the last reported `resumeAfterId` with `--after-id`.
Earlier repaired assets no longer qualify for discovery. Starting again from 0
also works and revisits unresolved candidates; it does not duplicate completed
splits. Resume captures a fresh upper inventory boundary. A preview checkpoint
is not an approval or reservation for a later apply run: start apply from 0 to
include every previewed candidate.

```bash
./scripts/secman reconcile-crowdstrike-identities \
  --asset-id 42 \
  --expected-aids <first-aid>,<second-aid> \
  --reason 'Confirmed two independent EC2 instances in Falcon'
```

Replace the placeholders with the complete AIDs from the identity preview.
Review each returned AID, instance, account, destination asset ID and supported
finding count when available. Preview returns `findings: null` and
`findingsFetched: false`: no findings were downloaded, so null does not mean zero.
Apply returns actual counts and `findingsFetched: true`. A null destination means
the apply operation will create an asset.
Use the same command with `--apply` to commit. Every apply refetches provider
evidence and revalidates stored state; a preview does not reserve identities.
Credentials use `SECMAN_ADMIN_NAME` / `SECMAN_ADMIN_PASS` through the existing secret
provider, and the backend origin uses `SECMAN_HOST`, `SECMAN_BACKEND_URL`, or
`--backend-url`. The CLI uses TLS verification and does not follow redirects.

The REST body is:

```json
{
  "assetId": 42,
  "expectedAids": ["first-aid", "second-aid"],
  "reason": "Confirmed two independent EC2 instances in Falcon",
  "dryRun": true,
  "requestId": "a6b2f8aa-340b-47dc-a09f-80c21f6bb9e2"
}
```

The operation requires all of the following:

- The expected AID set exactly matches the source asset's current bindings.
- Every binding has null Falcon first-seen, last-seen and identity-observation
  timestamps. Verified bindings require a separate review; this recovery does not
  override established enrollment history.
- Each AID reports a valid EC2 instance, valid enrollment/contact timestamps and
  the same nonempty 12-digit AWS account as the stored asset. Missing or conflicting
  accounts stop the operation; hostname equality cannot authorize a cross-account move.
- Every instance is distinct, and exactly one matches the source's stored instance.
- No destination has multiple stored owners or unrelated Falcon bindings.
- Every provider query and snapshot is complete, within the configured sensor
  retention policy, and accepted by the normal import validation. Findings
  completeness is checked during apply, not the metadata-only preview.

The source asset keeps its ID, instance, owner, display-name override, workgroups,
manual findings and other inventory relationships. New assets receive no copied
manual grants or relationships; normal account/domain access rules still apply.
An existing unbound asset with the exact account and instance can be reused while
preserving its own relationships. An already bound destination is rejected for
review. All old mixed CrowdStrike findings on the source are replaced by its own
device's freshly fetched findings, including a verified zero result. Source software
inventory is invalidated and must be repopulated by the normal product import;
ambiguous software rows are not moved by hostname.

Binding changes, per-device findings, snapshot provenance and append-only
`crowdstrike_identity_repair` audit rows commit in one transaction. Failure on any
device rolls back the entire repair, including changes already staged for another
device. Audit rows record operation ID, actor, reason, source/destination IDs, AID,
instance/account and Falcon timestamps. Migration V293 adds this audit table;
V294 adds durable request tracking. Neither repairs or deletes production inventory.
Cache invalidation and deferred view
refresh are requested after commit; refresh failures are logged separately.

HTTP 409 returns a safe `errorCode`, explanation, `requestId` and, where relevant,
the affected `aid`. The CLI preserves these fields in its candidate output.
Common classifications are:

| Code | Meaning / next action |
|---|---|
| `SOURCE_ACCOUNT_MISSING`, `SOURCE_ACCOUNT_INVALID`, `SOURCE_INSTANCE_MISSING`, `SOURCE_NOT_EC2` | Stored inventory lacks valid EC2/account evidence. Review the source asset. |
| `DEVICE_ACCOUNT_MISSING`, `DEVICE_INSTANCE_MISSING`, `DEVICE_INSTANCE_INVALID` | Falcon metadata lacks valid evidence for the reported AID. |
| `CLOUD_ACCOUNT_CONFLICT` | Falcon and stored accounts differ. Review ownership; hostname equality cannot authorize a move. |
| `SAME_INSTANCE_ENROLLMENTS` | Several AIDs represent enrollments of the same instance. This independent-instance split does not apply. |
| `ENROLLMENT_TIMESTAMP_MISSING`, `CONTACT_TIMESTAMP_INVALID`, `SENSOR_RETENTION_EXCLUDED` | Enrollment/contact evidence is absent, invalid or outside retention. |
| `RETAINED_INSTANCE_NOT_FOUND` | No device matches the source's stored instance. |
| `DESTINATION_AMBIGUOUS`, `DESTINATION_ALREADY_BOUND` | Destination ownership needs review. |
| `BINDINGS_CHANGED`, `SOURCE_CHANGED`, `VERIFIED_BINDING_PRESENT` | Stored state no longer meets recovery preconditions. Preview again or review verified history. |
| `INCOMPLETE_FINDINGS`, `IDENTITY_CHANGED_DURING_FETCH`, `STALE_DEVICE_OBSERVATION` | Apply could not establish a complete, consistent snapshot. Existing data is preserved. |

403 denies non-admin callers and 404 masks unavailable assets. Unexpected failures
use safe messages; provider/database details remain in server logs correlated by
request ID. HTTP 504 alone does not establish whether a repair committed.

Check a request without resubmitting its repair:

```bash
./scripts/secman reconcile-crowdstrike-identities \
  --request-status a6b2f8aa-340b-47dc-a09f-80c21f6bb9e2
```

`--request-status` accepts no repair/discovery options or reason. It calls the
ADMIN-only `GET /api/crowdstrike/identity-reconcile/requests/{requestId}` and exits
0 for `PREVIEWED`/`REPAIRED` or `ALREADY_RESOLVED`, 1 otherwise. Status includes request ID, asset ID,
mode, timestamps, safe rejection details and the completed report when available.
Manual repair emits its initial request event to stderr; automatic mode emits it
to stdout. Preserve that event even if the process is interrupted.

The server commits `RUNNING` before provider I/O. `REPAIRED` and its report commit
in the same transaction as the inventory repair and audit rows. `PREVIEWED`,
`REJECTED` and `FAILED` are also durable terminal states. `RUNNING` can mean work
is active or was interrupted by a backend restart; it is not a liveness guarantee.
A missing status or `RUNNING` leaves the outcome unconfirmed: inspect correlated
backend/audit evidence before retrying. This is synchronous execution with durable
tracking, not a background job queue. Request records persist until an explicit
retention mechanism is introduced.

REST callers may supply a UUID `requestId`; the CLI always does. Omitting it lets
the server generate one, which cannot be recovered by the caller if the entire
response is lost. Reusing the same ID, actor and payload returns the stored result
or `REQUEST_IN_PROGRESS` without executing again; different payloads/actors return
`REQUEST_ID_CONFLICT`. Repeating a completed split with a new ID no longer meets
the multi-binding precondition. Ordinary per-device imports remain repeatable.

Legacy upload payloads cannot create multiple AID bindings or silently replace an
existing multi-AID binding. Normal imports report AID and instance alongside each
rejection; structured outcomes also include `aid` and `accountId`. Failed-device
counts use device outcomes rather than deduplicated hostnames. Single-host query
age statistics are saved only when every selected device successfully imports;
a fetched-findings summary is not a persistence success signal.

If Falcon omits a cloud device's hostname, its instance ID supplies the asset name
and it participates in selection with named aliases only when the same instance and account are verified.
Devices lacking both names and instance IDs are excluded only after Falcon confirms
they have no open findings; otherwise the import stops before replacement.

The CLI sends one active AID and a separate bounded `deviceSelection` containing
Falcon enrollment/check-in timestamps and superseded records. Zero-finding winners
are sent too. These payloads require an ADMIN account. After a successful fetch,
the backend validates the selection and performs import and cleanup in one per-host
transaction. It removes old bindings on the canonical asset and deletes proven
superseded duplicate assets using audited cascade deletion. It preserves the
canonical asset's display-name override, owner and workgroups; it does not copy
access grants from duplicates. Cross-account/domain conflicts, unknown bindings,
ambiguous legacy assets, unknown legacy duplicates stop that host's replacement for review. Proven retired
duplicates with manual or integration relationships retain their inventory, grants
and manual findings; only their retired CrowdStrike contribution is removed. Legacy duplicate assets without
AID bindings require a matching retired cloud instance and CrowdStrike import ownership.

On a device transition, the canonical asset's old CrowdStrike snapshot is cleared
across all severities before importing the winner's queried slice. Other vulnerability
sources on the canonical asset are preserved. Its old installed-product snapshot
is invalidated on the transition and repopulated by the product importer, which
rejects retired AIDs even when their hostname matches the surviving asset. A CRITICAL/HIGH-only import still has
only CRITICAL/HIGH coverage; invalidating old LOW/MEDIUM rows is not evidence of
remediation. Subsequent imports of the same selected device retain severity-scoped
replacement. Old clients cannot reattach a retired AID to an already selected asset.
Non-admin domain synchronization queries selected devices but does not retire assets.

Migration `V283__falcon_device_enrollment_timestamps.sql` adds nullable Falcon
`first_seen`/`last_seen` columns to the identity table. Existing `first_seen_at` and
`last_seen_at` remain SecMan observation times. The next successful ADMIN import
populates the Falcon timestamps and performs evidence-backed cleanup; the migration
itself deletes nothing. Deploy the backend migration before the rebuilt CLI.

## Verified snapshot synchronization

Migration `V286__crowdstrike_snapshot_provenance.sql` adds per-severity snapshots
and finding provenance, plus a database identity lock to serialize imports across
backend processes. It does not invent provenance for historical rows or delete
them. Legacy findings remain visible and explicitly unverified until a successful
authoritative synchronization establishes their disposition.

Use `POST /api/crowdstrike/vulnerabilities/sync` as ADMIN with
`{"hostname":"server.example.com","assetId":42}`. The backend resolves the stored
instance/account, refetches all severities from Falcon, and commits binding,
coverage and findings together. The compatibility save endpoint also refetches;
browser-submitted findings are not trusted as replacement evidence. The UI action
is **Synchronize from Falcon**, including when the live result has zero findings.

A successful empty result with reported total zero clears the fetched scope.
Missing pagination totals, 404, provider errors, inconsistent totals and incomplete
pagination preserve stored findings. A successful same-enrollment scoped import
retains other severity scopes; enrollment replacement invalidates all retired
CrowdStrike scopes and installed products. Saved server queries fetch every age in
the requested severity scope, regardless of `--min-days-open`, so presentation
filters cannot incorrectly erase younger findings.

Responses expose asset ID, selected AID, successful snapshot time and coverage.
A verified empty database snapshot remains a database result. Current ORM/native
readers exclude retired proven snapshots; unknown coverage does not count as a
clean AWS server. Sensor contact today and findings snapshot age remain distinct.

ADMIN can page through local reconciliation evidence using
`GET /api/crowdstrike/snapshots/reconciliation?afterId=0&limit=100`, then synchronize
individual asset IDs. This preview does not contact Falcon or claim that missing
provider records are retired. It reports legacy findings, binding counts and
verified scopes. Resolve ambiguous/unverified identity groups individually before
attempting retirement; no migration performs an absence-based fleet purge.

## Stored Falcon recommendations

The import and synchronization paths carry Spotlight recommendations with each
finding. The backend stores them in `vulnerability.crowdstrike_remediation_json`
(V305). The lookup page exposes them beside the affected product. A failed
recommendation lookup preserves previously stored advice for a matching finding
and enrollment. The display data is bounded to eight distinct recommendations
per finding. See [AI Buddy](AI_BUDDY.md#evidence-and-scope) for what the patch
guide currently uses.

## Asset IP addresses

The import reads the current `local_ip`, `external_ip`, `connection_ip`, and
`ip` fields from CrowdStrike device entities in bounded 100-device chunks,
deduplicating up to 100 addresses per device. It does not query network-address
history. Current device addresses take precedence over older Spotlight host
snapshots; Spotlight addresses are a fallback when device addresses are missing.

When a matched asset has a non-empty set of reported addresses, the import
**replaces** its stored `asset_ip_address` set and updates `Asset.ip` to the
reported local IP (or the first sorted current address). For example, an asset
previously reporting IP1 that now reports only IP2 will contain only IP2 after
import. Repeating the same import leaves the same addresses.

Missing or blank IP data preserves the existing primary and address set. The
asset register has no per-address source ownership: a non-empty CrowdStrike
result replaces the entire set, including addresses entered manually or by other
importers. Other importers retain their existing behavior.

The set is returned as `ipAddresses` by the detail and paginated inventory APIs.
Inventory filtering searches primary and secondary addresses and counts each
matching asset once. These are addresses reported in the latest imported data,
including external addresses; they are not a verified interface inventory.
Existing historical addresses are removed on the next import that supplies IP
data; no database migration or bulk cleanup is required.

Service: `CrowdStrikeVulnerabilityImportService` (`src/backendng/src/main/kotlin/com/secman/service/`).
Spec: `specs/048-prevent-duplicate-vulnerabilities/`.

CLI invocation:
```bash
SECMAN_BACKEND_URL=https://secman.example.com \
  ./scripts/secman query servers --device-type SERVER_FAMILY \
  --severity CRITICAL,HIGH --min-days-open 1 --last-seen-days 1 --save
```

## Domain controller coverage

CrowdStrike classifies domain controllers separately from ordinary servers. Use
`SERVER_FAMILY` to query both exact Falcon device categories without including
workstations. The production vulnerability and installed-product import scripts
use this scope.

Available scopes are:

- `SERVER` — ordinary Falcon `Server` devices only.
- `DOMAIN_CONTROLLER` — Falcon `Domain Controller` devices only.
- `SERVER_FAMILY` — `Server` plus `Domain Controller`, queried separately and
  deduplicated by Falcon agent ID.
- `WORKSTATION` — Falcon `Workstation` devices only.
- `ALL` — all three exact device categories.

The values are case-insensitive CLI inputs, but their spelling is otherwise
literal: use `DOMAIN_CONTROLLER` and `SERVER_FAMILY` with underscores. The CLI
keeps `SERVER` as its backward-compatible default; the production wrapper
scripts explicitly select `SERVER_FAMILY` so domain controllers are not omitted.

Domain controllers are stored as SecMan `SERVER` assets. This intentionally
preserves the existing authorization, risk, KPI, and notification semantics; no
schema migration or new SecMan asset type is required. Asset identity still
resolves fail-closed by Falcon agent ID, cloud instance ID, and hostname as
described below.

## User-edited asset names

`Asset.name` is the user-facing display name. CrowdStrike's latest reported name is
stored separately in `Asset.crowdStrikeHostname` and is used for later import and
reconciliation matching. This prevents a user rename from making the next import create
a second asset under the source hostname.

The import resolves an existing asset by Falcon agent ID (AID), then cloud instance ID,
then by the source hostname (short name or FQDN) for legacy payloads. Latest-device
payloads retain one active AID per asset and retire proven superseded enrollments. Conflicting AID or cloud-instance mappings fail
the host transaction instead of silently merging assets. The importer falls back to `Asset.name` only for legacy rows whose
source hostname has not yet been adopted. When that legacy row is found by cloud instance
ID and its display name differs, SecMan conservatively records it as a legacy user override.

Editing `name` through `PUT /api/assets/{id}` or MCP `update_asset` sets override metadata.
Imports continue updating `crowdStrikeHostname`, IP, groups, account/instance IDs, domain,
OS and timestamps, but do not touch the overridden display name. To return control to
CrowdStrike, either:

```http
POST /api/assets/{id}/name/reset
```

or call MCP `update_asset` with:

```json
{"assetId": 42, "resetNameToCrowdStrike": true}
```

Both reset paths use the normal unified asset-access check. A reset fails when the asset
has never had a CrowdStrike hostname. Supplying `name` and `resetNameToCrowdStrike` in the
same request is rejected as ambiguous.

## Operating system per asset

The `query servers --save` import also captures the operating system of each host
and stores it on `Asset.osVersion` (column `os_version`). No separate command or
extra CrowdStrike round-trip is needed — OS is resolved in the same pass as the
other host metadata (IP, AD domain, cloud account/instance).

- **Source**: the device entity from `/devices/entities/devices/v2`
  (`os_version`, e.g. `"Windows Server 2019"`; falls back to `platform_name`),
  with a final fallback to `host_info.os_version` / `host_info.platform` on the
  vulnerability record. Extraction lives in
  `CrowdStrikeApiClientImpl.mapResponseToDtos` (shared module) and is carried on
  `CrowdStrikeVulnerabilityDto.osVersion`.
- **Wiring**: `ServersCommand` selects the latest-detected non-blank OS per host
  into `ServerVulnerabilityBatch.osVersion`, which the CLI posts as
  `osVersion` on each `CrowdStrikeVulnerabilityBatchDto`.
- **Persistence**: `createNewAsset` sets it on create; `updateAsset` overwrites it
  when a newer non-blank value differs (existing behaviour — unchanged).
- **Visibility**: exposed read-only on `GET /api/assets` (`AssetResponse.osVersion`)
  and shown as the **OS** column in the asset management UI, plus the MCP
  `get_assets` / `get_asset_profile` tools and the asset Excel export.

## Installed products import

Installed products are synchronized from CrowdStrike Discover with the separate CLI command `secman installed-products`. This is a software-inventory import, not a vulnerability import, and it intentionally only attaches rows to assets that already exist in SecMan. Run a vulnerability/asset import such as `query servers --save` first when onboarding a new environment.

```bash
./scripts/secman installed-products --device-type SERVER_FAMILY --dry-run
./scripts/secman installed-products --device-type SERVER_FAMILY --backend-url https://secman.example.com
./scripts/secman installed-products --device-type ALL --limit 500 --verbose
```

Operational notes:

1. `--dry-run` queries CrowdStrike Discover and reports row/host counts without authenticating to the SecMan backend.
2. Import mode authenticates with `SECMAN_ADMIN_NAME` / `SECMAN_ADMIN_PASS` and posts each page to `POST /api/installed-products/import`; the backend allows `ADMIN` and `VULN` roles for this endpoint.
3. CrowdStrike host filters are `SERVER`, `DOMAIN_CONTROLLER`, `SERVER_FAMILY`, `WORKSTATION`, or `ALL`; composite scopes run the exact Falcon filters separately and deduplicate hosts by agent ID.
4. Backend matching is hostname-based and case-insensitive, with a fallback from FQDN to short hostname. Missing assets are counted as `unknown systems` and skipped rather than auto-created.
5. Upserts prefer CrowdStrike external ID scoped to the asset, then fall back to logical duplicate matching on asset, product name, vendor, and version. Conflicting external IDs assigned to another asset are skipped.
6. `GET /api/installed-products` lists imported products for `ADMIN`, `VULN`, and `SECCHAMPION`; non-admin callers only see products for accessible assets.

See `docs/CLI.md` for the full option table and troubleshooting guidance.

## Installer / setup payload classification

CrowdStrike Discover reports installer payloads as **first-class application entities**, separate
from the products they install: `Chrome Installer` is a different application from `Chrome`. EOL
and vulnerability findings are therefore raised against things that never run.

`ProductClassificationService` marks those rows `product_class = 'INSTALLER_ARTIFACT'`, and every
vulnerability/EOL list, count, export, statistic and materialized view hides them unless the caller
passes `includeInstallerFindings=true`. Nothing is deleted, and `UNKNOWN` — the column default —
reads exactly like `INSTALLED`, so a lagging materialization over-shows rather than over-hides.

Rules live in `product_classification_rule` (ADMIN CRUD at `/api/product-classification`, UI at
`/admin/product-classification`). A rule is a **glob** (`*`, `?`) — never a regex, which from an
admin would be a ReDoS vector on a per-row path — matched case-insensitively against a product
name, a vendor or an installation path. Rules classifying as `INSTALLED` are an allowlist and are
always evaluated first, whatever their priority.

### Why product identity and not the installation path

Measured against the live tenant on 2026-08-19, before building anything:

| Path pattern | Rows estate-wide | What it actually means |
|---|---|---|
| `*Downloads*` | 5 | a genuine stray installer |
| `*ccmcache*` | 5 | genuine |
| `*Temp*` | 9 | all false hits (a product literally named "EasyTemp") |
| `C:\WINDOWS\Installer\*.msi` | 565594 | Windows' MSI cache **for an installed product** |
| `C:\ProgramData\Package Cache\` | 150812 | WiX bundle cache **for an installed bundle** |

Two conclusions, both load-bearing:

1. **`Windows\Installer` and `Package Cache` must classify as `INSTALLED`.** They are where Windows
   and WiX keep the package of an installed product for repair and uninstall. Splunk Universal
   Forwarder is 100% the former (293 EOL findings) and is running; AWS CLI and Intune Management
   Extension are the same shape. Seeding them as artifact locations would have hidden ~716000 rows
   of genuine risk.
2. **The path cannot carry the signal at all for the worst offender.** `Chrome Installer` — 222 EOL
   findings, 17910 Discover rows — returns **no installation path**. A path-only design would have
   classified none of it.

Path rules are still supported and seeded for `Downloads` / `Temp` / `ccmcache` / `$Recycle.Bin`,
but they are correctness rules, not volume rules. Note also that CrowdStrike's own FQL wildcard
matching on `installation_paths` is **case-sensitive** (`*Downloads*` matches, `*downloads*` returns
0), which is one reason classification happens in Kotlin against a normalized value rather than
server-side in the query.

### `facet=install_usage` is mandatory

`installation_paths`, `installation_timestamp` and `last_used_timestamp` are returned by
`/discover/combined/applications/v1` **only** when `facet=install_usage` is requested. Requesting
only `host_info` makes CrowdStrike omit the fields entirely — no error, no warning. Before this was
fixed, all 182131 `installed_product` rows had `installation_path`, `installed_at` and `last_used_at`
NULL while the mapping code looked correct.

`CrowdStrikeApiClientImplInstalledProductsTest` asserts the facet is on the query string, because a
regression here is silent.

### Where it is applied

- Write time: `InstalledProductImportService` (per row) and
  `CrowdStrikeVulnerabilityImportService` (per asset, beside the existing exception recompute).
- `EolScanService` denormalizes the class from the source `InstalledProduct` onto `ASSET_PRODUCT`
  findings; OS and repository findings are always `INSTALLED`.
- Read time: `VulnQuerySql.NOT_INSTALLER_ARTIFACT` / `VISIBLE`, the 16 status-filtered list
  families, `EolFindingRepository`, `OutdatedAssetMaterializedViewRepository`, and the MCP
  `get_vulnerabilities` tool.
- Rule changes need `POST /api/product-classification/reclassify` ("Reclassify now") to be applied
  to stored rows; it returns 202 and runs in the background, chunked by primary-key range.

`GET /api/vulnerabilities/current?exceptionStatus=all` includes excepted findings. The installer
filter is independent. Clients that deduplicate against existing findings, including the Visual
Checker, explicitly send `includeInstallerFindings=true` alongside `exceptionStatus=all`.

## How the importer writes findings

The importer matches findings by CVE and affected product within an asset.
For a changed verified snapshot, it replaces CrowdStrike rows in the affected
severity scope in a per-device transaction. Other sources remain outside that
write. A verified empty scope clears its old rows. Incomplete or rejected
evidence preserves the stored findings.

For a complete, identical verified snapshot on the same Falcon enrollment and
scope, the importer can retain the finding rows and refresh their import
metadata. The backend logs committed additions, removals, changes and unchanged
findings. The CLI's imported count includes findings accepted in unchanged
snapshots, so it can exceed the number of inserted database rows.

### Keep asset-to-vulnerability cascade disabled

Keep `Asset.vulnerabilities` lazy, without `cascade=ALL` or orphan removal.
An earlier importer lost rows when Hibernate flushed the collection after the
service replaced its contents. The importer owns source- and severity-scoped
replacement. Intentional whole-asset deletion belongs to the cascade deletion
service.

## SLA anchor (overdue calculation)

SecMan keeps the earliest reliable detection for each system, CVE and product in
`first_seen_at`. A CrowdStrike finding becomes overdue once that date plus the configured
reminder threshold has passed, unless an approved exception covers it. For example, a finding
detected 40 days ago is overdue under a 30-day threshold even if its patch was released yesterday.
A new enrollment starts a new clock. Unknown detection dates have no overdue deadline.

`cve_published_date` records Falcon’s CVE disclosure date. Public age counts days since disclosure.
A repeat import preserves a previously known disclosure date when Falcon omits it. V304 fills
missing disclosure dates from other CrowdStrike rows when they agree on the date for the same CVE.
The next scheduled outdated-assets refresh updates the dashboard. Review remaining gaps after migration or fresh import with this read-only query:

```sql
SELECT COUNT(*) AS findings, COUNT(*) - COUNT(first_seen_at) AS unknown_detection,
       COUNT(*) - COUNT(cve_published_date) AS unknown_disclosure
FROM vulnerability WHERE source = 'CROWDSTRIKE';
```

The AWS clean-server dashboard uses a fixed 30-day host-detection cutoff over
the EC2 subset of the current 24-hour asset inventory. Scheduled import wrappers use `--severity ALL` to fetch
open findings without a severity filter, including results with unknown severity.
A verified empty snapshot can establish clean coverage. A partial snapshot can
establish overdue status when it contains an old finding. The card reports unknown
coverage separately and keeps those systems in the denominator.

The current vulnerabilities table sorts Days Open by detection age across all result pages.
Excel applies the selected filters, sort column and direction, with numeric Days Open cells.
The CrowdStrike lookup export includes every filtered row in the selected order.

### Findings with no vendor recommendation

On a verified import, an explicit “No fix or vendor recommendation” or a complete empty
remediation facet creates a pending CVE exception request for that asset. Administrators and
security champions approve or reject it under **Exception Approvals**. Approval covers that CVE on the asset, including findings for other products with the same CVE. The proposed exception
expires 30 days after request creation. Reimports preserve earlier requests and decisions.
Legacy rows acquire remediation evidence on their next Falcon import. For ID-only responses the importer resolves remediation IDs in batches of up to 100. Incomplete lookups leave
the finding visible and do not trigger a request.

System Vulnerabilities shows Falcon's action text and any available vendor link
beside the affected product. Live lookup can display guidance immediately.
Scheduled import and **Synchronize from Falcon** store it on the finding and
populate existing findings as they refresh. A failed lookup preserves saved
guidance for the same finding and enrollment. A complete empty facet leaves
the guidance control hidden, while an explicit no-fix message is displayed.
Deploy the updated CLI with the backend to collect guidance in scheduled imports.

### History

- 2025-11-17: `scanTimestamp` was `LocalDateTime.now()`, so every finding was 0–1 days old and
  nothing was ever overdue. Fixed by dating rows from Falcon's detection time.
- 2026-08-24 to 2026-11-13: `VULN_USE_PATCH_PUBLICATION_DATE=true` (default) wrote the patch date
  into `first_seen_at`, so the clock started when a fix became available, even when CrowdStrike
  detected the finding on the host much later. The flag and the env variable were removed; a
  leftover `VULN_USE_PATCH_PUBLICATION_DATE` is ignored.
- V299 (2026-11-13) re-anchored those rows: CrowdStrike rows whose `first_seen_at` equals their
  `patch_publication_date` got `first_seen_at = scan_timestamp` (their latest detection). Rows
  whose patch anchor came from a since-revised patch date do not match and keep the older date,
  which errs toward overdue. Overdue counts **drop** after V299, because detection is normally
  later than the patch date. Refresh the outdated-assets view afterwards
  (`POST /api/materialized-view-refresh/trigger`) or wait for the next scheduled refresh.

### The three dates, and why they differ (2026-08-24)

Falcon hands us three dates that mean three different things. Conflating any two
of them produces numbers that look wrong to a reader and cannot be argued with:

| Date | Field | Meaning |
|---|---|---|
| `created_timestamp` | `detectedAt` → `scan_timestamp` / `first_seen_at` | when **Falcon created this finding on this host** |
| `cve.published_date` | `cve_published_date` (V259) | when the **CVE was disclosed** |
| `remediation.vendor_release_date` | `patch_publication_date` | when a **fix became available** |

**Detection dates cluster; publication dates do not.** Falcon creates every
finding against a package in one batch when that version is first scanned, so a
host shows one identical "days open" for dozens of CVEs — including CVEs whose
IDs carry different years. That is genuine Falcon semantics, not an import bug.

**A CVE's ID year is its reservation year, not its publication year.** Live
example from this estate: `CVE-2023-53178` has `cve.published_date =
2025-09-15`. Linux kernel CVEs are routinely assigned an old-year ID and
published much later, so "a 2023 CVE can't be only 62 days old" is not a sound
inference. The UI now shows the publication date next to the detection age so
this is visible rather than guessed at.

Four defects were fixed alongside (see `docs/CHANGELOG.md` 2026-08-24):

1. `extractPatchPublicationDate` asked `cve.published_date` **first**, so the
   field named for a patch — and used as the SLA anchor when the toggle above is
   on — usually held the CVE disclosure date. Genuine remediation dates now win;
   the CVE fields stay as the **last** resort because
   `require-patch-publication-date` filters imports on this field being non-null.
2. The ad-hoc lookup path parsed `"…Z"` by **stripping the Z** and reparsing as
   local time, relabelling a UTC instant instead of converting it (±1 day on the
   whole-day age). All four copies of Falcon date parsing now share
   `FalconTimestamps`.
2b. An unreadable date silently became `LocalDateTime.now()` — which reads as a
   zero-day-old finding and therefore **never trips an overdue threshold**.
   `FalconTimestamps.parse` returns null, and `CrowdStrikeVulnerabilityDto.detectedAt`
   is nullable. Current importers mark an unknown detection explicitly. The required
   scan timestamp can record the import instant while the host detection and SLA deadline remain unknown.
   Older CLI payloads with a known whole-day age still reconstruct detection from that age.
3. The high-volume CLI batch payload (`/api/crowdstrike/servers/import`) sent
   only `cveId`/`severity`/`affectedProduct`/`daysOpen`. Both publication dates
   were dropped in transit, so the patch date never reached the main import path. It now sends `detectedAt` and both
   dates, and the backend prefers `detectedAt` over re-deriving a timestamp from
   `daysOpen` against its own clock.
4. Saving from the ad-hoc lookup dropped `patch_publication_date` entirely.

`daysOpen` remains a display-only string. Never compute from it: it is a
whole-day integer measured against whichever clock produced it, and every
`parseDaysOpenToInt` call site defaults a parse failure to `0` — i.e. "not
overdue". The SLA anchor is `sla_anchor_at`; see §SLA anchor.

### One-shot migration for legacy rows

`POST /api/vulnerabilities/migrate-timestamps?dryRun=true` (ADMIN). Parses `daysOpen` text ("901 days" → 901), recomputes `scanTimestamp = now − daysOpen`, optionally honors `patchPublicationDate`.

```bash
curl -X POST 'https://secman.example.com/api/vulnerabilities/migrate-timestamps?dryRun=true' \
  -H "Authorization: Bearer $TOKEN"
curl -X POST 'https://secman.example.com/api/vulnerabilities/migrate-timestamps' \
  -H "Authorization: Bearer $TOKEN"
```

Verify:
```sql
SELECT id, vulnerability_id, days_open, scan_timestamp,
       DATEDIFF(NOW(), scan_timestamp) AS calculated_days
FROM vulnerability ORDER BY scan_timestamp DESC LIMIT 10;
```

UI: vulns >30 days should show red OVERDUE badge. Threshold under Admin > Vulnerability Settings.

## Edge cases

- **Shared hostname** — independent device identities require their own assets and snapshots.
- **Concurrent imports for same asset** — serialized by transaction lock. Last commit wins; no duplicates.
- **Vulns without CVE ID** — filtered out, counted in `ImportStatisticsDto.vulnerabilitiesSkipped`.
- **Error mid-import** — transaction rolls back; DB unchanged; per-server isolation preserved.

## Per-host mode (`--hostnames`)

`query servers --hostnames a,b,c` resolves each name directly and selects its
latest valid device contact. Use `--all-matches` for independent matching devices
or `--aid` for an exact enrollment. Hostname queries ignore `--device-type`
and `--last-seen-days`. Review the reported selection and per-host status
before adding `--save`.

Bulk pagination is guarded against cursor loops: every `after` token followed per
batch is remembered, a repeated token fails the batch into `failedDeviceIds`
(hosts keep their old rows; the reconcile sweep skips them), continuation requires
a full page, and Falcon's `meta.pagination.total` bounds the fetch. Prior to this
guard, a two-token ping-pong re-fetched the same pages up to the 50-page cap and
inflated single hosts to ~27x their real row count (2026-08-25 incident).

For streaming `--save` imports, incomplete batches contribute no rows to storage.
If one device fails, successful sibling devices for the same hostname or cloud
instance are also excluded from replacement and reconciliation. Hostnames connected by a shared short name or cloud instance
are kept together in an outer fetch batch. Aliases of one cloud instance use a
canonical hostname; distinct cloud instances retain separate identities even when their hostnames match, so later batches cannot overwrite an
earlier partial host payload. Age-filtered pages do not terminate pagination.
Incomplete fetches are included in the final error count and cause exit code `1`.

Multi-AID imports carry the complete device identity set separately from vulnerability
rows. Deduplicating `(CVE, affected product)` therefore does not discard AIDs,
including sibling devices with zero matching findings. The CLI groups replacements
by instance ID with cloud-account compatibility checks when available, so two
machines with the exact same hostname can produce separate payloads. Missing
account/domain metadata does not split a sibling group; conflicting known accounts
or non-cloud AD domains refuse replacement. Compatible short/FQDN aliases make one
non-cloud snapshot; distinct FQDNs sharing a short name are ambiguous and refuse
replacement without a stable machine identity. Metadata comes from device observations rather than the
creation date of a vulnerability. Missing device metadata aborts a streaming run
before replacement starts, because an unresolved AID might belong to any sibling
group.

When several enrollments on the same instance and account tie for latest contact,
the fleet import preserves that instance's saved data and reports the tied AIDs.
Other instances continue importing. An in-window tie makes the run incomplete
and the cleanup pass requires a complete inventory.
Falcon's legacy `AWS_EC2` decorator can stamp one instance ID and account onto
unrelated on-prem hosts. When a device with a hostname reports `AWS_EC2` together
with a recognised non-Amazon manufacturer (VMware, HP/HPE, Dell, Lenovo, Microsoft
Corporation, Fujitsu, Cisco, Supermicro, Nutanix, QEMU, IBM, Intel; `isForeignEc2Hardware`),
every query path drops its instance ID and account and keeps them as
`rejectedCloudIdentity` evidence on the device record. The host imports by Falcon
device ID without AWS identity, so it grants no account-based visibility, and the
genuine EC2 machine in the same group is no longer blocked. Amazon, Xen, Apple,
blank and unrecognised manufacturers stay as reported. If several of those share an
instance, the fleet import still excludes the group when manufacturers and serial
numbers differ, and the identity needs review. A nameless device keeps its values.
`queryVulnerabilitiesByInstanceId` ignores devices whose identity was rejected.

An asset stored by an earlier import with the bogus identity is corrected, not
rejected, when the backend itself re-evaluates the hardware as foreign and all of
these hold: the selected AID is the asset's only binding, its Falcon first-seen
equals the stored enrollment, the AD domain matches, the stored instance equals the
rejected one (the stored account is blank or equals the rejected account), and the
observation is newer than the binding's. The asset's `cloudInstanceId` and
`cloudAccountId` are cleared and one `crowdstrike_instance_transition` row with reason
`FOREIGN_EC2_IDENTITY_CLEARED` is written in the same transaction (V320 makes
`instance_id` and `cloud_account_id` nullable). Findings, finding dates, workgroups and
the asset id are untouched, and a repeat import writes no second row. Any missing
proof keeps the ordinary rejection codes.

`secman query servers` prints one WARNING per rejected instance ID with the host count
and one conflict error per remaining shared instance ID; every host and AID stays in
the reconcile exclusion. Deploy the backend before the CLI: an older backend ignores
the new `rejectedCloudIdentity` field and keeps rejecting stored assets that already
hold the bogus identity.

Hostname-specific lookups expose failed AIDs. A failed device query, cursor loop,
404 after pagination starts, exhausted timeout retry, or page cap makes the lookup
incomplete. In the batched Stage-2 query, a 404 after pagination starts (Falcon lost
the cursor) first restarts that batch from page 1, at most twice with backoff, and
discards the aborted attempt's rows; only a persisting 404 fails the batch. Such a lookup cannot replace its stored host snapshot; a multi-host save may still
import independent complete hosts. Read-only queries
may show partial findings with an explicit warning; save failures return nonzero. Product-filtered single-host lookups are read-only:
`--product` with `--save` refuses replacement. Severity-filtered saves forward the
requested severity slice so other severities remain intact.

The backend rejects conflicting stored AID/instance/account/domain identities before
replacement. Reconciliation resolves stable identities first and permits short-name
fallback only when exactly one compatible asset exists. Ambiguous matches are
excluded from both stale deletion and agent-seen stamping, with a warning. Existing
source/severity restrictions, timestamp fences and deletion safety brakes still apply.
Normal imports do not move an existing AID mapping between independent assets.
The explicit ADMIN legacy-repair command described above can split unverified
multi-AID bindings after refetching and validating every device; `--all-candidates`
automates candidate selection, while `--apply` remains required to commit repairs.

An ADMIN import may correct an existing asset's EC2 instance ID when the current
Falcon AID and verified enrollment first-seen timestamp are unchanged, the AWS
account is present and matches, and the AD domain matches. The incoming instance
must be valid and unowned by another asset in that account. Missing identity
evidence, additional unexplained bindings, an older observation, and an older
provider contact timestamp reject the correction. The original asset ID and its
manual relationships remain intact. AID and instance locks serialize concurrent
claims; metadata, findings, snapshots, and the append-only
`crowdstrike_instance_transition` audit commit or roll back together. A repeat
save does not create another transition. V287 adds this history and a nullable
last-accepted identity observation; legacy observation times are not invented.

For a Falcon device reporting `AZURE`, the importer validates Azure VM and
subscription IDs as GUIDs. A verified move to another Azure subscription requires
the same AID, enrollment, hostname and domain, a newer Falcon contact and observation,
and an unclaimed destination VM. The destination gets its own asset. The former
asset retains its manual data and access grants and its CrowdStrike snapshot is retired.
If a newer enrollment wins on that destination VM, the importer retires the
former binding and imports the winning AID.

A single bound non-cloud device can start a new enrollment under the same AID
when its hostname and domain match and its new enrollment starts after the prior
contact. The importer replaces the old enrollment's CrowdStrike snapshot.
For an otherwise identical identity, a newer import may refresh findings when
Falcon's contact timestamp moves backward. The stored contact stays at its newest
verified value.

When a superseded AID now reports a different EC2 instance than its stored asset,
an ADMIN import retires that old binding only with the same verified enrollment,
matching AWS account, non-decreasing Falcon contact and a newer identity observation.
The former physical asset and its manual data remain intact; its CrowdStrike findings,
installed-product snapshot and active vulnerability snapshots are retired. The selected
device is imported into its own compatible asset, or a new asset. An append-only
transition with reason `SUPERSEDED_ENROLLMENT_MOVED` records the former binding.
Missing evidence or unexplained additional AIDs still reject the transaction.

V288 adds the cloud-instance/account lookup index. Identity-key locks serialize claims;
owner discovery uses bound equality predicates without locking the asset-table scan.
Only resolved asset rows receive write locks, avoiding contention between unrelated imports.

Verified snapshots cover supported CVE findings in their declared severity
scope. Findings without CVE IDs are counted as exclusions. Invalid supported
findings or incomplete provider fetches cannot replace stored data. Each new
snapshot records request-wide fetched, accepted, missing-CVE, and duplicate
counts with `coverage_kind=SUPPORTED_CVE`; those totals repeat across its severity
rows and must not be summed across severities. Legacy snapshots retain unknown
counts. Import responses add `hostOutcomes` while retaining existing aggregate
fields. The CLI reports committed instance changes and leaves rejected assets
marked unchanged.

Bulk `query servers` defaults to 4,000 rows per Spotlight page (maximum 5,000).
When a multi-device shard reaches the 50-page bound, its partial rows are discarded
and the device set is split into smaller shards and retried. Splitting stops at a
single device; an incomplete single-device result remains a reported failure.
Cursor anomalies are not retried through this path.

Streaming CLI imports register an authenticated run before fetching, heartbeat every
30 seconds, and explicitly finish after storage and reconciliation. Only the initiating
user can heartbeat or finish the run, and a competing run receives HTTP 409. The
backend holds deferred refreshes and completion notifications while that run is active.
A crashed CLI loses its lease after ten minutes; it does not produce a success event.
An active-run HTTP 409 includes the current lease expiry, which the CLI displays
with retry guidance. Ctrl+C and normal JVM termination attempt to finish the run
as failed, with a five-second cleanup bound; force termination or an unreachable
backend still relies on lease expiry. Normal close and shutdown share one cleanup
request. The backend retains the last 100 finalized results in memory so an owner
can retry finish without changing the original outcome or clearing a newer run.
Failed and reconciliation-aborted runs also suppress success notifications. Older
callers retain the existing quiet-period fallback. CLI backend authentication is renewed
every twenty minutes during long runs. These leases are local to the backend process;
a backend restart invalidates an active run and the CLI must rerun.

## Performance

The streaming importer resolves current device metadata once per run,
in 100-device chunks with four concurrent workers, and reuses the result during
Spotlight fetching. Logs include metadata duration, fetch duration per outer batch,
and storage duration. Backend DEBUG logs include per-asset resolution, prior-date
read, deletion, insertion, exception/classification and compliance timings. These
stage timings exclude transaction commit; the batch storage duration includes it.
Prior first-seen dates are read as a grouped scalar projection across the resolved
asset IDs, preserving the oldest `COALESCE(first_seen_at, scan_timestamp)` per CVE
and product without hydrating vulnerability entities.


| Dataset | Time | Bottleneck |
|---|---|---|
| 10 servers / 50 vulns | <5 s | network |
| 100 / 500 | <30 s | DB writes |
| 1000 / 5000 | <5 min | DB writes |

Per-server transactions = small commits, low contention, parallel-friendly. Bulk SQL for both delete and insert. V217 trimmed the `vulnerability` table from 9 secondary indexes down to 6 — `(asset_id, scan_timestamp)`, `(cvss_severity)`, `(vulnerability_id)`, `(asset_id, vulnerability_id)`, `(scan_timestamp)`, `(asset_id, import_timestamp)` — dropping `idx_vulnerability_asset`, `idx_vulnerability_sort_order`, and `idx_vulnerability_product` because they were prefix-redundant, served no actual ORDER BY (the named ORDER BY interleaves a column from a joined table), and used disqualified `LOWER(...) LIKE '%...%'` patterns respectively. That drop cut per-row index maintenance by ~33% during import. Two unrelated features later added their own indexes (`idx_vulnerability_first_seen_at`, `idx_vulnerability_excepted_sort`), so the table carries 9 secondary indexes again today — none of them `idx_vulnerability_sort_order`, which stays gone.

## Concurrency: READ COMMITTED + jittered retry

The CLI dispatches batches across 3 worker threads. Each worker POSTs to `/api/crowdstrike/vulnerabilities/save`, where the backend runs the per-server `@Transactional` delete-then-insert. With ~1881 servers and the `vulnerability` table carrying 9 indexes at the time, three concurrent inserters under MariaDB's default REPEATABLE READ would collide on next-key (gap) locks at the head of `idx_vulnerability_sort_order` (timestamp-leading — since removed by the V217 trim above), `idx_vulnerability_severity` (4-5 distinct values), and `idx_vulnerability_cve` (popular CVEs).

**Mitigation, in order:**

1. **Connection pool defaults to READ COMMITTED** (`application.yml`: `datasources.default.transaction-isolation: TRANSACTION_READ_COMMITTED`). Under RC, secondary-index INSERTs take only the row lock — no gap locks — so concurrent inserters on the same hot pages no longer deadlock. This is the load-bearing fix; the rest are belts.
2. **Audited safe**: zero code paths in the repo depend on RR snapshot semantics. All multi-step writes use `PESSIMISTIC_WRITE` (isolation-agnostic) or `@Version` optimistic locks. All check-then-act flows are protected by DB-level unique constraints.
3. **`withDeadlockRetry`** in `CrowdStrikeVulnerabilityImportService` wraps each per-server transaction in 5 attempts (4 retries) with exponential + full jitter (100/200/400/800 ms, randomized ±50%). Catches MariaDB 1213 (deadlock) and 1205 (lock-wait timeout). Each retry is a fresh proxy-wrapped transaction.
4. **Rollback path**: revert the `transaction-isolation` line in `application.yml` — the per-transaction code paths are unchanged, so the system falls back to REPEATABLE READ instantly. Expect deadlock-error counts to climb back to ~0.5–1% of server imports if you do.

If you see deadlock errors again, check: (a) was the isolation reverted? (`SHOW VARIABLES LIKE 'transaction_isolation'`); (b) did someone add a new low-cardinality index to `vulnerability`?; (c) did CLI parallelism get cranked above 3?

## Idempotency

```
Import 1 (5 CVEs)  →  5 rows
Import 2 (same)    →  5 rows         (NOT 10)
Import 3 (same)    →  5 rows         (NOT 15)

Statistics distinguish them:
  Import 1: serversCreated=1, serversUpdated=0, vulnerabilitiesImported=5
  Import 2: serversCreated=0, serversUpdated=1, vulnerabilitiesImported=5  ← replaced
```

## Public freshness endpoint

```
GET /api/crowdstrike/last-checkin              (no auth, text/plain)
→ "2026-04-21T08:42:13.511"   or   "never"
```

Reads latest `crowdstrike_import_history.imported_at`, written by `recordImportHistory()` after each persisted batch. It can advance during an active or partially successful import. Use the CLI exit status and error summary to confirm whether the full run succeeded.

Telegram alert script: `src/clinotify/check_crowdstrike_checkin.py`. Stdlib-only Python:

```cron
*/10 * * * * TELEGRAM_BOT_TOKEN=… TELEGRAM_CHAT_ID=… \
  /opt/secman/src/clinotify/check_crowdstrike_checkin.py \
  --url https://secman.example.com --max-age-minutes 120
```

## Stale vulnerability cleanup (silent-remediation safeguard)

The per-host transactional replace only runs for hosts the CLI actually
sends. When yesterday's critical is patched and today Falcon reports nothing
(or only LOW findings) for that host, the host drops out of the per-host
batch entirely — the per-host wipe never fires for it.

To close that gap, after all per-host imports the CLI calls
`POST /api/crowdstrike/servers/reconcile-stale`, which deletes any
CrowdStrike-sourced vuln row whose `import_timestamp` predates the run start.

The sweep runs as a **background job**: the POST returns `202 Accepted` with a
`jobId` immediately and the CLI polls
`GET /api/crowdstrike/servers/reconcile-stale/{jobId}/status` (every 5s,
15 min budget; tunable via `secman.crowdstrike.reconcile-poll-interval-ms` /
`reconcile-poll-timeout-ms`) until the job reports `COMPLETED` or `FAILED`.
This exists because the synchronous sweep took ~65s on a 1.3M-row table and
nginx's 60s proxy timeout returned 504 to the CLI even though the backend
finished successfully (2026-07-21 incident). Only one reconcile job may run
at a time — a concurrent POST gets `409` with the running job's id. A
safety-brake-aborted sweep is `COMPLETED` with `result.aborted = true`, not
`FAILED`. Jobs stuck >30 min (backend restart mid-sweep) are auto-failed at
the next start.

Hosts whose fetch or persist failed are excluded from the sweep (`reconcileScopeHosts`
in the CLI): by failed AID, or by a failed hostname naming the same machine — equal
ignoring case, or either side a bare short name. Before 2026-11-13 the match was by short
label alone, so one failed `web01.a.example` also kept `web01.b.example`'s patched findings.

The sweep only deletes legacy rows (`crowdstrike_snapshot_id IS NULL`). Rows written with a
verified snapshot are removed only by that host's own per-host replace, so a host whose
import keeps getting rejected keeps its last findings until the import succeeds again.

Three layers of safety prevent over-deletion:

1. **`vulnerability.source` (V213)** — every row carries the importer that
   wrote it. The reconcile sweep only touches rows where
   `source = 'CROWDSTRIKE'`, so XLSX/manual rows are isolated.
   See `com.secman.constants.VulnerabilitySources`.
2. **Severity history (V214)** — `crowdstrike_severity_history` records every
   severity ever queried by a CrowdStrike run. The sweep uses the union of
   the current run's `--severity` flag and that history. Drift between runs
   (e.g. yesterday `CRITICAL,HIGH`, today `CRITICAL`) no longer creates a
   gap: today's sweep still covers HIGH because HIGH is in the history.
3. **Hard-fail on reconcile error** — `VulnerabilityStorageService` throws
   `ReconcileFailedException` on any HTTP/transport error, a `FAILED` job,
   or a polling timeout; the CLI exits with code `2` and prints an explicit
   operator message. Cron pipelines see the failure instead of silently
   leaving stale rows.

Coverage: `CrowdStrikeStaleVulnerabilityIntegrationTest` (5 cases — happy path,
empty payload, source-on-human-owned-asset, severity drift, XLSX isolation)
plus `CrowdStrikeReconcileJobIntegrationTest` (async job lifecycle, 409 guard,
unknown-job 404) and `CrowdStrikeReconcileJobServiceTest` (job state machine).

## EDR-presence signal: `asset.crowdstrike_agent_seen_at` (V248)

The same reconcile call also stamps `Asset.crowdStrikeAgentSeenAt` on every asset
resolved from `queriedHosts`, and that timestamp — **not**
`crowdstrike_last_imported_at` — is the numerator source for the EDR-coverage KPI
(`EdrCoverageKpiService`, `GET /api/dashboard/edr-coverage-kpi`).

The distinction matters and is easy to get wrong: `crowdstrike_last_imported_at` is
only written for hosts that returned findings. `scripts/import.sh` runs
`--severity CRITICAL,HIGH` and `CrowdStrikeApiClientImpl` forwards a batch only when
it is non-empty, so a **fully-patched host with a healthy Falcon sensor never sets
it**. A coverage metric built on that column would report low coverage precisely for
well-maintained fleets. `queriedHosts` is the full Stage-1 device population,
including hosts with zero matching vulnerabilities, which is what "CrowdStrike knows
about this box" actually means.

Two deliberate details:

- The stamp happens **before** the zero-refresh safety brake. An aborted sweep is an
  empty/failed *vulnerability* run, but its queried-host list is still valid evidence
  of agent presence; stamping afterwards would collapse the KPI on exactly the days
  the brake fires.
- Empty or absent `queriedHosts` stamps nothing, mirroring the sweep's existing
  "delete nothing" fail-safe — an old CLI against a new backend degrades to a stale
  KPI rather than a wrong one.

Resolution reuses `resolveQueriedAssetIds`, which matches by exact `cloudInstanceId`
or by hostname (exact or `short.%` FQDN prefix), so one device can stamp several
assets. Resolved-vs-queried counts are logged so that drift is observable; the sweep
already trusts the same resolution for the strictly more destructive DELETE.

## Tests

`src/backendng/src/test/kotlin/com/secman/service/CrowdStrikeVulnerabilityImportServiceTest.kt` covers: idempotent re-import, initial create, remediation removal, per-asset isolation, null-CVE filtering, expansion.

`src/backendng/src/test/kotlin/com/secman/integration/CrowdStrikeStaleVulnerabilityIntegrationTest.kt` covers the reconcile/source/severity-history pipeline end-to-end against a real MariaDB.

```bash
./gradlew test --tests "CrowdStrikeVulnerabilityImportServiceTest"
./gradlew test --tests "CrowdStrikeStaleVulnerabilityIntegrationTest"
```

CrowdStrike findings shown in SecMan are restricted to HIGH and CRITICAL,
including live lookups, stored finding lists, exports and operational counts.
Complete synchronization still records evidence for every fetched severity so
that empty results and enrollment replacement can be verified safely. Findings
below HIGH remain internal reconciliation data; they are excluded by the shared
ORM/native read boundary. Other vulnerability sources retain their existing
severity visibility.


## Asset cleanup and sensor retention

The inventory shows **Falcon last contact** separately from **Last imported into SecMan**.
A fresh import of a historical Falcon record does not indicate a fresh sensor contact.

`delete-asset-not-seen` defaults to `--basis import-inactivity`: both the import and
Falcon contact must be old (unknown contact is allowed). Use `--basis sensor-contact`
to select verified Falcon contact older than the threshold even when its import is recent:

```bash
./scripts/secman delete-asset-not-seen 3 --basis sensor-contact --dry-run --verbose
# After reviewing the preview:
./scripts/secman delete-asset-not-seen 3 --basis sensor-contact --verbose
```

Unknown contact times are excluded in sensor mode. Manual and scan-owned inventory
is protected in both modes. `--include-legacy` applies only to import-inactivity and
still protects recent sensor contact. Eligibility is rechecked under the deletion lock.
CLI/API/MCP responses include policy, UTC cutoff, both timestamps, retention configuration,
exclusion counts and audit run ID. Candidate detail responses show at most 200 rows;
candidate counts and deletion cover the entire selected population. Existing API callers retain import-inactivity behavior.

To prevent deleted historical records from being imported again, explicitly set
`CROWDSTRIKE_SENSOR_RETENTION_DAYS=3` in the backend environment and the shell running
`import.sh`, then restart the backend. The default `0` keeps historical inventory.
The backend independently excludes old, unknown or future contact from persistence
when this policy is enabled, including per-host saves. These skips are reported as
`SKIPPED_RETENTION`, preserve existing rows and are excluded from findings reconciliation.
Both import wrappers pass `--last-seen-days 1` for normal and isolated runs. Older discovery settings cannot widen this 24-hour findings window.

Scheduled cleanup remains disabled by default. `CROWDSTRIKE_CLEANUP_BASIS` selects
its policy; the percentage brake remains active. Import-inactivity schedules also
require a successful complete CLI run within 24 hours, observed since backend startup.
Failed runs invalidate that evidence; a backend restart requires a new successful run.
An active CLI import or in-flight import save blocks destructive cleanup in both modes.
A cleanup permit prevents a new CLI run or save from overlapping the deletion run. History distinguishes
`ABORTED_IMPORT_HEALTH` from `ABORTED_SAFETY_BRAKE`. A three-day sensor cutoff is an
inventory retention decision and is not proof that a stopped machine has been retired.

## Current asset visibility

See [Current asset inventory](CURRENT_ASSETS.md) for observation sources, cache expiry, and the boundary between current and stored records.


### Copying failed import hostnames

Run `./scripts/import.sh --hostnames host-one,host-two` to retry specific
hosts. Falcon resolves the names directly, including hosts outside the regular
24-hour discovery window. Use `./scripts/import.sh --aid falcon-device-id` when
the failed enrollment is one of several matches for its hostname. A targeted
retry skips publishing fleet-wide age statistics. The current inventory still
uses the actual contact time.
The hostname retry can also find a prior Falcon enrollment classified as a
workstation when a fleet run queries only servers and domain controllers.

CLI imports print a **Failed import hostnames (N, comma-separated)** section
with a single copyable line of names. This list is not truncated when the detailed
error display shows only the first 20 errors. Names are deduplicated ignoring
case and sorted. The list covers backend import failures and known hostnames
whose Falcon fetch failed; failed devices without resolvable hostname metadata
remain represented by the existing fetch-error count. Successful imports and
retention skips are not added to the list.

The names can be pasted into the admin deletion preview below. Review the
matches there: a failed device may share its hostname with another valid asset.

### Admin deletion by hostname

In **Admin** or **Assets**, administrators can choose **Delete by hostname**, enter a
comma-separated list, and select **Preview matching assets**. Matching is exact
and case-insensitive against the stored CrowdStrike hostname, or the asset name
when no CrowdStrike hostname exists. Display-name overrides do not replace a
stored CrowdStrike hostname for this lookup. Wildcards and short-name/FQDN
expansion are not used.

The preview includes older stored assets regardless of current-assets filters,
shows every duplicate match with its SecMan ID, AWS account and instance ID, and
lists unmatched hostnames. At most 250 distinct hostnames and 250 matching assets
are allowed; an oversized result is rejected rather than truncated. Editing the
input clears the preview and requires another lookup.

**Permanently delete** submits only the displayed asset IDs in one operation.
Assets added after the preview are not included. Deletion uses the existing
per-asset cascade, protected-reference checks and audit trail; a retained asset
does not roll back other successful deletions. Results identify each deleted or
retained ID. Related data, including vulnerabilities and asset exceptions, is
permanently removed for successfully deleted assets. A failed or lost response
requires a new preview before retrying.

`POST /api/assets/deletion-preview` accepts `{ "hostnames": "host-one, host-two" }`
and is read-only and ADMIN-only. Confirmed deletion reuses ADMIN-only
`POST /api/assets/delete-selected` with `{ "assetIds": [1, 2] }`.

### Delete conflicting assets after a rejected query import

`query servers --hostnames ARCGIS --save --deleteonfail` explicitly authorizes
hostname, verified selected-AID owner and stale EC2-instance holder cleanup after a rejected import. Single-host
`query --hostname ARCGIS --save --deleteonfail` and explicit
`query servers --aid <aid> --save --deleteonfail` use the same behavior. ADMIN
permission and `--save` are required. Fleet streaming queries reject this flag;
dry runs never save or delete. Without the flag, normal device identity rules
and import behavior remain unchanged.

The CLI sends `POST /api/crowdstrike/servers/import?deleteOnFail=true`. After an
eligible identity-related rejection, the backend deletes **all assets whose
stored CrowdStrike hostname matches the failed hostname exactly**, ignoring case.
For legacy rows without a CrowdStrike hostname it matches the asset name.
Display-name overrides, hostname prefixes, FQDN suffixes and wildcard matches do
not broaden the target set. Other AIDs bound to these assets are deleted with
the assets; they do not veto the explicitly authorized hostname cleanup.

Account, domain, enrollment, duplicate-asset, superseded-identity,
incomplete-identity and conflicting-binding rejections can trigger cleanup.
Stored identity failures carry explicit error codes, including
`DUPLICATE_ASSET_CONFLICT`, so duplicate validation does not bypass recovery through
a generic exception. Invalid payloads and concurrent identity changes remain
non-recoverable. Complete finding coverage and a matching selected
device hostname are required. Generic validation failures, transport errors,
incomplete snapshots and stale observations do not trigger cleanup. If account
metadata is missing, the replacement uses the fetched metadata as supplied; it
does not inherit the deleted asset's account. Cloud account IDs remain strings,
including leading zeros. Multiple payloads sharing a hostname are imported without
destructive recovery so that importing one device cannot delete a sibling just
imported in the same request.

Each recovery cycle acquires database identity locks, discovers the exact target
set, locks targets in ID order and rechecks hostname, metadata, bindings and
protected references. An outside asset is eligible only as the verified selected-AID
owner described below. Newer stored observations, concurrent target changes, protected risk,
assessment or demand references, and cascade timeouts stop cleanup. The existing
import candidate limit of 101 matches also bounds hostname cleanup; exceeding it
refuses the operation without partial deletion.

Deletion uses the normal asset cascade service and records one deletion audit per
asset. All deletions and the replacement save share one fresh transaction. Any
failed save rolls back **every** deleted asset, finding, binding and deletion audit.
The replacement retry discovers candidates only within the exact hostname scope.
It does not reuse another hostname's asset solely because its cloud instance and
account match. Normal imports retain their existing instance-continuity rules.
With the `identity-v3` contract, the selected AID's owner under a different stored
hostname is included in the same atomic cleanup when it has exactly one binding
(the selected AID), the stored enrollment first-seen timestamp matches Falcon,
and Falcon supplies last contact. This also works when no exact-hostname asset
exists. Missing enrollment evidence returns `UNVERIFIED_SELECTED_OWNER`; other
bindings return `UNEXPLAINED_AID`, including the blocking asset ID. The same
freshness, protected-reference, target-change and total 101-asset limits apply.
A similar hostname never adds an outside target. An instance ID adds one only
under `identity-v3`, for the renamed-host or reinstalled-sensor case. It covers an
asset under another name that holds the selected EC2 instance (`i-` + 8 or 17 hex
digits) in the selected cloud account and is stale:

- **Bound:** every Falcon binding is a different AID with a stored last contact
  strictly older than the selected device's. The normal import rejects this with
  `UNEXPLAINED_AID`.
- **Unbound:** a row from before identity bindings. The owner must be
  `CrowdStrike Import`, with no manual creator or scan uploader, and its
  `crowdstrike_agent_seen_at` must be empty or strictly older. Two or more such rows
  make the normal import reject with `DUPLICATE_ASSET_CONFLICT`. A single one is
  adopted by the import anyway.

A holder with the selected AID follows the selected-owner rule above. Every other
holder is preserved and named in the blocking message: one with a current, tied or
undated binding, one from another source, or one with newer sensor contact.
The holder set is rediscovered under lock and must be unchanged.
The legacy `hostname-v2` contract still returns `CONFLICT_OUTSIDE_HOSTNAME` and never
widens to instance holders.

When nothing is in scope, recovery reports `CONFLICT_OUTSIDE_RECOVERY_SCOPE`. Its message
names the blocking asset ID when the rejection carried one, and any preserved instance
holders. `TARGET_CHANGED` is reserved for races: a rejected asset that disappeared, or a
target that changed while locks were taken. A blocked or rolled-back outcome keeps the
original rejection as `errorCode` (for example `UNEXPLAINED_AID`), and the message starts
with `Original rejection: <code>.`. The blocking reason stays in `recoveryReason`.
Superseded AIDs bound to other
hostnames are excluded from the recovery retry, including binding retirement;
their assets, findings, bindings and enrollment history remain unchanged. An original rejection on
one of those historical bindings does not veto cleanup of the requested hostname.
Normal imports retain their existing superseded-identity validation. Safe recovery
guard messages are returned to the CLI, so a selected-AID ownership conflict no
longer appears only as a generic instruction to inspect backend logs.
There are at most two recovery cycles after the initial save (three save attempts
total per device), reusing the fetched findings. Only a committed recovery removes
the matching assets and their cascading data, including old vulnerabilities and
exceptions. Recreated assets receive new IDs; unrelated metadata and relationships
are not restored. History, completion notifications, CLI statistics and
reconciliation count the final device outcome once.

The CLI first checks the ADMIN-only `GET /api/crowdstrike/import-recovery-capabilities`
endpoint for `X-Secman-Deleteonfail: identity-v3`. If authentication or compatibility
fails, it sends no import. It then sends that same contract header on each destructive
POST and verifies the acknowledgment. Requests with an unsupported contract are
rejected before import. An absent header retains `hostname-v2` semantics for older
clients; deploy the backend before the CLI. No database migration is required.
Destructive requests are never automatically resent
after gateway errors or timeouts because the backend outcome may be unknown.
Both query commands print attempts, outcome, original conflict reason after recovery,
replacement asset ID, blocking reason and the complete
`recoveryDeletedAssetIds` list for committed cleanup. The original conflict's
`recoveryAssetId` is diagnostic; it does not limit deletion to that one asset.
Failed or rolled-back recovery reports no committed deleted IDs. The CLI also appends recovery
status, attempt count and blocking reason to each final error line when
`--deleteonfail` was requested. `SAME_HOST_SIBLINGS` explains when the CLI itself
suppressed hostname cleanup to protect sibling devices. Missing backend recovery
details are reported as `UNKNOWN`, rather than implying that cleanup ran or was
safe to retry.

Deploy the patched backend first, then the matching CLI. No manual production SQL
cleanup is required. A successful initial save performs no deletion.

Regression checks: `./scripts/runbackendtests.sh --tests '*CrowdStrikeDeleteOnFailIntegrationTest'`
exercises real HTTP, MariaDB, multiple AID bindings, multi-asset hostname cleanup,
scope exclusions and transaction rollback in a disposable schema;
`./gradlew :cli:test :cli:shadowJar` checks the CLI contract and packaged build.

For read-only diagnosis of an outside owner, call the ADMIN-only
`GET /api/crowdstrike/identity-preview?hostname=<hostname>&aid=<selected-aid>`.
The optional 32-hex-character AID adds its current owner to the hostname matches;
the response includes enrollment/contact observations and `selectedAidOwner`.
This preview does not authorize deletion or replace transactional revalidation.
