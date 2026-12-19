# MCP Integration

## Personal inventory keys

Open **Profile → Personal MCP keys → Create personal key**. Copy the secret when it appears.
You can hold five active personal keys. Each expires after 90 days. Use **Revoke** beside its public ID to disable it earlier.

Configure the MCP client for the SecMan `/mcp` endpoint. Send the secret in `X-MCP-API-Key`
and your SecMan email in `X-MCP-User-Email`. The key is bound to your user ID.
Use `get_assets` to page through your visible inventory and `list_visible_accounts` to list
your accessible AWS account IDs. SecMan resolves access at request time, including workgroup
and account-sharing changes. A personal key can invoke only these two read operations.



Streamable HTTP / JSON-RPC 2.0 endpoint at `POST /mcp`. Tools span requirements, releases, alignment, assets, the application register, vulnerabilities, integration results, exception requests, scans, workgroups, user mappings, AWS account sharing, users, statistics, the vulnerability heatmap, GitHub repositories, notifications, and maintenance jobs.

For an operator-ready command that creates a user, one-requirement use case, AWS
account, and open risk assessment entirely through MCP, see
[`MCP_RISK_ASSESSMENT_LIFECYCLE.md`](MCP_RISK_ASSESSMENT_LIFECYCLE.md#operator-provisioning-script).

For complete requirement/use-case create, edit, assignment, list, and safe
delete workflows, see
[`MCP_REQUIREMENT_MANAGEMENT.md`](MCP_REQUIREMENT_MANAGEMENT.md).

Every tool is listed in [Tool reference](#tool-reference) below — that section is exhaustive and is checked against the source by the commands in [Keeping this document in sync](#keeping-this-document-in-sync).

## Required headers

| Header | Required for |
|---|---|
| `X-MCP-API-Key: sk-...` | every request |
| `X-MCP-User-Email: user@domain` | **every** `tools/list` and `tools/call` (mandatory). Exempt: `initialize`, `ping`. |
| `Content-Type: application/json` | every request |

`Origin` is validated per spec — non-browser clients without `Origin` are allowed; localhost always allowed; configure others under `secman.mcp.transport.allowed-origins` in `application.yml`.

## Query vulnerabilities from a shell

[`tests/mcp/query-vulnerabilities.sh`](../tests/mcp/query-vulnerabilities.sh) calls
`get_vulnerabilities` through the Streamable HTTP endpoint and prints its JSON
result. It takes the SecMan URL, an MCP API key and a delegated user email. The
email is required: SecMan requires identity delegation for every `tools/list` and
`tools/call` request. The key must have `VULNERABILITIES_READ`, and delegation
must be enabled and permitted for that user.

```bash
export SECMAN_MCP_KEY='sk-…'
./tests/mcp/query-vulnerabilities.sh \
  --url 'https://secman.example.com' \
  --user-email 'analyst@example.com'
```

Pass either the server base URL or its full `/mcp` endpoint. The script performs
MCP initialization, confirms that `get_vulnerabilities` is available to the key,
then executes the query. Filter options include `--cve-id`, repeatable `--severity`,
`--asset-id`, `--start-date`, `--end-date`, `--page`, and `--page-size`. Findings
covered by exceptions and installer artifacts remain excluded by default; use
`--include-excepted` or `--include-installers` to include them. Use `--help` for
the complete option list. Requires `curl` and `jq`.

For a server with a self-signed certificate, add `--insecure`. This passes
`--insecure` to curl and disables certificate verification for that request.

## Effective permissions

```
effective = api_key.permissions  ∩  delegated_user.role_implied_permissions
```

Implied per role:

| Role | Implied permissions |
|---|---|
| `USER` | `INTEGRATIONS_READ/WRITE`, `REQUIREMENTS_READ`, `ASSETS_READ/WRITE`, `VULNERABILITIES_READ`, `TAGS_READ` |
| `ADMIN` | all |
| `VULN` | `INTEGRATIONS_READ/WRITE`, `VULNERABILITIES_READ`, `SCANS_READ`, `ASSETS_READ/WRITE` |
| `RELEASE_MANAGER` | `REQUIREMENTS_READ`, `ASSESSMENTS_READ` |
| `REQ` | `REQUIREMENTS_READ/WRITE/DELETE`, `FILES_READ`, `TAGS_READ` |
| `REQADMIN` | `REQUIREMENTS_READ/WRITE` (also enables release create/delete + alignment) |
| `RISK` | `ASSESSMENTS_READ/WRITE/EXECUTE` |
| `SECCHAMPION` | `INTEGRATIONS_READ/WRITE`, `REQUIREMENTS_READ/WRITE/DELETE`, `ASSESSMENTS_READ/WRITE`, `ASSETS_READ/WRITE`, `VULNERABILITIES_READ`, `SCANS_READ`, `NOTIFICATIONS_SEND` |
| `CYBERDEF` | `TICKETS_SUBMIT` only — no asset or vulnerability permission |
| `DPMANAGER` | none (assignable role, no rights yet) |

Every delegated user additionally receives `PERSONAL_INVENTORY_READ` and `TICKETS_RESPOND` before the intersection: the tools behind them scope every result to the caller's own accounts. The API key still caps both.

## Quick start

```bash
# 1. Log in and retain the HttpOnly secman_auth cookie.
# Use an admin account without MFA for this shell example.
COOKIE_JAR=$(mktemp)
chmod 600 "$COOKIE_JAR"
trap 'rm -f "$COOKIE_JAR"' EXIT
curl --fail-with-body -sS -c "$COOKIE_JAR" -X POST http://localhost:8080/api/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"adminuser","password":"…"}'

# 2. Create API key
curl --fail-with-body -sS -b "$COOKIE_JAR" -X POST http://localhost:8080/api/mcp/admin/api-keys \
  -H 'Content-Type: application/json' \
  -d '{
    "name":"claude",
    "permissions":["REQUIREMENTS_READ","ASSETS_READ","VULNERABILITIES_READ"],
    "delegationEnabled":true,
    "allowedDelegationDomains":"@company.com",
    "expiresAt":"2027-03-31T23:59:59"
  }'
# → save the returned `apiKey` (only shown once)
```

## Client setup

See [Connect SecMan MCP clients](MCP_CLIENT_SETUP.md) for secure, current setup
instructions for Cursor, Codex, Claude Code, Claude web, and Claude Desktop.
The guide includes environment-variable and Proton Pass examples, client
verification, and troubleshooting. In particular, Claude's web/Desktop remote
custom-connector UI cannot currently send SecMan's required static headers;
use the documented Claude Desktop local bridge or Claude Code instead.

## Smoke test

```bash
# initialize (no email required)
curl -XPOST http://localhost:8080/mcp \
  -H 'Content-Type: application/json' -H 'X-MCP-API-Key: sk-...' \
  -d '{"jsonrpc":"2.0","id":"1","method":"initialize",
       "params":{"protocolVersion":"2024-11-05","capabilities":{},
       "clientInfo":{"name":"test","version":"1"}}}'

# tools/list (email required)
curl -XPOST http://localhost:8080/mcp \
  -H 'Content-Type: application/json' \
  -H 'X-MCP-API-Key: sk-...' -H 'X-MCP-User-Email: you@company.com' \
  -d '{"jsonrpc":"2.0","id":"2","method":"tools/list"}'
```

## Permission groups → tools

This is the **API-key** permission each tool is gated on. It is only half the check — see [Effective permissions](#effective-permissions): the delegated user's role-implied permissions are intersected with the key's, and most tools additionally re-check a concrete role inside `execute()` (the "Roles" column in the reference below).

| API-key permission | Tools |
|---|---|
| `REQUIREMENTS_READ` | `get_requirements`, `list_use_cases`, `export_requirements`, `list_releases`, `get_release`, `create_release`, `delete_release`, `set_release_status`, `compare_releases`, `start_alignment`, `submit_review`, `get_alignment_status`, `finalize_alignment` |
| `REQUIREMENTS_WRITE` | `add_requirement`, `update_requirement`, `set_requirement_use_cases`, `create_use_case`, `update_use_case`, `delete_all_requirements` |
| `REQUIREMENTS_DELETE` | `delete_requirement`, `delete_use_case` |
| `ASSETS_READ` | `get_assets`, `get_all_assets_detail`, `get_asset_profile`, `get_asset_complete_profile`, `delete_asset`, `delete_all_assets`, `delete_asset_not_seen`, `asset_match_clear` |
| `ASSETS_WRITE` | `create_asset`, `update_asset` |
| `INTEGRATIONS_READ` | `list_integration_subjects`, `get_integration_summary`, `list_integration_findings`, `get_integration_finding`, `list_integration_runs`, `get_integration_run`, `get_web_exposure_summary`, `list_web_exposures`, `list_web_components`, `list_github_webhook_deliveries`, `get_github_webhook_status`, `list_github_collectors` |
| `INTEGRATIONS_WRITE` | `list_integration_subjects`, `submit_integration_run`, `submit_github_dependabot_snapshot`, `import_github_repos`, the GitHub connection write tools, and the GitHub owner-resolution writes (`run_github_owner_discovery`, `confirm_github_repo_contact`, `reject_github_repo_contact`, `set_github_repo_owner_email`, `create_github_identity_link`, `delete_github_identity_link`, `import_github_identity_links`), `update_github_owner_email_mapping`, `import_github_owner_email_mappings`, and `create_github_repo_alert_exception`, `delete_github_repo_alert_exception` |
| `SCANS_READ` | `get_scans`, `get_asset_scan_results`, `search_products` |
| `VULNERABILITIES_READ` | `get_vulnerabilities`, `get_all_vulnerabilities_detail`, `get_all_accessible_vulnerabilities`, `get_asset_most_vulnerabilities`, `get_overdue_assets`, `add_vulnerability`, `deduplicate_vulnerabilities`, `list_products`, all `*_exception_request*` tools, `list_vulnerability_exceptions`, `delete_all_vulnerability_exceptions`, `get_vulnerability_heatmap`, `refresh_vulnerability_heatmap`, `get_top_accounts_by_finding_age`, `get_crowdstrike_last_import`, `import_github_repos` (or `INTEGRATIONS_WRITE`), `*_github_owner_email_mapping*`, `list_github_repositories`, `get_github_repository`, `list_github_repo_alerts`, `get_github_summary`, `get_github_import_run`, `list_github_import_runs`, `list_github_repo_contacts`, `list_github_identity_links`, `preview_github_repo_notifications`, `list_github_repo_notifications`, `list_github_repo_alert_exceptions` |
| `ASSESSMENTS_READ` | `list_aws_account_risk_assessments`, `list_account_onboarding_rules`, `preview_account_onboarding_rules` |
| `USER_ACTIVITY` | `list_users`, `add_user`, `delete_user`, `import_user_mappings`, `list_user_mappings`, `get_user_access_overview`, `list_/create_/delete_aws_account_sharing`, `simulate_account_onboarding` |
| `WORKGROUPS_WRITE` | `create_workgroup`, `delete_workgroup`, `assign_assets_to_workgroup`, `assign_users_to_workgroup`, `list_/add_/remove_workgroup_aws_account`, `list_/add_/remove_workgroup_ad_domain`, `link_workgroup_aws_accounts` |
| `NOTIFICATIONS_SEND` | `send_admin_summary`, `send_patch_notifications`, `send_exception_expiry_reminders`, `send_outdated_notifications`, `send_vulnerability_notifications`, `send_application_register_reminders`, `notify_new_accounts`, `send_github_repo_alerts`, `send_github_repo_notifications`, `notify_risk_assessment_respondent` |
| `TICKETS_SUBMIT` | `create_cyberdef_ticket`, `create_cyberdef_tickets`, `list_cyberdef_tickets`, `get_cyberdef_ticket`, `get_cyberdef_ticket_updates`, `set_cyberdef_ticket_status`, `add_cyberdef_ticket_comment` |
| `TICKETS_RESPOND` | `list_my_security_tickets`, `get_my_security_ticket`, `update_my_security_ticket_status`, `add_cyberdef_ticket_comment` |
| `ISMS_READ` | `get_isms_dashboard`, `get_isms_statement_of_applicability`, `list_isms_documents`, `list_isms_corrective_actions`, `list_isms_audits`, `get_isms_scope_document`, `preview_isms_scope_document` |
| `ISMS_WRITE` | `update_isms_scope`, `upsert_isms_scope_item`, `delete_isms_scope_item`, `upsert_isms_context_issue`, `upsert_isms_interested_party`, `upsert_isms_responsibility`, `upsert_isms_objective`, `suggest_isms_scope_items` |
| `ISMS_APPROVE` | `approve_isms_scope_document` |
| *(unmapped)* | `application_register` — see [Two permission maps](#two-permission-maps) |

`get_asset_most_vulnerabilities` and `get_overdue_assets` accept `VULNERABILITIES_READ` **or** `ASSETS_READ`.

### Two permission maps

A tool call passes through **two independent name→permission maps**, and a tool must appear in both to be usable. Both live in `src/backendng/.../mcp/McpToolPermissions.kt`:

| Map | Read by | Governs |
|---|---|---|
| `McpToolPermissions.LISTING` | `McpToolRegistry.getAuthorizedTools()` | which tools `tools/list` returns |
| `McpToolPermissions.CALLING` | `McpToolPermissionService.checkPermissionSetForTool()` | whether `tools/call` is allowed |

A tool missing from either map silently disappears (absent from `tools/list`) or is rejected with `PERMISSION_DENIED` on call, regardless of the caller's roles. Registration itself is automatic — every `@Singleton` `McpTool` bean is discovered by Micronaut — so adding a tool means adding it to **both** maps and to this document. The drift check is in [Keeping this document in sync](#keeping-this-document-in-sync).

Within a map, a tool is authorized when the caller holds **any** of the permissions listed for it.

## Tool reference

`*` marks a required argument. Roles are the ones re-checked inside the tool's `execute()`; "any" means no role gate beyond the permission intersection. "Deleg." marks tools that hard-fail with `DELEGATION_REQUIRED` when the API key has delegation disabled — note that `X-MCP-User-Email` itself is mandatory on every `tools/list` and `tools/call` regardless.

### Requirements

| Tool | Arguments | Roles | Deleg. |
|---|---|---|---|
| `get_requirements` | `search`, `usecase`, `norm`, `chapter`, `detailed`, `limit` (default 50, max 100), `offset` (max 10,000) | ADMIN, REQ, SECCHAMPION | ✓ |
| `export_requirements` | `format`* (`xlsx\|docx`) | ADMIN, REQ, SECCHAMPION | — |
| `add_requirement` | `shortreq`*, all optional content fields, `useCaseIds[]`, `normIds[]` | ADMIN, REQ, SECCHAMPION | ✓ |
| `update_requirement` | `requirementId`*, optional content fields, `clearFields[]`, `useCaseIds[]`, `normIds[]` | ADMIN, REQ, SECCHAMPION | ✓ |
| `set_requirement_use_cases` | `requirementId`*, `useCaseIds[]`* (complete replacement) | ADMIN, REQ, SECCHAMPION | ✓ |
| `delete_requirement` | `requirementId`*, `confirm`* (`true`) | ADMIN, REQ, SECCHAMPION | ✓ |
| `list_use_cases` | `search`, `page`, `pageSize` (max 100) | ADMIN, REQ, SECCHAMPION | ✓ |
| `create_use_case` | `name`* | ADMIN, REQ, SECCHAMPION | ✓ |
| `update_use_case` | `useCaseId`*, `name`* | ADMIN, REQ, SECCHAMPION | ✓ |
| `delete_use_case` | `useCaseId`*, `confirm`* (`true`) | ADMIN, REQ, SECCHAMPION | ✓ |
| `delete_all_requirements` | `confirm`* (boolean `true`) | ADMIN | — |

- `get_requirements` — `search` is full-text across title, description, usecase, example, chapter and norm (case-insensitive). `usecase`/`norm` match both the linked entity names and the legacy free-text fields. Responses include relationship IDs in `useCaseAssignments` and `normAssignments`; `detailed: true` adds legacy fields and timestamps.
- The complete two-step create/assign flow, update semantics, deletion order, JSON-RPC examples, and Paperclip contract are in [MCP requirement and use-case management](MCP_REQUIREMENT_MANAGEMENT.md).

### Releases

| Tool | Arguments | Roles | Deleg. |
|---|---|---|---|
| `list_releases` | `status` (`PREPARATION\|ALIGNMENT\|ACTIVE\|ARCHIVED`) | ADMIN / RELEASE_MANAGER | ✓ |
| `get_release` | `releaseId`*, `includeRequirements` (default false) | ADMIN / RELEASE_MANAGER | ✓ |
| `create_release` | `version`* (`MAJOR.MINOR.PATCH`), `name`*, `description` | ADMIN / REQADMIN | ✓ |
| `delete_release` | `releaseId`* | ADMIN / REQADMIN | ✓ |
| `set_release_status` | `releaseId`*, `status`* (`ACTIVE` only) | ADMIN / RELEASE_MANAGER | ✓ |
| `compare_releases` | `fromReleaseId`*, `toReleaseId`* | ADMIN / RELEASE_MANAGER | ✓ |

- `create_release` snapshots all current requirements; the new release starts in `PREPARATION`.
- `delete_release` refuses ACTIVE releases — activate another release first.
- `set_release_status` only accepts `ACTIVE`, and only from `PREPARATION` or `ALIGNMENT`. The previously ACTIVE release auto-archives; `ARCHIVED` is terminal. Use `start_alignment` to reach `ALIGNMENT`.
- `compare_releases` returns `summary{added,deleted,modified,unchanged}` plus per-requirement diffs.

### Alignment

| Tool | Arguments | Roles | Deleg. |
|---|---|---|---|
| `start_alignment` | `release_id`*, `send_notifications` (default true), `reviewer_user_ids[]` | ADMIN / RELEASE_MANAGER | ✓ |
| `get_alignment_status` | `session_id` \| `release_id`, `include_reviewers`, `include_feedback` | any (detail flags: ADMIN / RELEASE_MANAGER) | ✓ |
| `submit_review` | `session_id`*, `snapshot_id`*, `assessment`* (`OK\|CHANGE\|NOGO`), `comment` | REQ / ADMIN | ✓ |
| `finalize_alignment` | `session_id`*, `action`* (`complete_and_activate\|complete\|cancel`), `notes` | ADMIN / RELEASE_MANAGER | ✓ |

- Note the snake_case argument names — these four tools differ from the camelCase used elsewhere.
- `start_alignment` moves the release `PREPARATION → ALIGNMENT` and enrolls all REQ-role users unless `reviewer_user_ids` narrows the set.
- `get_alignment_status` takes **either** `session_id` or `release_id`. `include_reviewers`/`include_feedback` are rejected for callers without ADMIN or RELEASE_MANAGER.
- `submit_review` reviews a single requirement snapshot, not the whole release.
- `finalize_alignment` — `complete_and_activate` completes and sets the release ACTIVE; `complete` completes but leaves the release as-is; `cancel` aborts the alignment.

### Assets

| Tool | Arguments | Roles | Deleg. |
|---|---|---|---|
| `get_assets` | `page`, `pageSize` (max 500), `name`, `type`, `ip`, `owner`, `group` | any | — |
| `get_all_assets_detail` | `name`, `type`, `ip`, `owner`, `group`, `page`, `pageSize` (default 100, max 1000) | any | — |
| `get_asset_profile` | `assetId`*, `includeVulnerabilities`, `includeScanHistory`, `vulnerabilityLimit` (max 100), `scanHistoryLimit` (max 50) | any | — |
| `get_asset_complete_profile` | `assetId`*, `includeVulnerabilities`, `includeScanResults` | any | — |
| `get_asset_most_vulnerabilities` | `topN` (default 1, max 10) | any | — |
| `create_asset` | `name`*, `type`*, `owner`*, `ip`, `uri`, `description`, `criticality` (`CRITICAL\|HIGH\|MEDIUM\|LOW\|NA`), `adDomain`, `cloudAccountId`, `workgroupIds` | any, subject to placement rules | ✓ |
| `update_asset` | `assetId`* + any of `name`, `resetNameToCrowdStrike`, `type`, `owner`, `ip`, `uri`, `description`, `criticality`, `adDomain` | any | ✓ |
| `delete_asset` | `assetId`*, `forceTimeout` | ADMIN / SECCHAMPION | ✓ |
| `delete_all_assets` | `confirm`* (boolean `true`) | ADMIN / SECCHAMPION | ✓ |

- Ordinary creation requires an enabled directly joined workgroup in `workgroupIds`. Account/domain associations and workgroup grant mutations require ADMIN/SECCHAMPION. Owner/creator/uploader are metadata only.
- All read tools scope results through [unified asset access](../CLAUDE.md#unified-asset-access-any-of).
- `create_asset` rejects duplicate names case-insensitively and records the delegated user as `manualCreator`. `uri` accepts `http`, `https` or `urn` for endpoint-style assets.
- `update_asset` is a partial update with row-level access control — an inaccessible ID returns `NOT_FOUND`, not `FORBIDDEN`. Setting `name` creates a user-owned display-name override that later CrowdStrike imports preserve. Set `resetNameToCrowdStrike=true` (without `name`) to restore the latest source hostname and resume automatic hostname updates. The response includes `crowdStrikeHostname` and `nameOverridden`. Workgroup membership is changed with `assign_assets_to_workgroup`, not here.
- `delete_asset` cascades to vulnerabilities, scan results and exception requests; it returns the deleted counts and an audit-log id.

### Application register

| Tool | Arguments | Roles | Deleg. |
|---|---|---|---|
| `application_register` | `action`*, `id`, `search`, `assetIds[]`, `application{}` | read: any; write: ADMIN / SECCHAMPION | ✓ |

One tool, six actions selected by `action`:

| `action` | Extra arguments | Roles |
|---|---|---|
| `list` | `search` | any |
| `get` | `id`* | any |
| `create` | `application`* | ADMIN / SECCHAMPION |
| `update` | `id`*, `application`* | ADMIN / SECCHAMPION |
| `delete` | `id`* | ADMIN / SECCHAMPION |
| `replace_assets` | `id`*, `assetIds[]` | ADMIN / SECCHAMPION |

`application` object — required: `name`, `businessOwner`, `applicationManager`. Optional: `carId`, `criticality`, `operationalStatus`, `applicationTechnology`, `applicationArchitecture`, `lastQualityCheck` (ISO date), `informationClassification`, `processingOfPersonalData`, `icsRelevant`, `applicationExportControlRelevant`, `operationModel`, `productionOperatingHours`, `serviceOperatingHours`, `backupRecoveryUrl`, `incidentAssignmentGroup`, `notes`, `cmdbWorkspaceUrl`. A missing required field returns `VALIDATION_ERROR`; an insufficient role on a write action also surfaces as `VALIDATION_ERROR`.

`lastQualityCheck` is what `send_application_register_reminders` ages against.

### Vulnerabilities

| Tool | Arguments | Roles | Deleg. |
|---|---|---|---|
| `get_vulnerabilities` | `page`, `pageSize` (max 500), `cveId`, `severity[]` (`Critical\|High\|Medium\|Low\|Info`), `assetId`, `startDate`, `endDate`, `includeExcepted`, `includeInstallerFindings` | any | — |
| `get_all_vulnerabilities_detail` | `severity` (`CRITICAL\|HIGH\|MEDIUM\|LOW`), `assetId`, `minDaysOpen`, `page`, `pageSize` (default 100, max 1000), `includeExcepted` | any | — |
| `get_all_accessible_vulnerabilities` | `severity[]` (`CRITICAL\|HIGH\|MEDIUM\|LOW`), `includeExcepted`, `limit` (default 5000, max 20000) | any | — |
| `get_overdue_assets` | `page`, `size` (max 100), `minSeverity`, `searchTerm` | ADMIN / VULN | ✓ |
| `add_vulnerability` | `hostname`*, `cve`*, `criticality`* (`CRITICAL\|HIGH\|MEDIUM\|LOW`), `daysOpen`, `owner` | ADMIN / VULN | ✓ |
| `deduplicate_vulnerabilities` | *(none)* | ADMIN | ✓ |
| `get_vulnerability_heatmap` | *(none)* | any | — |
| `refresh_vulnerability_heatmap` | *(none)* | ADMIN | — |
| `get_top_accounts_by_finding_age` | `limit` (1–50, default 10) | ADMIN | ✓ |
| `list_products` | `search` | ADMIN / SECCHAMPION | ✓ |

- `includeInstallerFindings` (default `false`, matching the web UI) hides findings whose affected product is an
  installer or setup payload (`Chrome Installer`, `Photon Setup`). Like `includeExcepted` it is applied in Kotlin
  after the page is fetched, so `total` reflects the filtered page — see `docs/CROWDSTRIKE_IMPORT.md`
  §Installer / setup payload classification.
- `severity` is an **array** on `get_vulnerabilities` and `get_all_accessible_vulnerabilities`, but a plain **string** on `get_all_vulnerabilities_detail`. The casing also differs: `get_vulnerabilities` uses `Critical|High|…`, the others `CRITICAL|HIGH|…`.
- `includeExcepted` defaults to `false` everywhere — excepted findings are hidden unless asked for.
- `get_all_accessible_vulnerabilities` is the single-call, unpaginated view over every asset the caller can reach. The response carries `total`/`returned`/`truncated` so callers can tell when `limit` clipped the result.
- `get_overdue_assets` applies the same unified asset access as the REST endpoint for non-admins.
- `add_vulnerability` auto-creates the asset when `hostname` is unknown (owner defaults to `MCP-IMPORT`). It returns both `id` (DB primary key) and `vulnerabilityId` (the CVE). `daysOpen` backdates the finding and exists for test fixtures.
- `deduplicate_vulnerabilities` keeps the oldest row per `(CVE id, product)` per asset and returns `totalDuplicatesRemoved`, `assetsAffected` and per-asset `details[]`.
- `get_vulnerability_heatmap` returns per-asset severity counts plus a `heatLevel`: `RED` = any CRITICAL or HIGH > 100; `YELLOW` = 1–100 HIGH; `GREEN` = neither. ADMIN/SECCHAMPION see all assets, everyone else is scoped by unified access.
- `get_top_accounts_by_finding_age` ranks AWS accounts by their oldest still-open, non-excepted finding. Returns `accounts[]` (`awsAccountId`, `accountName` — never null, falls back to the bare 12-digit id — `oldestFindingFirstSeenAt`, `oldestFindingDaysOpen`, `oldestFindingCve`, `oldestFindingSeverity`, `oldestFindingAssetName`, `oldestFindingAssetInstanceId`, `openFindingCount`, `affectedAssetCount`) and `count`. Backs `GET /api/admin/account-finding-age/top` and CLI `send-account-finding-age-report`. Non-ADMIN gets `ADMIN_REQUIRED`.

### Exception requests (the approval workflow)

| Tool | Arguments | Roles | Deleg. |
|---|---|---|---|
| `create_exception_request` | `subject`*, `scope`*, `reason`*, `expirationDate`*, `vulnerabilityId`, `kind`, `subjectValue`, `scopeValue`, `assetId`, `validateOnly` | any (ALL_VULNS gated) | ✓ |
| `get_my_exception_requests` | `status` (`PENDING\|APPROVED\|REJECTED\|EXPIRED\|CANCELLED`), `page`, `size` (max 100) | any (own rows) | ✓ |
| `get_my_exception_request_summary` | *(none)* | any (own rows) | ✓ |
| `get_exception_request` | `requestId`* | requester, or ADMIN / SECCHAMPION | ✓ |
| `get_pending_exception_requests` | `page`, `size` (max 100) | ADMIN / SECCHAMPION | ✓ |
| `get_exception_request_statistics` | `dateRange` (`7days\|30days\|90days\|alltime`, default `30days`), `topLimit` (default 10, max 50) | ADMIN / SECCHAMPION | ✓ |
| `approve_exception_request` | `requestId`*, `comment` (≤1024) | ADMIN / SECCHAMPION | ✓ |
| `reject_exception_request` | `requestId`*, `comment`* (10–1024) | ADMIN / SECCHAMPION | ✓ |
| `cancel_exception_request` | `requestId`* | requester only, PENDING only | ✓ |
| `delete_exception_request` | `requestId`* | requester only | ✓ |
| `reconcile_exception_requests` | *(none)* | ADMIN | ✓ |

- **`create_exception_request`** — `reason` is 50–2048 characters, `expirationDate` is a future ISO-8601 date. The request is described on two axes: `subject` (`ALL_VULNS|PRODUCT|CVE`, *what* is excepted) × `scope` (`GLOBAL|IP|ASSET|AWS_ACCOUNT|OS`, *where* it applies).
  - `subjectValue` — product name pattern (`subject=PRODUCT`) or comma-separated CVE list (`subject=CVE`); null for `ALL_VULNS`.
  - `scopeValue` — IP (`scope=IP`), 12-digit AWS account id (`scope=AWS_ACCOUNT`), or an OS-version substring matched case-insensitively against `Asset.osVersion` (`scope=OS`, suppressing the CVEs on every matching asset); null for `GLOBAL`/`ASSET`.
  - `assetId` — required for `scope=ASSET`.
  - `vulnerabilityId` — required unless `kind=NO_EDR`.
  - Third axis `kind` (`VULNERABILITY` default | `NO_EDR`): **`NO_EDR`** records "this asset cannot run an EDR agent". It requires `scope=ASSET` + `assetId`, takes no `vulnerabilityId`/`subjectValue`/`scopeValue`, is stored with the filler `subject=ALL_VULNS`, **suppresses nothing**, and only removes the asset from the EDR-coverage KPI denominator. Unlike a real `ALL_VULNS` request it does *not* need ADMIN/VULN, but the caller must be able to access the named asset.
  - `validateOnly: true` checks the request against the spec invariants and returns success **without persisting** — a dry run.
  - ADMIN/SECCHAMPION requests are auto-approved; the response carries `autoApproved`.
- **`get_exception_request`** returns the full row: ids, CVE, asset name/IP, subject/scope/values, reason, expiration, status, `autoApproved`, reviewer, review date and comment, timestamps.
- **`get_my_exception_request_summary`** returns `totalRequests` plus `approvedCount`, `pendingCount`, `rejectedCount`, `expiredCount`, `cancelledCount`.
- **`get_pending_exception_requests`** is FIFO-sorted.
- **`get_exception_request_statistics`** returns `totalRequests`, `approvalRatePercent`, `averageApprovalTimeHours`, `requestsByStatus`, `topRequesters[]` and `topCVEs[]` over the chosen window.
- **`delete_exception_request`** removes the request row permanently, and for an APPROVED request also deletes the underlying `VulnerabilityException` so the CVE stops being suppressed. Contrast `cancel_exception_request`, which only withdraws a still-PENDING request. Both are restricted to the original requester.
- **`reconcile_exception_requests`** is operator maintenance: it rebuilds missing `VulnerabilityException` rows for APPROVED requests. Returns `scanned`, `alreadyConsistent`, `repaired`, `failed`, `failureReasons`.

### Vulnerability exceptions (what is actually in effect)

| Tool | Arguments | Roles | Deleg. |
|---|---|---|---|
| `list_vulnerability_exceptions` | `activeOnly`, `subject`, `scope`, `kind`, `includeAffectedCount` | ADMIN / SECCHAMPION / VULN | ✓ |
| `delete_all_vulnerability_exceptions` | `confirm`* (string `"DELETE_ALL"`) | ADMIN | ✓ |

- `list_vulnerability_exceptions` lists the `VulnerabilityException` rows themselves, not the request workflow. `activeOnly: true` drops expired rows (default `false`). `kind` filters `VULNERABILITY` vs `NO_EDR`; omit for both. `includeAffectedCount` (default `true`) adds how many current vulnerabilities each exception matches — always `0` for `NO_EDR`, which waives nothing. Each row returns id, kind, subject, scope, subjectValue, scopeValue, assetId/assetName, expirationDate, reason, createdBy, timestamps, `isActive`, `affectedVulnerabilityCount`.
- `delete_all_vulnerability_exceptions` requires the literal string `"DELETE_ALL"` in `confirm` — a template that omits the field cannot wipe data. Returns `deletedCount`.

### Scans and products

| Tool | Arguments | Roles | Deleg. |
|---|---|---|---|
| `get_scans` | `page`, `pageSize` (max 500), `scanType` (`nmap\|masscan`), `uploadedBy`, `startDate`, `endDate` | any | — |
| `get_asset_scan_results` | `portMin`, `portMax` (1–65535), `service`, `state` (`open\|filtered\|closed`), `page`, `pageSize` (default 100, max 1000) | any | — |
| `search_products` | `page`, `pageSize` (max 500), `service`, `stateFilter` (`open\|filtered\|closed\|all`, default `open`) | any | — |

### Workgroups

All ADMIN-only, all require delegation.

| Tool | Arguments |
|---|---|
| `create_workgroup` | `name`* (1–100 chars), `description` (≤512) |
| `delete_workgroup` | `workgroupId`* |
| `assign_assets_to_workgroup` | `workgroupId`*, `assetIds[]`* |
| `assign_users_to_workgroup` | `workgroupId`*, `userIds[]`* |
| `list_workgroup_aws_accounts` | `workgroupId`* |
| `add_workgroup_aws_account` | `workgroupId`*, `awsAccountId`* (exactly 12 digits) |
| `remove_workgroup_aws_account` | `workgroupId`*, `awsAccountId`* |
| `list_workgroup_ad_domains` | `workgroupId`* |
| `add_workgroup_ad_domain` | `workgroupId`*, `adDomain`* |
| `remove_workgroup_ad_domain` | `workgroupId`*, `adDomain`* |
| `link_workgroup_aws_accounts` | `dryRun` |

- `delete_workgroup` cascades the user and asset associations.
- AWS-account and AD-domain assignments grant asset access to **direct** workgroup members only (criteria 9 and 10 of unified asset access).

### Users

All ADMIN-only, all require delegation.

| Tool | Arguments |
|---|---|
| `list_users` | *(none)* |
| `add_user` | `username`*, `email`*, `password`*, `roles[]`, `mfaEnabled` |
| `delete_user` | `userId`* |

- `add_user` — `roles` defaults to `["USER","VULN","REQ"]` (not `["USER"]`); valid values are `USER`, `ADMIN`, `VULN`, `RELEASE_MANAGER`, `REQ`, `RISK`, `SECCHAMPION`, `REQADMIN`, `REPORT`. `mfaEnabled` defaults to `false`. Both `username` and `email` must be unique.
- `delete_user` takes the numeric **user id**, not an email.

### User mappings, AWS account risk assessments and onboarding

Delegation required throughout. Most are ADMIN-only; the three onboarding tools also accept SECCHAMPION, mirroring `AccountOnboardingController`.

| Tool | Arguments | Roles | Deleg. |
|---|---|---|---|
| `import_user_mappings` | `mappings[]`*, `dryRun`, `notifyNewAccounts`, `notifyAddress`, `startRiskAssessment`, `riskAssessmentUseCase`, `riskAssessmentDeadlineDays`, `onboardingMode`, `sendWelcomeEmail`, `questionnaireExpiryDays` | ADMIN | yes |
| `link_workgroup_aws_accounts` | `dryRun` | ADMIN | yes |
| `get_user_access_overview` | `email` (required, exact), `page`, `size` (1..500) | delegated ADMIN | yes |
| `list_user_mappings` | `email`, `page`, `size` (max 100) | ADMIN | yes |
| `list_aws_account_risk_assessments` | `awsAccountId`, `ownerEmail`, `status`, `limit` (1–100, default 20) | ADMIN | yes |
| `simulate_account_onboarding` | `awsAccountId`*, `ownerEmail`*, `mode` or `useDefaultSettings`, `riskAssessmentUseCase`, `riskAssessmentDeadlineDays` (1–3650), `questionnaireExpiryDays` (1–90), `sendWelcomeEmail`, `dryRun` | ADMIN, SECCHAMPION | yes |
| `list_account_onboarding_rules` | `activeOnly` (default `true`) | ADMIN, SECCHAMPION | yes |
| `preview_account_onboarding_rules` | `answers[]`* (`{questionKey`*, `choiceKeys[]`*`}`) | ADMIN, SECCHAMPION | yes |

- **`import_user_mappings`** — `mappings` holds up to 1000 entries, each with `email`* plus at least one of `awsAccountId` (12 digits) or `domain`. Optionally starts a risk assessment for the owner of every brand-new AWS account the import introduces: `startRiskAssessment` (bool), `riskAssessmentUseCase` (required when it is true), `riskAssessmentDeadlineDays` (1..3650, default `7`). Returns counts `created`, `createdPending` (user does not exist yet), `skipped`, `errors[]`, plus `newAccounts[]` (`awsAccountId`, `emails`) and `riskAssessments[]` (`awsAccountId`, `ownerEmail`, `riskAssessmentId`, `assessor`, `endDate`, `useCase`, `releaseVersion`, `requirementCount`, `skipped`, `skipReason`, `error`). A `riskAssessments[]` entry carries **either** `error` (creation or notification failed; a created assessment ID may still be present) **or** `skipped`/`skipReason` (the pair already had an open assessment — an idempotent no-op; do not report it as a failure). Runs the same code path as REST `POST /api/user-mappings/bulk` and CLI `manage-user-mappings import`, so brand-new-account detection is identical. Assessments are pinned to the ACTIVE requirements release; the call is rejected with `VALIDATION_ERROR` when none exists or it carries no requirements for the use case. `onboardingMode` (`WELCOME_ONLY` | `DIRECT` | `GUIDED`) selects what happens for the owner instead; omitting it falls back to `startRiskAssessment`, which on its own means `DIRECT` with no welcome mail — byte-identical to the behaviour before onboarding modes existed. `sendWelcomeEmail` overrides that, and `questionnaireExpiryDays` (1..90, default 14) sets how long a `GUIDED` link lives. The result gains `onboarding[]` with the same three shapes as `riskAssessments[]`. Combining `startRiskAssessment` with a non-`DIRECT` mode is a `VALIDATION_ERROR`. See `docs/AWS_ACCOUNT_RISK_ASSESSMENT.md` and `docs/ACCOUNT_ONBOARDING.md`.

Risk-assessment automation also supports asset bases: `create_risk_assessment`
accepts exactly one of `awsAccountId` or an accessible `assetId`. Suppliers are
assets with `type = SUPPLIER`. `start_ai_risk_assessment` (ADMIN/SECCHAMPION,
`ASSESSMENTS_WRITE`) starts the audited OpenRouter online-research draft job;
`get_ai_risk_assessment_job` (`ASSESSMENTS_READ`) provides polling-friendly
progress and cost. Neither tool submits or accepts answers. See
`docs/SUPPLIER_RISK_ASSESSMENT.md`.

- **`display_name` → workgroup linking.** Each `import_user_mappings` entry may carry `displayName`. It is stored on the mapping and links `awsAccountId` to the workgroup named **`aws-<displayName>`** (matched case-insensitively, **created** when missing), which grants that workgroup access to the account's assets — unified asset access rule #9. The result then carries `workgroupLinks` (`processed`, `workgroupsCreated`, `linked`, `alreadyLinked`, `failed`, `dryRun`, `truncated` / `reportTruncated` / `inputTruncated`, `statusReasonCounts`, `staleAccounts` / `staleLinks`, `links[]` with failures first); it is absent entirely when no entry carried a display name. An `alreadyLinked` row is an idempotent no-op, never a failure. A display name that cannot be a workgroup name (`Workgroup.name` allows letters, digits, spaces and hyphens, max 100 chars including the `aws-` prefix) is an error row and no workgroup is created for it.

- **`link_workgroup_aws_accounts`** — the correction path for the above: re-links every account whose stored display name has no workgroup assignment yet, with no file involved. Use it for mappings imported before display names were captured, or when the matching workgroup did not exist at import time. `dryRun` reports without creating or assigning. Returns the same `workgroupLinks` shape (as the top-level result). Idempotent; existing assignments are never removed, so an account renamed between imports keeps its old workgroup alongside the new one. Same code path as REST `POST /api/user-mappings/link-workgroup-accounts` and CLI `manage-user-mappings link-workgroups`. See `docs/AWS_ACCOUNT_WORKGROUP_LINKING.md`.
- **`get_user_access_overview`** reports a target email's effective SecMan AWS accounts, AD domains, current assets and grant reasons through the shared REST/CLI service. Requires `USER_ACTIVITY` and ADMIN delegation. Preserves configured grants without current assets and distinguishes partial visibility from whole-account access. See [full contract, examples and errors](USER_ACCESS_OVERVIEW.md#mcp).
- **`list_user_mappings`** returns the full `UserMappingDto` (id, email, awsAccountId, domain, userId, isFutureMapping, applied/created/updatedAt). `email` is a case-insensitive partial match.
- **Saved onboarding settings:** set `notifyNewAccounts: true` on `import_user_mappings` to apply the web-configured welcome-only (default) or direct-assessment policy. `notifyAddress` is optional and adds an operator summary. Explicit `onboardingMode` or legacy `startRiskAssessment` takes precedence.

- **`simulate_account_onboarding`** runs the whole onboarding path against an AWS account id and email address you supply — the *same* code path a real import runs, not a mock — so the welcome mail and the guided questionnaire can be exercised without waiting for a real account. `mode` is `WELCOME_ONLY` | `DIRECT` | `GUIDED`; `riskAssessmentUseCase` is required for explicit `DIRECT`. Alternatively, omit `mode` and set `useDefaultSettings: true` to use the saved policy. DIRECT simulation creates a marked assessment and excludes automatic AWS deadline reminders. Returns `onboarding[]` and `riskAssessments[]` in the shapes above. **It really sends mail** unless `dryRun` is true, so it is rate limited (20 live runs per actor per hour), every simulated message says it is a test and names the actor, and the invite is stamped `simulated`. The invite **id** is returned; the token never is.

### Complete risk-assessment lifecycle

| Tool | Required arguments | Permission |
|---|---|---|
| `create_risk_assessment` | `awsAccountId` (12 digits), `useCaseIds` (one or more), `assessorEmail`, `respondentEmail`, `endDate` | `ASSESSMENTS_WRITE` |
| `notify_risk_assessment_respondent` | `assessmentId`; optional `dryRun`, `respondentEmail` | `NOTIFICATIONS_SEND` |
| `list_risk_assessments` | none; optional `status`, `openOnly`, `assessmentType`, `useCaseName`, `page`, `pageSize` | `ASSESSMENTS_READ` |
| `get_risk_assessment_questionnaire` | `assessmentId` | `ASSESSMENTS_READ` |
| `get_risk_assessment_answers` | `assessmentId` | `ASSESSMENTS_READ` |
| `save_risk_assessment_answers` | `assessmentId`, `answers[]` | `ASSESSMENTS_EXECUTE` |
| `submit_risk_assessment` | `assessmentId` | `ASSESSMENTS_EXECUTE` |
| `manage_assessment_assignment` | `assessmentId`, `action` (LIST/ASSIGN/REVOKE/REOPEN); action-specific assignment fields | `ASSESSMENTS_WRITE`, ADMIN/SECCHAMPION |
| `evaluate_risk_assessment` | `assessmentId` | `ASSESSMENTS_READ` |
| `get_risk_assessment_statistics` | optional exact `useCaseName` | `ASSESSMENTS_READ` |

`create_risk_assessment` stores an `AWS_ACCOUNT` basis referencing the account
record directly. It never creates or requires an asset. Requirements from all
selected use cases form the questionnaire union. New clients use `useCaseIds`
(1–50 unique IDs); deprecated `useCaseId` remains accepted by itself for
compatibility. Creation is limited to
delegated ADMIN and SECCHAMPION users. Read results include `awsAccountId` so
Paperclip does not need to interpret the internal numeric `basisId`.

`notify_risk_assessment_respondent` checks the selected active respondent
assignment and its unanswered requirements. Assigned assessors, ADMIN and
SECCHAMPION may notify; requestor status grants nothing. Supply `respondentEmail`
when multiple sections are open. Registered users receive an authenticated link;
accountless users receive an assignment/version-bound capability. `dryRun:true`
returns counts without sending. Live sends have an atomic per-assignment
24-hour cooldown and recheck current authority at delivery and retries.

`create_use_case`, the `add_requirement.useCaseIds` extension,
`create_risk_assessment`, `list_risk_assessments`,
`get_risk_assessment_questionnaire`, `get_risk_assessment_answers`, `save_risk_assessment_answers`,
`submit_risk_assessment`, `notify_risk_assessment_respondent`, and
`evaluate_risk_assessment` make creation through
evaluation available to delegated MCP clients. `list_risk_assessments` supports
the concrete open-by-use-case query with `status: "STARTED"` and `useCaseName`.
The answer and submit operations require the assigned respondent; evaluation
requires an assigned assessor, ADMIN, or SECCHAMPION. USER-only respondents can answer their assigned sections. Evaluation never creates final acceptance; that action requires an independent human through REST/UI. See
[MCP risk-assessment lifecycle](MCP_RISK_ASSESSMENT_LIFECYCLE.md) for schemas,
PaperclipAI envelopes, permission requirements, and the holistic E2E driver.

- **`list_risk_assessments`** — optional filters: `status` (`STARTED` | `COMPLETED`, case-insensitive), `openOnly` (boolean, default `false`; equivalent to `status: "STARTED"`), `assessmentType` (`DEMAND` | `ASSET` | `AWS_ACCOUNT`, case-insensitive), `useCaseName` (exact, case-insensitive), `page` (default `0`) and `pageSize` (1–100, default `20`). `openOnly: true` combined with any non-`STARTED` status is rejected, never silently resolved. Type, status and visibility predicates are applied in the database query, so `totalElements` and `totalPages` are exact for every filter combination. The response gains `filtersApplied` (`status`, `openOnly`, `assessmentType`, `useCaseName`; `null` when unset) reporting the effective normalized filters — `openOnly: true` alone reports `status: "STARTED"`. Each summary carries `assessmentType` as a documented alias of the legacy `basisType` (always identical values; existing readers of `basisType` are unaffected). Example — the open AWS-account assessments: `{"openOnly": true, "assessmentType": "AWS_ACCOUNT", "page": 0, "pageSize": 20}`. A request failing validation returns `VALIDATION_ERROR`: an unknown `status`, `openOnly: true` with `status: "COMPLETED"`, an unknown `assessmentType`, or `page` < 0 / `pageSize` outside 1–100.

### Statistics for automation

| Tool | Arguments | Roles | Permission |
|---|---|---|---|
| `get_secman_statistics` | *(none)* | ADMIN | `SYSTEM_INFO` |
| `get_my_security_statistics` | *(none)* | ADMIN, VULN, SECCHAMPION | `VULNERABILITIES_READ` |
| `get_risk_assessment_statistics` | optional exact `useCaseName` | ADMIN, RISK, SECCHAMPION | `ASSESSMENTS_READ` |

The global tool returns estate counts plus users logged in during a rolling
seven-day window. The security tool follows unified asset access and returns a
severity distribution. The assessment tool reports visible workflow counts and
supports cheap use-case-specific heartbeats. See
[MCP statistics for automation](MCP_STATISTICS.md) for schemas, example calls,
response semantics, privacy boundaries, and the recommended Paperclip pattern.
- **`list_account_onboarding_rules`** returns the configured questions and the rules mapping answer combinations to use cases: `questionCount`, `choiceCount`, `activeRuleCount`, `hasDefaultRule`, `reachableUseCases[]`, `reachableRequirementCount`, `releaseVersion`, and `rules[]` (`name`, `description`, `isDefault`, `active`, `combination[]` as `questionKey=choiceKey`, `useCases[]`). `hasDefaultRule` is surfaced at the top because without a fallback, an owner whose answers match nothing is told to wait for a human.
- **`preview_account_onboarding_rules`** resolves a set of answers to the use cases they would scope an assessment to, **writing nothing and consuming no invite**. Returns `matchedRules[]`, `useCases[]`, `requirementCount`, `usedDefault`, `releaseVersion`, `failure` (`NO_RULE_MATCHED` | `EMPTY_QUESTIONNAIRE` | `NO_ACTIVE_RELEASE`, or null). Every matching rule contributes — the result is the union, deduplicated. An unknown question or choice key is a `VALIDATION_ERROR`, never silently ignored: dropping one would resolve a different combination than the caller asked about.
- **`list_aws_account_risk_assessments`** lists only the assessments auto-started by an import — manually created ones never appear. `ownerEmail` matches case-insensitively; `status` is e.g. `STARTED`. Returns `assessments[]` (`riskAssessmentId`, `awsAccountId`, `ownerEmail`, `useCase`, `releaseVersion` and `releaseName` — the requirements version the assessment is measured against, `null` for assessments started before release pinning — `assessor`, `respondent`, `startDate`, `endDate`, `status`, `reminderTwoDaysSentAt`, `reminderOneDaySentAt`, `createdAt`) and `count`.

### AWS account sharing

ADMIN-only, delegation required.

| Tool | Arguments |
|---|---|
| `list_aws_account_sharing` | `page`, `size` (max 100) |
| `create_aws_account_sharing` | `sourceUserId`*, `targetUserId`*, `awsAccountIds[]` |
| `delete_aws_account_sharing` | `id`* |

- Sharing is directional and non-transitive: the target sees the source's accounts, never the reverse.
- `create_aws_account_sharing` validates that the two users are distinct and exist, that the source has at least one AWS mapping, and that no duplicate rule exists. Omitted or empty `awsAccountIds` shares **all** of the source's accounts (legacy default); a non-empty list shares only those accounts and each must match one of the source's actual mappings.
- `list_aws_account_sharing` returns the rules with source/target user info and a shared-account count.

### GitHub repositories

Delegation required. See `docs/GITHUB_REPOS.md`.

| Tool | Arguments | Roles |
|---|---|---|
| `import_github_repos` | `wait`, `timeoutSeconds` (1-900, default 300) | ADMIN / VULN · `VULNERABILITIES_READ` or `INTEGRATIONS_WRITE` |
| `get_github_import_run` | `runId` (latest when omitted) | ADMIN / VULN / SECCHAMPION |
| `list_github_import_runs` | `page`, `size` (max 100) | ADMIN / VULN / SECCHAMPION |
| `send_github_repo_alerts` | `dryRun`, `thresholdDays` (default 30), `force`, `onlyEmail`, `allowedDomains` (exact domains; omitted = no restriction, empty = nothing allowed) | ADMIN |
| `preview_github_repo_notifications` | `policy`* (`digest`, `non-decrease`, `new-critical`), `minSeverity` (`critical`, `high`, `medium`; default `high`), `allowedDomains`, `onlyRepositoryId` | ADMIN / VULN / SECCHAMPION · `VULNERABILITIES_READ` |
| `send_github_repo_notifications` | as the preview plus `retryFailed`, `force`, `confirm`* (must be `true`, else `CONFIRMATION_REQUIRED`) | ADMIN / SECCHAMPION · `NOTIFICATIONS_SEND` |
| `list_github_repo_notifications` | `policy`, `status`, `page`, `size` (max 200) | ADMIN / VULN / SECCHAMPION · `VULNERABILITIES_READ` |
| `list_github_repo_alert_exceptions` | `repositoryId`, `page`, `size` | ADMIN / VULN / SECCHAMPION · `VULNERABILITIES_READ` |
| `create_github_repo_alert_exception` | `repositoryId`*, `reason`*, `expirationDate` (ISO-8601, future) | ADMIN / VULN · `INTEGRATIONS_WRITE` |
| `delete_github_repo_alert_exception` | `id`* | ADMIN / VULN · `INTEGRATIONS_WRITE` |
| `submit_github_dependabot_snapshot` | the `dependabot-snapshot-v1` page (`schemaVersion`*, `scannerId`*, `instance`*, `collectedAt`*, `complete`*, `repositories`*; max 500, 5 MiB) | ADMIN who is the scanner's assigned service user · `INTEGRATIONS_WRITE` |
| `list_github_collectors` | *(none)* | ADMIN · `INTEGRATIONS_READ` |
| `list_github_webhook_deliveries` | `page`, `size` (max 100) | ADMIN · `INTEGRATIONS_READ` |
| `get_github_webhook_status` | `connectionId` (all connections when omitted) | ADMIN · `INTEGRATIONS_READ` |
| `list_github_owner_email_mappings` | *(none)* | ADMIN / VULN / SECCHAMPION |
| `create_github_owner_email_mapping` | `owner`*, `email`* | ADMIN / VULN |
| `update_github_owner_email_mapping` | `id`*, `email`* | ADMIN / VULN · `INTEGRATIONS_WRITE` |
| `import_github_owner_email_mappings` | `rows`* (`[{owner, email}]`, 1-1000; existing owners are skipped, invalid rows reported by number) | ADMIN / VULN · `INTEGRATIONS_WRITE` |
| `delete_github_owner_email_mapping` | `id`* | ADMIN / VULN |
| `discover_github_owner_email_mappings` | `dryRun` | ADMIN / VULN |
| `list_github_connections` | *(none)* | ADMIN · `INTEGRATIONS_READ` |
| `get_github_connection` | `id`* | ADMIN · `INTEGRATIONS_READ` |
| `test_github_connection` | `id`* | ADMIN · `INTEGRATIONS_READ` |
| `update_github_connection` | `id`*, `displayName`, `apiBaseUrl`, `allowedOrganizations`, `installationId`, `organization`, `ownerDiscoveryEnabled` | ADMIN · `INTEGRATIONS_WRITE` |
| `set_github_connection_enabled` | `id`*, `enabled`* | ADMIN · `INTEGRATIONS_WRITE` |
| `delete_github_connection` | `id`*, `confirm`* (must be `true`) | ADMIN · `INTEGRATIONS_WRITE` |
| `run_github_owner_discovery` | `dryRun`, `repositoryIds` (max 200), `limit` (1-1000, default 200) | ADMIN / VULN · `INTEGRATIONS_WRITE` |
| `list_github_repo_contacts` | `repositoryId`* | ADMIN / VULN / SECCHAMPION · `VULNERABILITIES_READ` |
| `confirm_github_repo_contact` | `repositoryId`*, `contactId`* | ADMIN / VULN / SECCHAMPION · `INTEGRATIONS_WRITE` |
| `reject_github_repo_contact` | `repositoryId`*, `contactId`* | ADMIN / VULN / SECCHAMPION · `INTEGRATIONS_WRITE` |
| `set_github_repo_owner_email` | `repositoryId`*, `ownerEmail` (null clears) | ADMIN / VULN · `INTEGRATIONS_WRITE` |
| `list_github_identity_links` | `search`, `page`, `size` (max 200) | ADMIN · `VULNERABILITIES_READ` |
| `create_github_identity_link` | `instance`*, `login`*, `email`* | ADMIN · `INTEGRATIONS_WRITE` |
| `delete_github_identity_link` | `id`* | ADMIN · `INTEGRATIONS_WRITE` |
| `import_github_identity_links` | `rows`* (`[{instance, login, email}]`, max 1000) | ADMIN · `INTEGRATIONS_WRITE` |
| `list_github_repositories` | `instance`, `status`, `unowned`, `minSeverity`, `q`, `includeRemoved`, `page`, `size` (max 200) | ADMIN / VULN / SECCHAMPION |
| `get_github_repository` | `id`* | ADMIN / VULN / SECCHAMPION |
| `list_github_repo_alerts` | `repositoryId`*, `severity` | ADMIN / VULN / SECCHAMPION |
| `get_github_summary` | *(none)* | ADMIN / VULN / SECCHAMPION |

- `import_github_repos` is **asynchronous**: it starts the GitHub import (every repository reachable through **every enabled GitHub App connection**, all installations, open critical/high/medium/low Dependabot alert counts, one finding snapshot per run) as a background run and returns the run `{runId, run, timedOut, message}`. With `wait: true` it polls until the run ends or `timeoutSeconds` passes (cap 900); after a timeout the run is still `RUNNING` and `get_github_import_run {runId}` reads it later. `IMPORT_RUNNING` (with `details.runningRunId`) while another import holds the lease, `NO_GITHUB_CONFIG` when no enabled connection exists (Admin → GitHub App). The permission change is announced: the tool keeps `VULNERABILITIES_READ` and **also accepts `INTEGRATIONS_WRITE`** for one release; after that only `INTEGRATIONS_WRITE` will do (the remaining GitHub write tools follow in a later phase). `get_github_import_run` and `list_github_import_runs` read the run history (statuses `RUNNING`, `SUCCESS`, `PARTIAL`, `FAILURE`; `rateLimited`; `errors[]`). Mirrors CLI `import-github-repos` and `github-import-runs`.
- **GitHub connection tools** mirror `/api/github-config` (ADMIN only). They never accept or return secrets: there is **no tool that creates a connection or sets a private key or webhook secret** (a key sent over MCP would pass through the AI client's context and logs — create connections and rotate secrets in the admin UI). `update_github_connection` refuses `privateKey`, `privateKeyPem`, `webhookSecret`, `secret`, `token` and any other unknown argument (`VALIDATION_ERROR`); blank text values clear a pin or filter. `delete_github_connection` needs `confirm: true` (`CONFIRMATION_REQUIRED` otherwise). Connection output: `{id, displayName, appId, instanceHost, apiBaseUrl, installationId, organization, allowedOrganizations[], enabled, ownerDiscoveryEnabled, privateKeyConfigured, webhookSecretConfigured, createdAt, updatedAt}`. `test_github_connection` returns the installations with `permissionsGranted`, `permissionsMissing` (required) and `optionalMissing`.
- **GitHub repository tools** mirror `GET /api/github/repositories`, `/{id}`, `/{id}/alerts` and `/api/github/summary`: `list_github_repositories` filters by `instance` (web host), `status` (`OK`, `DISABLED`, `FORBIDDEN`, `ERROR`, `UNKNOWN`), `unowned` (no effective recipients), `minSeverity` (`critical`, `high`, `medium`, `low`), `q`; each repository carries `recipients` (`[{email, source, confidence}]`), `unowned`, `ownerPropertyInvalid` and `bestSuggestion`; removed repos are hidden unless `includeRemoved`. `get_github_summary` returns totals per instance and severity plus unowned and not-OK counts.
- `send_github_repo_alerts` alerts owners whose open high+critical count has not decreased over `thresholdDays` (baseline = newest snapshot at least that old; alert when current `> 0` and `>=` baseline). `force` bypasses the non-decrease comparison and alerts every eligible owner with open high/critical alerts, including repos with no baseline snapshot yet. `onlyEmail` restricts the run to repos that list that address among their recipients (case-insensitive). Returns `reposAlerted`, `reposExcepted[]` (active `github_repo_alert_exception`), `unmappedRepos[]` (no effective recipient; `alertedRepos[].recipients` lists all recipients, `ownerEmail` the first), `reposSkippedInsufficientHistory[]`, `recipients[]`. Mirrors CLI `alert-github-repo-owners`.
- `update_github_owner_email_mapping` and `import_github_owner_email_mappings` complete the mapping CRUD (REST `PUT /api/github/owner-email-mappings/{id}` and the CSV upload). They need `INTEGRATIONS_WRITE`, while the older `create_/delete_/discover_github_owner_email_mapping*` tools keep `VULNERABILITIES_READ` until they are moved in the same announced step as `import_github_repos`. The complete REST-to-tool mapping, with the approved exceptions, is in `docs/GITHUB_REPOS.md` (MCP parity).
- `create_github_owner_email_mapping` returns 409 if the owner is already mapped. A mapping is the ORG_MAPPING source (MEDIUM) of the owner resolution and **no longer writes `ownerEmail`** (behaviour change; the next discovery picks it up).
- **Owner resolution tools** mirror `POST /api/github/owner-discovery/jobs`, `/api/github/repositories/{id}/contacts[/{cid}/{confirm,reject}]`, `PUT .../owner-email` and `/api/github/identity-links[/import]`; roles are the REST roles and every tool needs User Delegation. `run_github_owner_discovery` is synchronous and bounded (`limit`, default 200); `CONFLICT` while another discovery runs, `VALIDATION_ERROR` without a connection that has owner discovery on. `confirm_`/`reject_github_repo_contact` are audited with the delegated user; a rejection survives rediscovery. `import_github_identity_links` validates every row (trusted e-mail domains apply) and reports invalid rows with their number. See `docs/GITHUB_REPOS.md` (How the owner is found).
- `discover_github_owner_email_mappings` is best-effort auto-discovery: for already-imported repos with no `ownerEmail`, it reads the GitHub API's public profile field (`GET /users/{owner}`, works for orgs and users) and creates a mapping (with the usual backfill) for each owner that has one set. It only touches owners without an existing mapping and never calls GitHub's repo-listing API. Returns `discoveredMappings[]` (`owner`, `email`, `repoCount`) and `ownersSkippedNoPublicEmail[]`. Errors with `NO_GITHUB_CONFIG`. Mirrors CLI `manage-github-owner-mappings discover`.

### Integration results

All tools require delegation. Reads use the delegated user's asset visibility;
run submission additionally requires the scanner's assigned service user and
access to the bound asset.

| Tool | Arguments | Permission |
|---|---|---|
| `list_integration_subjects` | `scannerId`*, `page`, `size` (max 100) | `INTEGRATIONS_READ`, `ASSETS_READ`, or `INTEGRATIONS_WRITE` |
| `get_integration_summary` | *(none)* | `INTEGRATIONS_READ` |
| `list_integration_findings` | `page`, `size` (max 100), `scannerId`, `subjectId`, `githubRepositoryId`, `source`, `owner`, `severity`, `state`, `search` | `INTEGRATIONS_READ` |
| `get_integration_finding` | `id`* | `INTEGRATIONS_READ` |
| `list_integration_runs` | `page`, `size` (max 100), `scannerId`, `subjectId` | `INTEGRATIONS_READ` |
| `get_integration_run` | `id`* | `INTEGRATIONS_READ` |
| `get_web_exposure_summary` | *(none)* | `INTEGRATIONS_READ`; ADMIN / VULN / SECCHAMPION |
| `list_web_exposures` | `page`, `size` (max 100), `reachability` | `INTEGRATIONS_READ`; ADMIN / VULN / SECCHAMPION |
| `list_web_components` | `page`, `size` (max 100), `category`, `state`, `search` | `INTEGRATIONS_READ`; ADMIN / VULN / SECCHAMPION |
| `submit_integration_run` | version-1 run payload; see `docs/INTEGRATION_RESULTS.md` | `INTEGRATIONS_WRITE` |

### Account tickets (CYBERDEF)

Cyber Defence submits findings about AWS accounts; account owners answer. Workflow, mail, limits and error codes: [CYBERDEF account tickets](CYBERDEF_TICKETS.md). There is no delete tool; a finding is retired by closing it ([why and how](CYBERDEF_TICKETS.md#retiring-a-ticket)). To exercise the tools, see [Testing over MCP](CYBERDEF_TICKETS.md#testing-over-mcp) and [MCP test scripts](MCP_TEST_SCRIPTS.md).

| Tool | Arguments | Roles | Deleg. |
|---|---|---|---|
| `create_cyberdef_ticket` | `ticket`* {`awsAccountId`*, `title`*, `severity`*, `description`*, `externalReference`, `recommendedAction`, `cves[]`, `resources[]` (ARN or type+identifier), `references[]`, `sourceSystem`, `dueAt`}, `delivery` {`dryRun`, `recipients[]` (max 20), `allowUnrouted`} | CYBERDEF, ADMIN | ✓ |
| `create_cyberdef_tickets` | `tickets[]`* (1–100 ticket objects), `delivery` (applies to all; one digest mail per recipient) | CYBERDEF, ADMIN | ✓ |
| `list_cyberdef_tickets` | `status[]`, `severity[]`, `awsAccountId`, `overdue`, `updatedSince`, `q`, `createdByMe`, `page`, `size` (max 200) | CYBERDEF, ADMIN | ✓ |
| `get_cyberdef_ticket` | `id` \| `ticketKey` \| `externalReference` | CYBERDEF, ADMIN | ✓ |
| `get_cyberdef_ticket_updates` | `sinceEventId`, `limit` (max 500) | CYBERDEF, ADMIN | ✓ |
| `set_cyberdef_ticket_status` | `id`*, `toStatus`* (`OPEN\|CLOSED`), `comment` (required to reopen), `expectedVersion`, `dryRun` | CYBERDEF, ADMIN | ✓ |
| `add_cyberdef_ticket_comment` | `id`*, `comment`* | any, scoped | ✓ |
| `list_my_security_tickets` | same filters as `list_cyberdef_tickets` without `createdByMe` | any, scoped | ✓ |
| `get_my_security_ticket` | `id` \| `ticketKey` | any, scoped | ✓ |
| `update_my_security_ticket_status` | `id`*, `toStatus`* (`OPEN\|CLOSED`), `comment`* , `expectedVersion`, `dryRun` | any, scoped | ✓ |

- "scoped" means the ticket's AWS account must be accessible to the delegated user (or the user is ADMIN/SECCHAMPION); anything else is `NOT_FOUND`.
- The CYBERDEF/ADMIN check looks at the **delegated user's** roles; an admin API key alone does not pass it.
- `dryRun` validates and resolves recipients without storing or mailing anything. `recipients` may only name addresses known to SecMan or on `secman.cyberdef.recipient-override.allowed-domains` (else `RECIPIENT_NOT_ALLOWED`). Error messages start with the stable code (`VERSION_CONFLICT: …`). Shell clients: `scripts/cyberdef/`.

### ISMS scope document

Permissions `ISMS_READ`, `ISMS_WRITE` and `ISMS_APPROVE` (delegation required; delegated `ISMS_MANAGER`, `SECCHAMPION` or `ADMIN` user). Reads:
`get_isms_scope_document`, `preview_isms_scope_document` (plus the five existing ISMS read tools). Writes: `update_isms_scope`,
`upsert_isms_scope_item`, `delete_isms_scope_item`, `upsert_isms_context_issue`, `upsert_isms_interested_party`, `upsert_isms_responsibility`,
`upsert_isms_objective`, `suggest_isms_scope_items`. Approval: `approve_isms_scope_document` with `confirm: true`; it refuses while the completeness
check has a blocker and keeps the two-person rule. Details in `docs/ISMS.md` ("Scope document", "MCP tools").

### Notifications and reports

All ADMIN-only, all require delegation, all take `dryRun` (default `false`) to preview recipients without sending.

| Tool | Arguments | Mirrors CLI |
|---|---|---|
| `send_admin_summary` | `dryRun` | `send-admin-summary` |
| `send_patch_notifications` | `emailPrefix`*, `days` (default 30), `dryRun` | `send-patch-notifications` |
| `send_vulnerability_notifications` | `days` (default 30), `notificationUser`, `notAll`, `dryRun` | `send-notification-users` |
| `send_outdated_notifications` | `dryRun` | `send-notifications` |
| `send_exception_expiry_reminders` | `days` (default 7), `dryRun` | `send-exception-expiry-reminders` |
| `send_application_register_reminders` | `days` (default 365), `dryRun` | `send-application-register-reminders` |
| `notify_new_accounts` | `notificationText`*, `hours` (default 24), `dryRun` | `notify-new-accounts` |

- **`send_admin_summary`** emails system statistics to all ADMIN/REPORT users.
- **`send_patch_notifications`** notifies users about missing patches (overdue vulnerabilities), batched by the **first character** of their email — `emailPrefix` is required, e.g. `"a"`.
- **`send_vulnerability_notifications`** notifies every user with affected AWS accounts about vulnerabilities open longer than `days`. `notificationUser` (a login email) restricts the run to one user; an unknown address returns `USER_NOT_FOUND`. `notAll: true` only matters together with `notificationUser` for an ADMIN/SECCHAMPION recipient: it narrows the report to AWS accounts backing assets that user actually owns, belongs to via workgroup, or has via account sharing, instead of the global view those roles get by default. Returns `status`, `notificationScope`, `thresholdDays`, `awsAccountsAffected`, `usersNotified`, `emailsSent`, `emailsFailed`, `recipients[]`, `failedRecipients[]`, `unmappedAccounts[]`. Use `send_patch_notifications` for the batch-by-prefix flow instead.
- **`send_outdated_notifications`** reads the outdated-asset materialized view, resolves owner emails through the AWS account mappings, and sends one consolidated reminder per owner. Assets whose owner maps to no email are skipped. Returns `assetsProcessed`, `emailsSent`, `failures`, `skipped`.
- **`send_exception_expiry_reminders`** emails each exception owner (the exception's `createdBy` username resolved to that user's email) when `expirationDate` falls **exactly** `days` days from today — one consolidated email per owner. A reminder is sent at most once per (exception, expiration date) pair, so it is safe to run daily; extending an expiration date re-arms the reminder once it re-enters the window. Returns `status` (`SUCCESS`/`DRY_RUN`/`PARTIAL_FAILURE`/`FAILURE`), `exceptionsExpiring`, `ownersNotified`, `emailsSent`, `emailsFailed`, `recipients[]`, `failedRecipients[]`, `unmappedOwners[]`, `alreadyNotified`.
- **`send_application_register_reminders`** emails each register entry's business owner and application manager when `lastQualityCheck` is older than `days` or unset. Returns `status`, `entriesOverdue`, `recipientCount`, `emailsSent`, `emailsFailed`, `recipients[]`, `failedRecipients[]`.
- **`notify_new_accounts`** notifies users about AWS account mappings created in the last `hours`. `notificationText` is the email body; the list of new account ids is appended automatically. (The CLI reads this text from a file — the MCP tool takes it inline so callers can vary it per run.) Returns `status`, `accountMappingsFound`, `usersNotified`, `emailsSent`, `emailsFailed`, `recipients`, `failedRecipients`.

### Maintenance and CrowdStrike housekeeping

ADMIN-only unless noted, delegation required.

| Tool | Arguments | Roles |
|---|---|---|
| `get_crowdstrike_last_import` | *(none)* | ADMIN / VULN |
| `delete_asset_not_seen` | `days`* (≥1), `dryRun`, `includeLegacy` | ADMIN |
| `asset_match_clear` | `accountIds[]`*, `resourceIds[]`*, `dryRun`, `maxDeletePercent` (default 25), `strict` | ADMIN |

- **`get_crowdstrike_last_import`** mirrors `/api/crowdstrike/servers/import/latest`. Returns `lastImportAt`, `importedBy`, `serversProcessed`, `serversCreated`, `serversUpdated`, `vulnerabilitiesImported`, `vulnerabilitiesSkipped`, `vulnerabilitiesWithPatchDate`, `errorCount` — or `lastImportAt: null` with a message when no import has ever run.
- **`delete_asset_not_seen`** deletes CrowdStrike-imported assets with no import inside the last `days` days. `includeLegacy` also sweeps legacy CrowdStrike assets that carry no import timestamp at all (defaults to the server-configured value). Returns `days`, `cutoff`, `candidateCount`, `deletedCount`, `skippedCount`, `legacyCandidateCount`, `legacyDeletedCount`, `status`, `runId`, `candidates[]` (with a per-asset `reason`) and `errors[]`. Mirrors CLI `delete-asset-not-seen`.
- **`asset_match_clear`** reconciles AWS assets against an authoritative resource snapshot the caller supplies inline: it deletes every asset whose `cloudAccountId` is in `accountIds` and whose `cloudInstanceId` is **not** in `resourceIds`. `strict: true` treats the snapshot as globally authoritative over all AWS assets rather than only the snapshot-covered accounts. `maxDeletePercent` is a safety brake — the run aborts without deleting anything if the proposed deletions exceed that share of scoped assets; set `0` to disable. An empty snapshot is refused with `EMPTY_SNAPSHOT`. Returns `scopeMode`, `snapshotAccountCount`, `snapshotResourceCount`, `scopedAssetCount`, `uncoveredAccountCount`, `uncoveredAssetCount`, `candidateCount`, `deletedCount`, `skippedCount`, `status`, `safetyBrakeTripped`, `safetyBrakePercent`, `candidates[]`, `errors[]`. Mirrors the delete path of CLI `asset-match-clear` (without the S3 download).

## Keeping this document in sync

Every tool below must appear in both permission maps and in this file. (Registration is automatic — a `@Singleton` `McpTool` bean is picked up by `McpToolRegistry` with no edit needed there.) Run these from the repo root after adding or renaming a tool:

```bash
PERMS=src/backendng/src/main/kotlin/com/secman/mcp/McpToolPermissions.kt
TOOLS=$(grep -h 'override val name' \
    src/backendng/src/main/kotlin/com/secman/mcp/tools/*.kt \
    | sed -E 's/.*"(.*)".*/\1/')
sed -n '/val LISTING/,/val CALLING/p' "$PERMS" > /tmp/mcp-listing.kt
sed -n '/val CALLING/,$p'            "$PERMS" > /tmp/mcp-calling.kt

# 1. Tools missing from this document
for t in $TOOLS; do
  grep -q "\`$t\`" docs/MCP.md || echo "UNDOCUMENTED: $t"
done

# 2. Tools missing from the tools/list map (McpToolPermissions.LISTING)
for t in $TOOLS; do
  grep -q "\"$t\"" /tmp/mcp-listing.kt || echo "NOT LISTABLE: $t"
done

# 3. Tools missing from the tools/call map (McpToolPermissions.CALLING + ToolCategories)
for t in $TOOLS; do
  grep -qE "\"$t\"" /tmp/mcp-calling.kt \
    src/backendng/src/main/kotlin/com/secman/mcp/ToolCategories.kt \
    || echo "NOT CALLABLE: $t"
done
```

Check 3 currently reports a backlog of tools that are documented and listed but rejected with `PERMISSION_DENIED` on `tools/call`, because `CALLING` has drifted behind `LISTING`. Run the command for the live list before relying on a tool in an automation.

## Programmatic example (Python)

```python
import requests, os
r = requests.post("http://localhost:8080/mcp", headers={
    "X-MCP-API-Key": os.environ["SECMAN_MCP_KEY"],
    "X-MCP-User-Email": os.environ["SECMAN_USER_EMAIL"],
    "Content-Type": "application/json",
}, json={"jsonrpc":"2.0","id":"1","method":"tools/call",
         "params":{"name":"get_requirements","arguments":{"limit":10}}})
print(r.json())
```

A standalone Go MCP client lives in `scripts/mcp/`.

## Errors

| Code (JSON-RPC) | Symbol | Cause |
|---|---|---|
| -32007 | `DELEGATION_HEADER_REQUIRED` | `X-MCP-User-Email` missing/empty |
| -32003 | `DELEGATION_NOT_ENABLED` | API key has no delegation |
| -32003 | `DELEGATION_DOMAIN_REJECTED` | email domain not in allowlist |
| -32003 | `DELEGATION_USER_NOT_FOUND` / `_INACTIVE` / `_INVALID_EMAIL` | as named |
| -32003 | `DELEGATION_FAILED` | catch-all |

Configure failure-rate alerts:
```yaml
secman:
  mcp:
    delegation:
      alert:
        threshold: 10        # failures
        window-minutes: 5
```

## Operations

- Rate limits (per API key): 1000 req/h, burst 100, max 10 concurrent sessions. Tunable in `application.yml`:
  ```yaml
  mcp:
    max-concurrent-sessions: 200
    max-sessions-per-key: 10
    session-timeout-minutes: 60
    rate-limiting: { default-requests-per-hour: 1000, burst-limit: 100 }
    caching: { enabled: true, ttl-minutes: 15 }
  ```
- Sessions auto-expire after 60 min idle.
- Audit: every call logged with timestamp, duration, user, key, tool, params, status, IP, UA. Backup tables: `mcp_api_keys`, `mcp_sessions`, `mcp_audit_logs`, `mcp_tool_permissions`.
- Admin UI: **Admin > MCP Monitoring** (sessions, key usage, tool analytics, errors).

## Troubleshooting

| Symptom | Fix |
|---|---|
| `Authentication required` | header missing/expired/invalid; check `expiresAt` |
| `DELEGATION_HEADER_REQUIRED` | add `X-MCP-User-Email`; ensure key has delegation enabled |
| `Permission denied` | API key + delegated user role intersection lacks the required permission |
| `Origin not allowed` | browser request without allowed origin; add to `transport.allowed-origins` |
| Connection refused | backend down; firewall; wrong path (must end in `/mcp`) |

Enable debug headers (logs all `/mcp/**` and `/api/**` headers + decoded JWT claims): `SECMAN_DEBUG=true`. Do not use in production.

### Assessment recommendation policy (version 2.0)

`evaluate_risk_assessment` remains a completed-only READ operation requiring
`ASSESSMENTS_READ` and delegation. Analysis is permitted for ADMIN, SECCHAMPION,
an active assigned assessor, or the requestor **provided the requestor can still
view the assessment**. Requestor metadata alone grants no access. Acceptance
permissions are unchanged. Missing and inaccessible assessments both return
`NOT_FOUND`; a visible assessment without analysis authority returns `FORBIDDEN`.

```json
{"jsonrpc":"2.0","id":"open-cloud","method":"tools/call","params":{"name":"list_risk_assessments","arguments":{"openOnly":true,"assessmentType":"AWS_ACCOUNT","page":0,"pageSize":20}}}
```

```json
{"jsonrpc":"2.0","id":"analyze","method":"tools/call","params":{"name":"evaluate_risk_assessment","arguments":{"assessmentId":9001}}}
```

The existing `assessment`, `verdict`, `answerCounts`, `requirementCount`, and
`findings` fields remain. Additional fields are `assessmentId`, `answerRevision`,
`recommendation`, `summary`, `missingAnswerCount`, `generatedAt`, `advisory: true`,
and `policyVersion: "2.0"`. Only requirements in the pinned questionnaire affect
the recommendation. `N_A` now yields `NEEDS_REVIEW`; the legacy `verdict` still
means “no explicit NO” and can remain `COMPLIANT` while review is needed. Never
use that compatibility field as approval. Missing/null answers require review;
there is no persisted `UNKNOWN` answer enum.

Representative policy fields for one submitted N/A answer:

```json
{"assessmentId":9001,"answerRevision":12,"recommendation":"NEEDS_REVIEW","verdict":"COMPLIANT","answerCounts":{"YES":0,"NO":0,"N_A":1},"missingAnswerCount":0,"requirementCount":1,"summary":"1 not-applicable answer requires reviewer confirmation.","advisory":true,"policyVersion":"2.0"}
```

Invalid filters return tool error `VALIDATION_ERROR`, for example
`openOnly: true` with `status: "COMPLETED"`. An unsubmitted evaluation returns
`CONFLICT`. Recommendations never submit, accept, change answers, or call an LLM.

### Owner welcome-mail delivery tools

Both tools require `USER_ACTIVITY` and an **ADMIN delegated user**, in addition
to the normal verified MCP key. An admin key cannot override a non-admin delegate.

- `list_owner_mail_notifications`: READ, optional `page` (default 0) and
  `pageSize` (default 20, maximum 100). Returns `notifications`, `totalElements`,
  `page`, and `pageSize`; each row contains account, owner, timestamps, and
  `welcomeEmail` delivery status. Expired recipient metadata is not returned.
- `retry_owner_mail_notification`: WRITE, required positive `notificationId`.
  Only retained `FAILED` records may be retried. Sent, pending/uncertain, and
  expired records return `CONFLICT`; missing ids return `NOT_FOUND`.

```json
{"jsonrpc":"2.0","id":"deliveries","method":"tools/call","params":{"name":"list_owner_mail_notifications","arguments":{"page":0,"pageSize":20}}}
```

```json
{"jsonrpc":"2.0","id":"retry","method":"tools/call","params":{"name":"retry_owner_mail_notification","arguments":{"notificationId":42}}}
```

A disabled/unconfigured provider is independent of mapping success:

```json
{"requested":true,"status":"FAILED","notificationId":42,"retryable":true,"errorCode":"NO_ACTIVE_PROVIDER"}
```

`FORBIDDEN` is returned for a non-admin delegate. SMTP acceptance produces `SENT`,
not proof of inbox delivery. A transport failure after sending began leaves
`PENDING` with `DELIVERY_UNCERTAIN` and `retryable: false`, preventing blind
resends. See [Account onboarding](ACCOUNT_ONBOARDING.md) for retention and retry.

### Vulnerability-query E2E regression

Run `./scripts/test/test-e2e-mcp-vulnerability-query.sh --project=chrome` to
verify discovery, query filters, pagination and delegated asset access through
both MCP HTTP entry points. This test is also discovered by the full
`./tests/e2e/run-e2e.sh` suite. It uses disposable data and generated API keys;
it does not query the persistent development database.

### Create a key for another person in the web UI

As an administrator, open **Admin → MCP API Keys → Create New API Key**.
Choose the key name and permissions, then enable **User Delegation**. Under
**Add a person**, search by username or email and select the matching person.
Selected people appear with their email addresses; use the remove button to undo
a selection. No numeric user IDs are needed. Up to 100 people can be selected.

SecMan includes selected people's email domains automatically. You remain the
key's managing owner and can revoke it. A selected person uses the key with
their own email in `X-MCP-User-Email`; their roles and workgroup access still
limit what they can query. To also use the key yourself, expand **Additional
email domains / use the key yourself** and add your own email domain. Adding
a domain alone does not authorize everyone in that domain.

## Current asset visibility

See [Current asset inventory](CURRENT_ASSETS.md) for observation sources, cache expiry, and the boundary between current and stored records.

### Product exception batches

With user delegation and the exception workflow permission, call `preview_product_exception_batch` with a `manifest` object. Show the operator the accounts, products, sample labels, unresolved findings, zero matches, expected approval status and inclusive expiry. After their submit instruction, call `submit_product_exception_batch` with `previewId` and a stable UUID `requestKey`. Retry an uncertain submission with the same pair. Call `get_product_exception_batch` with `batchId` to read its status and decision history. [Example manifest and matching rules](PRODUCT_EXCEPTION_BATCHES.md)
