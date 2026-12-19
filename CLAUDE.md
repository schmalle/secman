# Claude Code Agent Context

Security requirement, vulnerability and risk management platform.

## Stack

- Backend: Kotlin 2.5.0 / Java 25, Micronaut 5.2.10, Hibernate JPA → `src/backendng/`
- Frontend: Astro 7.5.1 + React 19 islands, Axios, JWT in the HttpOnly `secman_auth` cookie → `src/frontend/`
- CLI: Kotlin + Picocli 4.7.7, AWS SDK v2 → `src/cli/`
- Mobile relay: Go 1.24, **zero third-party dependencies** (stdlib only, incl. its own RFC 8555 ACME client) → `src/relay/`
- DB: MariaDB 11.4, Flyway + Hibernate auto-migration
- Build: Gradle 9.9.4 (Kotlin DSL)
- MCP: Streamable HTTP / JSON-RPC 2.0. `X-MCP-User-Email` header is **mandatory** on `tools/list` and `tools/call` (only `initialize` and `ping` exempt).

## Roles (RBAC)

`USER`, `ADMIN`, `VULN`, `RELEASE_MANAGER`, `REQ`, `REQADMIN`, `RISK`, `SECCHAMPION`, `REPORT`, `BETA`, `CYBERDEF`, `DPMANAGER`, `ISMS_MANAGER`. BETA is additive feature eligibility only; ADMIN and SECCHAMPION are implicitly eligible. CYBERDEF submits and tracks account tickets and grants no asset or vulnerability visibility of its own (`docs/CYBERDEF_TICKETS.md`). DPMANAGER is assignable only and grants no permissions yet. ISMS_MANAGER reaches the ISO 27001 ISMS workspace (`/isms`), alongside ADMIN and SECCHAMPION; nobody else does (`docs/ISMS.md`). Existing object scopes still apply.

## Tooling Conventions (canonical, do not deviate)

- **Branch**: `dev` is the integration branch. Agents may work and commit on `dev` or on `task/<name>` branches created from `dev` for isolated parallel work. Verify the branch and its base before editing and before committing. Never commit directly to `main` or `master` unless explicitly instructed. Each repository under `extensions/` is independent and must pass the same check locally. Do not merge, push, or commit unrelated work by inference.
- **Scripts**: `./scripts/` only.
- **Skills — two harness trees, one skill set**: every skill exists twice, once per agent harness. `.claude/skills/` is what **Claude Code** loads; `.agents/skills/` is what **Codex** (and other `AGENTS.md`-driven agents) load. They are two renderings of the same skill, not two skills.
  - **Two-way sync is mandatory.** *Whichever* tree an agent edits — Claude Code editing `.claude/skills/`, Codex editing `.agents/skills/` — the same change must land in the counterpart file **in the same commit**. There is no "port it later"; a commit that touches one tree only is incomplete. This applies to every `*.md` under the trees (`SKILL.md`, `_shared/`, `references/`), not just `SKILL.md`.
  - **Translate, don't copy.** Harness-specific mechanics get their equivalent on the other side rather than a verbatim paste: Bash tool `dangerouslyDisableSandbox: true` ↔ `sandbox_permissions: "require_escalated"`; `AskUserQuestion` ↔ "ask the user directly"; `.claude/skills/…` ↔ `.agents/skills/…` paths. Everything else — steps, commands, thresholds, credentials handling — must be word-for-word identical.
  - **`.claude/skills/` is the tie-breaker, not the only writer.** When the two copies already disagree and neither is obviously newer, `.claude/skills/` wins. That is a conflict rule for resolving existing drift; it does not make a Codex-side edit second-class, and it never licenses leaving the other tree stale. Both copies have been the correct one historically.
  - **New skill → create both.** Adding a skill means adding it to `.claude/skills/` *and* `.agents/skills/` in the same change. Deleting means deleting both. If you *discover* a pre-existing entry that exists in only one tree, report it — do not silently synthesize the missing side, since you cannot know whether the omission was deliberate.
  - **Gate**: `./scripts/check-skill-sync.sh` must exit 0 before any skill change is complete (`--verbose` shows the differing lines). It is report-only and never edits either tree. `/testsuite` runs it as part of the fast tier.
  - Each skill file carries a `> **Sync policy (two-way, mandatory)**` banner naming its counterpart, so the rule is visible to whichever agent opens the file. The sync checker strips the banner before diffing, so the two banners may differ in wording.
  - When asked to update "skills" with no harness named, edit `.claude/skills/` first, then port to `.agents/skills/` — both in that one change.
- **Secrets**: `pass-cli` (Proton Pass) only. Never hardcode secrets.
- **Confidential data**: Never stage, commit, or push confidential data, including to private GitHub repositories. This includes credentials, customer or employee data, internal operational details, and confidential content in logs, screenshots, exports, fixtures, or generated artifacts. Review the staged files and diff before committing. Use synthetic or approved redacted examples when needed.
- **Backend dev start**: always `./scripts/startbackenddev.sh` (sources `pass-cli` env, runs Micronaut). Never call `./gradlew run` directly.
- **Frontend dev start**: always `./scripts/startfrontenddev.sh` (sources `pass-cli` env, runs `npm run dev`). Never call `npm run dev` directly.
- Both dev-start scripts require `pass-cli` and must be run **outside any sandbox** (e.g. Bash tool `dangerouslyDisableSandbox: true`, or escalated/unsandboxed permissions in other harnesses) — a sandboxed shell cannot reach `pass-cli` to source secrets, so the process fails to start cleanly.
- **Host URL in tests**: operator/read-only checks use `SECMAN_HOST` from `pass-cli`; mutating tests use only the isolated runner's exported loopback URLs. Never hardcode the regular 8080/4321 stack.

## Model selection

Use the latest stable model available in the active harness for the appropriate tier in each phase.

| Harness | Planning | Implementation |
|---|---|---|
| Codex | Astra-class, such as GPT‑6.2 Astra | Sol-class, such as GPT‑6.2 Sol |
| Claude Code | Opus-class, such as Opus 5.5 | Sonnet-class, such as Sonnet 5.5 |

Switch to the implementation tier before editing code. If the required tier is unavailable or the harness cannot switch models, ask for a model change before starting that phase.

Keep this section in `AGENTS.md` and `CLAUDE.md` synchronized. When a newer stable model becomes available in a listed tier, verify it in the harness model picker or official release notes and update both files together. Never select Fable 5 or a similarly high-cost Claude model for either phase, including as a fallback.

## Key Entities

- **Asset**: `id, name, type, ip, owner, description, lastSeen`; metadata `groups, cloudAccountId, cloudInstanceId, adDomain, osVersion`; relations `vulnerabilities, scanResults, workgroups, manualCreator, scanUploader`.
- **AwsAccountSharing**: `id, sourceUser, targetUser, createdBy, createdAt`. Directional, non-transitive. ADMIN-only.

## Unified Asset Access (any of)

1. ADMIN or SECCHAMPION (global visibility).
2. Explicit asset assignment to an enabled workgroup with direct user membership.
3. AWS-account or AD-domain grant on such a workgroup, including future matching assets.
4. Personal AWS-account or AD-domain mapping.
5. Received AWS-account sharing, directional and non-transitive.

Creator, uploader, and owner remain metadata. They grant no access. Workgroup hierarchy does not propagate membership.

Current operational inventory additionally requires verified observation within the inclusive UTC 24-hour window. Falcon-managed assets use actual sensor contact; other assets use `verified_observed_at`. Stored-record authorization and scanner ingestion remain independent. See `docs/CURRENT_ASSETS.md`.

Authoritative filter: `AssetFilterService`. MCP and heatmap reuse it; SQL entity and ID queries share `AssetAccessSql`. `getScopedAccessibleAssetIds()` retains its ADMIN-only global shortcut for scoped notifications.

ADMIN and SECCHAMPION manage grants and delete assets. Ordinary users edit visible asset details; creation requires atomic placement in an enabled directly joined group. Account/domain/workgroup changes require grant-management authority. Personal mappings, user administration, and canonical workgroup owner remain ADMIN-only.

See `docs/AUTHORIZATION_REWORK.md` for assessment assignments, contribution history, scoped links, revocation and the migration/rollout gates.

## API Endpoints (concise)

| Group | Endpoints | Roles |
|---|---|---|
| Auth | `POST /api/auth/login`, `GET /oauth/{authorize,callback}` | public |
| Import | `POST /api/import/{upload-xlsx, upload-vulnerability-xlsx, upload-user-mappings[-csv], upload-assets-xlsx}`; `POST /api/scan/upload-nmap` | ADMIN |
| Assets | `GET/POST /api/assets`, `POST /api/assets/deletion-preview` (ADMIN only; 1–250 exact hostnames, bounded preview), `POST /api/assets/delete-selected` (ADMIN only; 1–250 positive IDs, deduplicated, per-asset results), `DELETE /api/assets/bulk` (ADMIN/SECCHAMPION), `GET /api/assets/export` | mixed |
| Vulns | `GET /api/vulnerabilities/current`; export job: `POST /api/vulnerabilities/export` → `GET .../{jobId}/{status,download}`, `DELETE .../{jobId}`; history `GET .../export/history` (ADMIN/VULN/SECCHAMPION); `GET /api/vulnerability-exceptions`; `POST /api/vulnerability-exception-requests`; `GET .../pending/count`; SSE `GET /api/exception-badge-updates` | mixed |
| Outdated | `GET /api/outdated-assets[/{id}[/vulnerabilities]]`, `.../{last-refresh,count}`; `POST /api/materialized-view-refresh/trigger` (ADMIN); SSE `GET .../progress`; `GET .../status,history` | mixed |
| Workgroups | `GET/POST /api/workgroups` (ADMIN), `POST /api/workgroups/{id}/{users,assets}` (ADMIN), `GET/POST/DELETE /api/workgroups/{id}/aws-accounts`, `GET/POST/DELETE /api/workgroups/{id}/ad-domains` | ADMIN/member-scoped |
| Releases | `GET/POST/DELETE /api/releases[/{id}]` (ADMIN/REQADMIN to write), `GET /api/releases/compare`. Statuses: PREPARATION→ALIGNMENT→ACTIVE→ARCHIVED | mixed |
| Requirement comments | `GET/POST /api/requirement-comments/{scope}/{targetId}`, `DELETE .../{commentId}`; comments visible/deletable only by author or ADMIN/SECCHAMPION; archived releases reject new comments — `docs/REQUIREMENT_COMMENTS.md` | ADMIN/REQ/SECCHAMPION; additionally REQADMIN/RELEASE_MANAGER for release/snapshot |
| Public Standard Download | `GET /api/requirements/export/{docx,xlsx}` with optional `standard`/`standardId` + `release`/`releaseId` (`release=latest` → ACTIVE release, 404 if none); `GET /api/standards/public` (slim `{id,name}` list). All `IS_ANONYMOUS` by explicit decision — `docs/PUBLIC_STANDARD_DOWNLOAD.md` | public |
| Export Templates | `GET /api/requirement-export-templates[/latest]` (auth); `GET .../example`, `POST /api/requirement-export-templates`, `POST .../validate`, `GET .../{id}[/download,/usage]`, `POST .../{id}/{activate,deactivate}`, `DELETE .../{id}` (ADMIN/REQADMIN). Company Word template for requirement exports — `docs/REQUIREMENT_EXPORT_TEMPLATES.md` | mixed |
| CrowdStrike | `POST/GET /api/crowdstrike/{servers/import,vulnerabilities/save,vulnerabilities}` (ADMIN/VULN); authoritative refresh `POST /api/crowdstrike/vulnerabilities/sync` (ADMIN); `GET /api/crowdstrike/last-checkin` (PUBLIC, `text/plain` ISO-8601 or `"never"`); stale-asset cleanup `GET /api/crowdstrike/cleanup/{config,runs}` + `POST .../run-now` (ADMIN) — `run-now` replays the 02:30 scheduled policy **with the safety brake**, unlike the brake-free `POST /api/assets/delete-not-seen-by-crowdstrike`; see `docs/ENVIRONMENT.md` §CrowdStrike stale-asset cleanup | mixed |
| User Mappings | `GET /api/user-mappings/{current,applied-history}`, `POST/PUT/DELETE /api/user-mappings[/{id}]`; `POST /api/user-mappings/bulk/jobs` → `GET .../bulk/jobs/{jobId}/status` (async bulk import used by the CLI; 409 while one runs; synchronous `POST .../bulk` kept); `POST /api/user-mappings/link-workgroup-accounts` (links AWS accounts to the workgroup named `aws-<display name>`, creating it when missing — `docs/AWS_ACCOUNT_WORKGROUP_LINKING.md`) | ADMIN |
| AWS Sharing | `GET/POST /api/aws-account-sharing`, `DELETE .../{id}` | ADMIN |
| Heatmap | `GET /api/vulnerability-heatmap`; `POST .../refresh` (ADMIN); `GET /api/external/vulnerability-heatmap` (API-key, CORS) | mixed |
| EOL | `GET /api/eol/{findings,summary,assets/{id},catalog/status,products/{product}/assets}` (auth, asset-scoped); `GET /api/eol/repositories/top` (ADMIN/SECCHAMPION); `POST /api/eol/{catalog/sync,notifications/send}` (ADMIN); `GET/POST /api/admin/email-broadcast/eol/{product-recipients,product,jobs/{id}}` (ADMIN/SECCHAMPION, "contact affected owners"). Source is operator config (`secman.eol.base-url` + `allowed-hosts`, a pair) | mixed |
| Identity Providers | `GET/POST/PUT/DELETE /api/identity-providers[/{id}[/test]]` | ADMIN |
| Maintenance Banners | `GET /api/maintenance-banners/active` (PUBLIC); `GET/POST/PUT/DELETE /api/maintenance-banners[/{id}]` (ADMIN) | mixed |
| User Profile | `GET /api/users/profile`, `PUT .../change-password` (LOCAL only), `GET/PUT .../mfa-{status,toggle}`; avatar `GET/POST/DELETE /api/users/profile/picture` (own only, no user id in the route) | auth |
| User Dashboard | `GET /api/user-dashboard` (aggregated personal todos, single round-trip) | auth |
| Security KPIs | `GET /api/dashboard/{aws-clean-server-kpi, edr-coverage-kpi}` — precomputed cache reads only, never live queries | ADMIN/SECCHAMPION |
| Notifications | `GET/PUT /api/notification-preferences`; `GET /api/notification-logs`; `.../export` (ADMIN) | mixed |
| Chat Notifications | `GET /api/notification-events` (event catalogue); `GET/PUT /api/slack/settings`, `POST .../test`; `GET/PUT /api/telegram/settings`, `POST .../test` (self-scoped); `GET/PUT /api/slack/config`, `POST .../test`, `GET/PUT /api/telegram/config` (ADMIN) | mixed |
| CLI | `POST /api/vulnerabilities/cli-add` (ADMIN/VULN; auto-creates asset) | ADMIN/VULN |
| GitHub | `GET/POST/PUT/DELETE /api/github-config[/{id}]`, `POST .../{id}/{enable,disable,test}` (ADMIN; connections, secrets masked, any number enabled; `test` lists installations with granted/missing permissions); `GET /api/github/repositories[/{id}[/alerts]]` (paged; filters `instance`, `status`, `unowned`, `minSeverity`, `q`), `GET /api/github/{summary,repositories/summary}` (ADMIN/VULN/SECCHAMPION); `POST /api/github/import` (ADMIN/VULN, all enabled connections, synchronous, 409 while another import runs), `POST /api/github/import/jobs` (ADMIN/VULN, 202 `{runId}` / 409 `{runningRunId}`, shared lease), `GET /api/github/import/runs[/{id}]` (ADMIN/VULN/SECCHAMPION, run history; opt-in scheduler `SECMAN_GITHUB_IMPORT_ENABLED`), owner-email, exception and mapping endpoints; owner resolution: `POST /api/github/owner-discovery/jobs` (ADMIN/VULN, bounded, one run per instance), `GET /api/github/repositories/{id}/contacts` + `POST .../contacts/{cid}/{confirm,reject}` (ADMIN/VULN/SECCHAMPION, audited), `GET/POST/DELETE /api/github/identity-links[/{id}]`, `POST .../import`, `POST .../upload-csv` (ADMIN); repositories carry `recipients`, `unowned`, `bestSuggestion`; the import and mappings no longer write `ownerEmail` (manual override); manual owner mails, **no scheduler**: `POST /api/github/notifications/preview` (ADMIN/VULN/SECCHAMPION), `POST .../send` (ADMIN/SECCHAMPION; policies digest, non-decrease, new-critical, oversight mail to every enabled ADMIN/SECCHAMPION, outbox `github_repo_notification`), `GET /api/github/notifications` (log), `POST /api/cli/github-repo-alerts/send` gains `allowedDomains`; webhooks: `POST /api/public/github/webhooks/{connectionId}` (**public by explicit decision**, HMAC-SHA256 over the raw body with the connection's secret, 404 unless `SECMAN_GITHUB_WEBHOOKS_ENABLED`, 401 generic, 413, dedupe on `X-GitHub-Delivery`, 202 and enqueue only; a worker re-reads GitHub), `GET /api/github/webhooks/{deliveries,status}` (ADMIN) — `docs/GITHUB_REPOS.md` | mixed |
| Overdue Notifications | `GET /api/overdue-notifications/users?email=&days=` (`show-notified-users`), `POST /api/overdue-notifications/send` (`notify-users-overdue`); workgroup paths only — `docs/OVERDUE_NOTIFICATIONS.md` | ADMIN |
| Integrations | `/api/integrations/v1`: `GET /summary`, `/subjects/{id}`, `/capabilities` (any authenticated caller; limits only), `/findings[/{id}[/attachments/{attachmentId}]]`, `/runs[/{id}]` (asset-scoped); web inventory `GET /web-exposure/summary`, `/web-exposures`, `/web-components` (ADMIN/VULN/SECCHAMPION, asset-scoped); `POST /runs` (assigned service user + asset access; rejects system scanners); `POST /direct-runs` (ADMIN/VULN, no scanner registration: `mode` picks an internal system scanner, the `targetUrl` host resolves to one accessible asset, ADMIN auto-creates a missing one, 404 for others, 409 when ambiguous; `docs/contracts/integration-direct-run-v1.json`); `/scanners` configuration and target binding (ADMIN); `POST /privacy-notifications` (assigned service user + asset access; mails the source checker's personal-data inventory to the privacy contacts named on its CLI through `EmailSender`, recipients limited to `SECMAN_PRIVACY_NOTIFICATION_ALLOWED_DOMAINS`, off when unset, 10/h per scanner). MCP mirrors subject/run, findings, exposure, and component reads; `docs/INTEGRATION_RESULTS.md` | mixed |
| PQC readiness | `GET /api/pqc/summary`, `GET /api/pqc/observations?page&size&status&search` (ADMIN/VULN/SECCHAMPION, stored-record asset scope, paged at the query). Latest post-quantum TLS observation per asset endpoint from the optional `pqc` block of `WEB_SECURITY` runs; statuses `PQ_PREFERRED`, `PQ_SUPPORTED`, `CLASSICAL_ONLY`, `NO_TLS13`, `INCONCLUSIVE`; asset deletion removes the rows — `docs/INTEGRATION_RESULTS.md` | ADMIN/VULN/SECCHAMPION |
| AI Buddy | `GET /api/ai-buddy/capabilities`; `POST /api/ai-buddy/assets/{assetId}/jobs`; `GET .../{jobId}` and `.../{jobId}/report`; `DELETE .../{jobId}`. Authenticated entry points; live BETA eligibility, job ownership, and asset access are enforced in the service. Setup preflight is `POST /api/translation-config/ai-buddy/setup` (ADMIN). See `docs/AI_BUDDY.md` | mixed |
| Account Onboarding | `GET/POST/PUT/DELETE /api/account-onboarding/questions[/{id}[/choices[/{cid}]]]`, `.../rules[/{id}]`, `GET .../rules/{coverage,matrix}`, `POST .../rules/preview`, `POST .../simulate` (ADMIN/SECCHAMPION); public single-use token `GET/POST /api/public/account-onboarding/{token}` | ADMIN/SECCHAMPION + public |
| Welcome email test | `POST /api/account-onboarding/welcome-test` (`recipient`, `accountIds`): one sample, no import or production notification writes | ADMIN |
| Product Classification | `GET/POST /api/product-classification/rules`, `PUT/DELETE .../rules/{id}`, `POST .../test`, `POST .../reclassify`, `GET .../stats` (ADMIN). Marks installer/setup payloads so vuln + EOL reads can hide them — `docs/CROWDSTRIKE_IMPORT.md` | ADMIN |
| Security Tickets | `GET /api/security-tickets[/summary,/{id}]`, `POST .../{id}/{transitions,comments}` (scoped to the caller's AWS accounts, 404 outside; ADMIN/SECCHAMPION/CYBERDEF see all); `POST /api/security-tickets[/batch]` (`{ticket(s), delivery}`, field-keyed errors), `GET .../{meta,accounts}`, `GET .../{id}/notifications`, `POST .../{id}/notifications/resend` (ADMIN/CYBERDEF). OPEN/CLOSED, `expectedVersion` on every transition, `dryRun` and `recipients` override, mail via outbox; shell clients `scripts/cyberdef/` — `docs/CYBERDEF_TICKETS.md` | mixed |
| Mobile Relay | `GET /api/relay/{status,sections,devices,identities}`, `POST /api/relay/{publish,enrollments,revocations,identities,principals/publish}`, `DELETE /api/relay/identities/{id}` | ADMIN |
| ISMS (ISO 27001:2022) | `/api/isms/…`: `dashboard`, `scope` (+ scope document: `scope/{meta,sections/{key},processes,exclusions,interfaces,compliance,references,system-categories,entities,review-triggers,revisions}`, `scope/order/{register}`, `scope/{completeness,preview,document.docx,suggestions/assets}`, `POST scope/approve` with optional `{decision,comment}`; open completeness BLOCKERs refuse approval, MCP approval shares the call), `context-issues`, `interested-parties`, `responsibilities`, `documents[/{id}/{transition,confirm-review,versions[/{vid}/download]}]` (multipart upload: pdf/docx/xlsx/pptx/txt, magic bytes checked, `SECMAN_ISMS_MAX_DOCUMENT_BYTES`), `soa[/{id},/export]` (93 Annex A controls seeded at startup), `requirements`, `risks`, `risk-treatments[/{id}/accept]`, `objectives`, `awareness`, `audits[/{id}/{findings,transition}]`, `management-reviews[/{id}/{refresh-inputs,finalize,actions}]`, `corrective-actions[/{id}/transition,/export]`. Segregation of duties: document approver ≠ submitter, CAPA verifier ≠ implementer. Auditor package `GET /api/isms/audit-package?documents=approved|all` (streamed ZIP: registers workbook, document files, final review minutes, SHA-256 `MANIFEST.csv`; `SECMAN_ISMS_AUDIT_PACKAGE_MAX_BYTES`). AI via OpenRouter, off unless `SECMAN_ISMS_AI_ENABLED`: `ai/{status,catalogue,generations[/all],jobs,analysis}`, `ai/interested-parties/suggestions` (review a description, propose parties, stores nothing), `ai/scope/{sections/{key},processes,exclusions,compliance,kpis}/suggestions` + `ai/scope/review` (scope-document helpers, propose only), `documents/{id}/versions/{vid}/ai-review`, gap → CAPA. Review mail: `management-reviews/{recipients,my-invitations,{id}/{email,participants,response}}`, recipients must hold ISMS_MANAGER. — `docs/ISMS.md` | ADMIN/SECCHAMPION/ISMS_MANAGER |
| User Cleanup | `GET /api/user-cleanup/{config,preview,runs[/{id}]}`, `POST /api/user-cleanup/run-now` (scheduled policy, brake included; 409 disabled/running). Nightly inactive-account warning + deletion — `docs/USER_CLEANUP.md` | ADMIN |

MCP tool families mirror these (delegation required): `list_/create_/delete_release`, `set_release_status`, `compare_releases`; `create_use_case`; `create_risk_assessment`, `list_risk_assessments`, `get_risk_assessment_questionnaire`, `save_risk_assessment_answers`, `submit_risk_assessment`, `evaluate_risk_assessment`; `list_workgroup_aws_accounts`, `add_/remove_workgroup_aws_account`, `link_workgroup_aws_accounts`, `list_workgroup_ad_domains`, `add_/remove_workgroup_ad_domain`; `list_/create_/delete_aws_account_sharing`; `get_vulnerability_heatmap`, `refresh_vulnerability_heatmap`; `simulate_account_onboarding`, `list_/preview_account_onboarding_rules`; `create_cyberdef_ticket[s]`, `list_/get_cyberdef_ticket[s]`, `get_cyberdef_ticket_updates` (cursor feed), `set_cyberdef_ticket_status`, `add_cyberdef_ticket_comment`, `list_my_security_tickets`, `get_my_security_ticket`, `update_my_security_ticket_status` (`TICKETS_SUBMIT` / `TICKETS_RESPOND`); `list_/get_/test_/update_/delete_github_connection(s)`, `set_github_connection_enabled` (no secret ever over MCP), `list_github_repositories`, `get_github_repository`, `list_github_repo_alerts`, `get_github_summary`, `import_github_repos` (async, `wait`), `get_github_import_run`, `list_github_import_runs`, `run_github_owner_discovery`, `list_/confirm_/reject_github_repo_contact(s)`, `set_github_repo_owner_email`, `list_/create_/delete_github_identity_link`, `import_github_identity_links`, `preview_github_repo_notifications`, `send_github_repo_notifications` (`confirm: true`, `NOTIFICATIONS_SEND`), `list_github_repo_notifications`, `list_/create_/delete_github_repo_alert_exception`, `list_github_webhook_deliveries`, `get_github_webhook_status` (ADMIN, `INTEGRATIONS_READ`, never a secret); `get_isms_dashboard`, `get_isms_statement_of_applicability`, `list_isms_documents`, `list_isms_corrective_actions`, `list_isms_audits`, `get_/preview_isms_scope_document` (read-only, `ISMS_READ`); `update_isms_scope`, `upsert_/delete_isms_scope_item`, `upsert_isms_{context_issue,interested_party,responsibility,objective}`, `suggest_isms_scope_items` (`ISMS_WRITE`); `approve_isms_scope_document` (`ISMS_APPROVE`, `confirm: true`); etc. See `docs/MCP.md` and `docs/MCP_RISK_ASSESSMENT_LIFECYCLE.md`.

## Commands

```bash
./scripts/test/run-isolated-e2e.sh --database-only -- ./gradlew build  # backend build + tests
./scripts/startbackenddev.sh                             # canonical dev start — outside any sandbox
./scripts/startfrontenddev.sh                            # canonical dev start, port 4321 — outside any sandbox
./gradlew :cli:shadowJar                                 # build the CLI once
./scripts/secman <command>                               # query servers, send-notifications, manage-user-mappings, eol-sync, ...
./scripts/runbackendtests.sh --tests "*ServiceTest*"      # unit
./scripts/runbackendtests.sh --tests "*IntegrationTest*"  # integration (disposable MariaDB, see Test Infrastructure)
./gradlew :cli:test
cd src/frontend && npm test                              # frontend unit tier (node:test, no framework dep)
./scripts/test-coverage-report.sh                        # name-reference coverage per area (NOT line coverage)
./scripts/owasp-check.sh                                 # static OWASP gate, diff-scoped (--all audits, --verbose shows lines)
./scripts/test/owasp-check-test.sh                       # self-test for the gate above (fires-when-vulnerable, silent-when-correct)
./scripts/test/cyberdef-scripts-test.sh                  # scripts/cyberdef/ against a stub MCP server (no stack, no credentials)
./scripts/test/mcp-credentials-test.sh                   # --secrets pass|aws resolver with stub pass-cli/aws (no vault, no AWS, no stack)
caffeinate -i ./scripts/test/run-isolated-e2e.sh -- ./scripts/test/test-e2e-mcp-cyberdef-ticket-lifecycle.sh  # ticket create/query/retire over MCP (/mcp-cyberdef-ticket-lifecycle)
./scripts/humanizer-scan.sh                              # code hygiene gate: length, comments, names (diff-scoped; --all audits)
./scripts/test/humanizer-scan-test.sh                    # self-test for the gate above (fires-when-violating, silent-when-clean)
./scripts/optimizer-scan.sh                              # performance + copy-paste gate: unbounded/in-memory queries, N+1, txn-held-across-IO, serial awaits, duplicated blocks (diff-scoped; --all audits)
./scripts/test/optimizer-scan-test.sh                    # self-test for the gate above (fires-when-slow, silent-when-fine)
./tests/e2e/run-e2e.sh                                   # Playwright with pass-cli secrets
./scripts/container/secman-container.sh up --src "$PWD"  # macOS: shielded dev container (Apple `container`)
```

The shielded container is optional and macOS-only. It runs Claude Code, Kimi CLI and the
whole stack inside one Apple `container` VM that sees exactly one host path and can reach
only an explicit domain allowlist — `docs/APPLE_CONTAINER_DEV.md`. Everything above works
unchanged inside it. `up --db container|host|none` chooses which database the stack talks
to: the container's own MariaDB, the one installed on the Mac (one narrow egress rule,
private addresses only), or neither.

`/testsuite` runs every tier above plus the frontend build gate, `check-skill-sync.sh`,
the OWASP and code-hygiene gate self-tests and the coverage report in one pass. It never starts the
stack. Full build/startup and E2E gates belong to `/finalizer` (principles 5 and 7), once per combined change before merge.

CrowdStrike monitoring: `src/clinotify/check_crowdstrike_checkin.py` polls `/api/crowdstrike/last-checkin` and Telegrams when stale. Stdlib-only.

## Hard Principles

1. Security-first: file validation, input sanitization, RBAC. **All generated or edited code must satisfy §OWASP Top 10 Compliance below** — that checklist is binding, not advisory. Security review before completion.
2. RBAC enforced at controller (`@Secured`) AND in UI.
3. Schema = Flyway migrations + Hibernate auto-update. **New entities must declare
   `@GeneratedValue(strategy = GenerationType.IDENTITY)`** — a bare `@GeneratedValue`
   resolves to a native `<table>_seq` that fights an `AUTO_INCREMENT` column and yields
   intermittent `Duplicate entry '<n>' for key 'PRIMARY'`. See `docs/ARCHITECTURE.md`
   §Entity id generation.
4. Always write tests. Source of truth for credentials and URLs is `pass-cli`.
5. **Workers validate their scope; the finalizer validates the combined change.** Workers add regression tests, run affected unit/integration tests and module compilation, and report **ready for integration**, with checks run and deferred gates. They do not run a whole-repository build or start the shared stack merely to finish a task. `/finalizer` owns the full build/test tier and clean backend startup before merge. Backend tests use `./scripts/runbackendtests.sh` and its disposable database; run `./gradlew build` inside the runner in database-only mode. Clean startup is verified by the full-stack disposable runner using `./scripts/startbackenddev.sh`; preserve the regular 8080/4321 stack. Compile-clean ≠ runtime-clean (Micronaut bean wiring, Flyway, SessionFactory only check at startup).
5a-relay. **Finalization of relay changes (`src/relay/`) requires** `cd src/relay && go build ./... && go vet ./... && gofmt -l . && go test ./...` are all clean. It is a separate Go module: `./gradlew build` does not compile it and will not catch a break. It has **no third-party dependencies by contract** — adding one needs a stated reason in the PR body, the same bar as `src/clinotify`.
5a. **Frontend workers run affected tests and `npm run build` in their own workspace.** Install dependencies when missing or the lockfile changed. `/finalizer` runs `cd src/frontend && npm ci && npm test && npm run build` once for the combined frontend change. TypeScript errors, missing imports, and broken Astro/React components must be resolved before integration.
5b. **Backend contract changes are complete only when the `extensions/` clients are updated in the same change.** Renaming a path, renaming or retyping a request/response field, tightening `@Secured`, or altering the auth scheme breaks those clients **silently** — nothing in this build compiles or tests against them, so the failure surfaces in production, not in CI. See **Extension Clients** for the surface and the verification rules. `/finalizer` automates the check.
6. Normal-stack tests route HTTP through `SECMAN_HOST` (from `pass-cli`). Database-mutating E2E tests use only the URLs and restricted database supplied by `./scripts/test/run-isolated-e2e.sh`; never hardcode a test URL in a driver.
7. **Mandatory finalizer E2E gates**, once for the combined change before merge, rather than after every worker task or implementation step:
   - **`/e2ejs`** must report **0 JS errors** for both admin and normal-user runs against the disposable runner’s frontend URL. RBAC 403s on role-gated endpoints and documented 404s (e.g., `/api/wg-vulns`, `/api/domain-vulns` for users without mappings) are NOT JS errors. A page that throws or logs `console.error` IS — fix before merge.
   - **`/e2evulnexception`** must run the full vuln + exception lifecycle (MCP + UI, setup + teardown) with **0 failures**.

   `/finalizer` owns both gates for changes under `src/`, `tests/`, or `scripts/`, plus feature-specific E2E when the changed behavior requires it. Workers may run a targeted E2E to reproduce or verify their change; this does not trigger both universal gates. Documentation-only changes outside those directories may skip runtime gates with an explicit scope reason. Explicit requests to run test skills still run the requested suites.

   Parallel workers use separate workspaces and agreed file/contract ownership. Integrate their changes before finalization; freeze the integration workspace during runtime validation. Full-stack E2E sessions are serialized by the runner’s host-wide reservation. Database-only tests may run in separate workspaces; never run concurrent clean/build/startup operations in one checkout. **Ready for integration** is distinct from **ready to merge**: only successful finalization establishes merge readiness. Reuse gate evidence only for identical code, test selection, dependencies and relevant configuration; record the revision, dirty-tree fingerprint if applicable, commands, outcomes and log paths. A fix invalidates evidence for the gates it can affect.

## OWASP Top 10 Compliance (mandatory)

Hard Principle 1 in concrete terms. **Do not generate code that violates any rule below.** Categories are pinned to **OWASP Top 10:2021 (A01–A10)**; if the list is revised upstream, revisit this section rather than silently re-mapping names.

Each rule names the control that already exists in this repo. **Reuse it — never write a second one**, and never work around one to make something build, start or pass.

**A01 Broken Access Control**
- Every endpoint carries `@Secured`. A public endpoint is an explicit, justified exception (`GET /api/crowdstrike/last-checkin`, `GET /api/maintenance-banners/active`, `POST /api/public/github/webhooks/{connectionId}` where the HMAC-SHA256 signature of the raw body is the control and the endpoint is off unless `SECMAN_GITHUB_WEBHOOKS_ENABLED`), never a default and never "for now".
- An id in a request is untrusted input. Resolve assets through `AssetFilterService.getAccessibleAssets()` / `getAccessibleAssetIds()` / `canAccessAsset(assetId, authentication)` — never `findById(userSuppliedId)` and return it. Same for any other owner-scoped entity.
- SQL pre-filters in materialized views and native queries are perf hints, **never the auth boundary** (restated from §Unified Asset Access — it is the single most repeated bug class here).
- A new MCP tool needs entries in **both** `McpToolPermissions.LISTING` and `.CALLING` plus a `McpToolGuards` check. A missing `CALLING` entry fails closed and looks like a bug; a missing guard fails **open** and looks like nothing.
- RBAC at the controller **and** in the UI (Principle 2). The UI check is UX; the controller check is the boundary. Never only the former.

**A02 Cryptographic Failures**
- Passwords and API-key secrets: `BCryptPasswordEncoder` only. Never SHA-256/MD5/hand-rolled hashing for a secret — the SHA-256 API-key path in `McpAuthenticationService` exists solely to migrate legacy keys, do not extend or imitate it.
- The JWT lives in the HttpOnly `secman_auth` cookie. Never write a token to `localStorage`, `sessionStorage`, a non-HttpOnly cookie, a URL query parameter, or any value that lands in a log. Browser EventSource connections send the cookie with `withCredentials: true`.
- Secrets come from `pass-cli`/env. No literal credential, key, token or internal host in source, tests, scripts or fixtures.
- `JwtSigningValidator`, `DatabaseCredentialValidator` and `DatasourceUrlValidator` fail the boot on weak config **by design** — never relax or bypass one to make the backend start.

**A03 Injection**
- Persistence: derived queries or bound parameters (`:name`) only. **Never** concatenate a value into a query string — this includes the ~30 `nativeQuery = true` methods in `VulnerabilityRepository`, `WorkgroupRepository`, `AwsAccountSharingRepository`. Things that cannot be bound (column name, sort direction, table) map through a closed allowlist/enum; a request value never reaches SQL unbound.
- HTML: no `innerHTML` / `dangerouslySetInnerHTML` without `DOMPurify.sanitize(...)` **at the assignment site** — see `RichContent.tsx` and `HtmlEditor.tsx`. Sanitizing on write is not sufficient: stored rows predate the control.
- Excel/CSV export: every user-controlled cell goes through `ExcelSanitizer.sanitize()` (formula/DDE injection). No E2E gate ever opens an exported file, so a regression here is invisible at runtime and only `ExcelSanitizerTest` will catch it.
- OS: no user-controlled string interpolated into a shell command, from Kotlin or from `./scripts/`. Pass argv arrays; quote every variable in bash.
- Strip or encode CR/LF from user input before it reaches a log line (log forging).

**A04 Insecure Design**
- Deny by default: a new endpoint or MCP tool starts from the narrowest role that works and is widened deliberately — not `IS_AUTHENTICATED` with a TODO.
- Unbounded is a design bug: page at the query (`findByAssetIdIn(ids, pageable)`), never `findAll()` then filter/slice in Kotlin. That exact pattern OOM'd `get_vulnerabilities` on 1.1M rows.
- Business invariants (release status transitions, exception `kind`/subject/scope validity, ownership, workgroup membership) are enforced server-side. A rule that exists only in the UI is not a rule.

**A05 Security Misconfiguration**
- Do not weaken `SecurityHeadersFilter` — CSP, HSTS, `X-Frame-Options: DENY`, COOP/COEP/CORP, permissions policy. If a feature "requires" `unsafe-eval` or a wildcard `connect-src`, change the feature.
- CORS: explicit origin allowlist. Never `*` combined with credentials.
- Error responses carry a generic message; the detail goes to the server log. Never return a stack trace, SQL string, internal path or driver message to a client (`ValidationExceptionHandler` is the pattern).
- No debug endpoint, verbose-logging toggle or seeded default credential enabled outside the `test` profile.

**A06 Vulnerable and Outdated Components**
- Prefer the stdlib and dependencies already on the classpath. A new third-party dependency needs a stated reason and must be called out in the PR body.
- Pin exact versions in the Gradle/npm manifests — no floating ranges, no `latest`. `package-lock.json` must stay in step with `package.json` (`npm ci` is the gate).
- `src/clinotify` is **stdlib-only by contract**; adding a dependency there breaks its deployment.

**A07 Identification and Authentication Failures**
- Authenticate through `AuthenticationProviderUserPassword`, `OAuthService` or `McpAuthenticationService`. Never a bespoke auth path, and never a header that grants access on its own: `X-MCP-User-Email` *identifies* a delegated user, it is not a credential and must always sit behind a verified API key.
- Login, password-reset and lookup errors must not disclose whether an account exists.
- Password change stays LOCAL-account-only; MFA state stays server-enforced.
- Never lengthen a token/session lifetime, or loosen a cookie's `HttpOnly`/`Secure`/`SameSite`, to fix a UX or test problem.

**A08 Software and Data Integrity Failures**
- Every upload validates **size, extension and content type before parsing**, and rejects empty files — `ImportController.validateFile` is the reference; keep `MAX_FILE_SIZE` aligned with `application.yml`.
- XML parsing keeps DTDs and external entities **disabled** (XXE). `NmapParserService`/`MasscanParserService` set `disallow-doctype-decl`, `external-general-entities`, `external-parameter-entities` and `load-external-dtd` — copy that block into any new XML parser; never construct a bare `DocumentBuilderFactory`.
- Never deserialize untrusted input into a polymorphic or arbitrary type — parse into an explicit DTO.
- Never fetch code, config or a template from a remote source at runtime and execute or eval it.
- Archive handling: reject entry paths containing `..` and bound the decompressed size (zip bomb).

**A09 Security Logging and Monitoring Failures**
- Log authentication failures, RBAC denials, admin actions, imports and exports with **actor + target + outcome**.
- Never log a password, token, cookie value, API key, or the body of an auth request. `logger.debug` counts — it runs in dev, where real `pass-cli` secrets are loaded.
- No silent `catch (e: Exception) { }`. A swallowed security-relevant failure is itself a monitoring failure.

**A10 Server-Side Request Forgery (SSRF)**
- Any outbound URL derived from user input or DB-stored config — identity provider endpoints and JWKS, GitHub App, CrowdStrike, S3 endpoints, notification webhooks — is validated before use: `https` scheme allowlist, plus host allowlist or explicit rejection of loopback, link-local and RFC-1918 ranges and cloud metadata (`169.254.169.254`).
- Re-apply the same check to redirect targets; never follow a redirect into a range the original request would have been denied.
- `McpOriginValidationFilter` is the inbound analogue — do not disable it.

### Review gate

Before reporting any code change complete, run `./scripts/owasp-check.sh` (diff-scoped, includes untracked files) and re-read the diff against A01–A10, then state the result in one line, e.g. `OWASP: A01/A03/A09 touched — clean`. A `BLOCK` finding means the change is not complete; a `REVIEW` finding needs a stated decision, not silence. Changes to authentication, authorization, crypto, file upload, export or any outbound HTTP call additionally run `/security-review` on the branch diff (`/finalizer` includes a HIGH/CRITICAL pass). **A finding at HIGH or above blocks the change** — fix it, do not merely note it.

The scanner covers only the mechanical half. Use **`/secure-code`** *before* writing an endpoint, query, MCP tool, upload, export, HTML sink or outbound call: it routes the change to the categories it can actually violate, names the existing control to reuse, and carries the semantic checklist the scanner cannot express.

## Patterns (worth knowing)

Code samples in `docs/ARCHITECTURE.md` §Patterns — CSV/Excel import (validate → parse → header check → row parse → dedupe → batch save → `ImportResult`), asset merge (`findByName` → append groups, update IP, preserve owner; else create), event-driven (`@EventListener @Async`), OAuth state retry (`OAuthService.findStateByValueWithRetry`, `OAUTH_STATE_RETRY_*`). Memory optimization: `MemoryOptimizationConfig` reads `secman.memory.*`, monitor `GET /memory`, any toggle `false` rolls back. Env names: `docs/ENVIRONMENT.md`.

### Auth
- Backend: `@Secured(SecurityRule.IS_AUTHENTICATED)` + `authentication.roles.contains("…")`.
- Frontend: the JWT lives in the **HttpOnly `secman_auth` cookie** (`AuthCookieService.AUTH_COOKIE_NAME`), not in JS-readable storage. Axios sends it via `withCredentials: true` (set globally in `utils/csrf.ts`); fetch calls use the `authenticated*` helpers in `utils/auth.ts` / `services/`. `sessionStorage["user"]` holds only the display/role payload — never a token.
- External/CLI clients: `POST /api/auth/login` returns the JWT **only** in `Set-Cookie: secman_auth=…`; clients either retain that cookie or extract the token and re-send it as `Authorization: Bearer …` (both readers stay active).
- SSE: browser EventSource connections send the HttpOnly `secman_auth` cookie with `withCredentials: true`.

### Chat notifications (Slack / Telegram)
Publishers stay transport-agnostic: publish a `ChatNotificationEvent` where the work completes;
`ChatNotificationEventListener` (`@EventListener @Async`) → `ChatNotificationService` does
subscriber lookup, destination resolution and rendering. **A new reportable event = one
`NotificationEventType` constant + one publish call** (both settings APIs, both settings UIs and
the dispatcher derive from the enum). Subscriptions are `(user_id, channel, event_type)` rows, so
a new event or channel needs no migration and per-channel saves never disturb each other.
Dispatch must stay non-`@Transactional` — it does per-recipient HTTP with a multi-second timeout.
**Security**: the per-user Slack webhook URL is the only user-supplied URL the backend fetches —
host-allowlisted in `SlackClient.validateWebhookUrl`, redirects never followed. The Telegram bot
token goes in the request URL *path*, so `TelegramClient.validateBotToken` is a security control,
not input hygiene. All credentials use `EncryptedStringConverter`, are never returned (only
`…Configured` booleans), and accept `***HIDDEN***` back to mean "keep". Telegram sends with no
`parse_mode` on purpose. CrowdStrike completion is detected by a quiet-period debounce in
`ImportCompletionNotifier` (no last batch exists), AWS account imports publish inline post-commit.

### Transactional replace (CrowdStrike vuln import)
Per device, a complete changed snapshot replaces CrowdStrike findings in the affected scope in one transaction. Identical verified snapshots can retain their rows. Incomplete evidence preserves stored findings.

**CRITICAL**: `Asset.vulnerabilities` MUST NOT use `cascade=ALL` or `orphanRemoval=true`. JPA cascade fights the manual delete-insert and silently drops 99% of rows (real incident: 166,812 → 1,819). Use explicit source- and severity-scoped writes in the importer. See `docs/CROWDSTRIKE_IMPORT.md`.

## Test Infrastructure

JUnit 6, Mockk, AssertJ, `@MicronautTest`. Integration tests run against an **external MariaDB** (no Docker/Testcontainers). `junit-jupiter-params` is on the backend test classpath; `@ParameterizedTest` is available. Helpers in `src/backendng/src/test/kotlin/com/secman/testutil/`:
- `BaseIntegrationTest` — base for DB-backed tests; datasource comes from `application-test.yml`.
- `TestDataFactory` — admin/vuln/regular user, asset, vulnerability builders.
- `TestAuthHelper` — JWT login → bearer token.

Run backend tests through `./scripts/runbackendtests.sh` or wrap Gradle with `./scripts/test/run-isolated-e2e.sh --database-only --`. The runner creates and owns a fresh MariaDB schema, sets `TEST_DB_*`, and removes it after the run. Direct Gradle tests without its ownership marker fail before execution.

```kotlin
class MyIntegrationTest : BaseIntegrationTest() { @Inject lateinit var repo: Repository }
```

**Frontend unit tier**: `cd src/frontend && npm test` — Node's own runner with native
TypeScript stripping, no test-framework dependency. Tests live beside their module as
`<module>.test.ts`. Imports resolve `.ts` only: Node cannot parse JSX, so pure logic
must be extracted out of `.tsx` into a sibling `.ts` module to be unit-testable (the
resolver hook in `src/frontend/test/` handles extensionless specifiers and raises a
pointed error on `.tsx`). Details in `docs/TESTING.md` §Frontend.

No persistent `secman_test` setup is needed. Existing application rows are never test input or cleanup targets.

## File Layout

`src/backendng/…/com/secman/{domain,controller,service,repository,config,dto,filter,mcp,relay}/` · `src/frontend/src/{pages,components,services,layouts}/` · `src/cli/…/com/secman/cli/{commands,service}/` · `src/shared/…/com/secman/crowdstrike/{client,dto,auth,model}/` (Gradle subproject shared by backendng + cli) · `src/relay/{cmd,internal,deploy}/` (Go). `application.yml` + `email-templates/` under `src/backendng/src/main/resources/`. Env: `docs/ENVIRONMENT.md`. Full tree: `docs/ARCHITECTURE.md` §File layout.

## Extension Clients (`extensions/`)

`secman_ai_github`, `secman_visual_check`, `secman_web_check`, and `secman_intra_mon` are independent Python repositories with their own remotes, **gitignored here** — root `git status` never shows them. Normal builds do not cover them. The first three share the version-1 result contract covered by `/integration-contract-test` and `scripts/check-integration-contract.sh --run`; `secman_intra_mon` uses the legacy REST surface and needs the same manual five-dimension contract check described below. `secman_source` is a separate gitignored source-review CLI with its own remote. Its optional `SOURCE_CODE` integration uses the same REST v1 discovery/submission contract and is covered by the contract gate; standalone scanning remains independent. Source snapshots cannot resolve findings by absence. Both source/web clients retain private local delivery queues; see `docs/INTEGRATION_RESULTS.md`.

`secman_app_ios` (iOS/iPadOS status app, Swift) is a **relay client, not a backend client**: it never calls `/api/…` and holds no secman credential. A change to a secman endpoint cannot break it. What *can* is the relay contract — `com.secman.relay.RelayDtos`, the section names and `SECTION_POLICIES` in `RelaySnapshotBuilder`, or `src/relay/internal/api`. Both envelopes carry a `schemaVersion` for that reason; bump it on a breaking change and update `relaySupportedSnapshotSchemaVersion` in the app. Sweep its surface with `grep -rnE '/api/v1/|/ingest/v1/' extensions/secman_app_ios --include='*.swift'`.

Always rediscover the surface; a written list means a newly added call gets checked by nobody:
```bash
grep -rnE '/api/|"/mcp"|X-MCP-User-Email' extensions --include='*.py' --exclude-dir=.venv
```
As of 2026-12-06: legacy calls remain `POST /api/auth/login`, `POST /api/vulnerabilities/cli-add`, `PUT /api/assets/import`, and `POST /api/scan/upload-nmap`. Version 1 uses `GET /api/integrations/v1/scanners/{id}/subjects`, `POST /api/integrations/v1/runs` and `POST /api/integrations/v1/direct-runs` (web checker, no scanner registration); see `docs/INTEGRATION_RESULTS.md`.

When you change any of those endpoints, verify all five dimensions against the client: **path, HTTP method, request field names, response fields the client reads, and `@Secured` roles / required headers**. Field names matter most — Jackson drops unknown keys without error, so a rename makes the client "succeed" while sending nothing. Update the client's `tests/` too; a test asserting the old shape is drift.

Fix and commit **inside the extension repo, path-scoped** (`git -C extensions/<repo> commit -m "…" -- <files>`) so pre-existing dirty files are not swallowed. Never `git add -A` / `commit -a`, and **never push** — those repos have their own review. An `@Secured` tightening is a *report*, not a fix: you cannot see which roles the client's service account holds.

## E2E Runner

**Database safety:** Database-mutating test drivers must be invoked through
`./scripts/test/run-isolated-e2e.sh -- <driver and arguments>`. It creates a
marked disposable schema and restricted database user, copies schema structure
and Flyway history but no application rows, and starts a separate stack on
18080/14321. It cleans verified abandoned test schemas before a new run and
removes its own schema on exit. Direct driver calls fail closed. Do not delete
an unverified legacy fixture merely because its name matches a test prefix.
The page scanner also uses the disposable runner because it provisions a user.
Full-stack runs reserve `/tmp/secman-e2e-<uid>.lock` atomically across worktrees
before port checks or database changes. A busy reservation exits 2; retry after
the owner finishes. EXIT/INT/TERM release it after cleanup. A crash or SIGKILL
may leave a reservation: verify its owner PID and that no isolated test processes
remain before removing it. Never automatically reclaim a stale reservation.
Database-only runs need no port reservation. The normal 8080/4321 cold-start and
stop rules below apply only to explicitly requested read-only skills; workers
preserve that stack. The isolated runner owns the lifecycle for mutating skills.

Triggered by `/e2eexception`, `/admin-asset-e2e`, `/e2ejs`, `/e2evulnexception`, `/e2eeol`, `/account-onboarding`, `/aws-account-workgroup-import`, `/importtest`, `/crowdstrike-vuln-match` skills.

- **Cold start for read-only skills**: stop the regular backend/frontend via the canonical stop scripts before restarting them. Database-mutating skills never stop or reuse that stack; the isolated runner starts and stops its own services.
- Backend changes (Kotlin/Java) → restart required.
- Frontend changes → Vite hot-reload (no restart).
- Config (`astro.config.mjs`, `application.yml`) → restart.
- Logs: `.e2e-logs/` (gitignored). Max 5 fix iterations.
- **Liveness check is port-bind**, not HTTP: `lsof -iTCP:8080 -sTCP:LISTEN -n -P` (120s budget) and `:4321` (60s budget).
- **Functional checks** use `SECMAN_HOST` for the regular stack or the runner-provided test-only URLs for isolated E2E. Never target regular 8080/4321 for a mutating test.

---

*Last updated: 2026-12-15*

## Recent Changes

Summaries of the three newest only. Every entry is written **verbatim** to `docs/CHANGELOG.md` when it happens — grep there for the full detail.

- **GitHub webhooks (2026-12-19)** — GitHub can now push changes instead of waiting for the import: `POST /api/public/github/webhooks/{connectionId}` is **public by explicit decision** (GitHub cannot present a SecMan credential) and the control is the HMAC-SHA256 signature in `X-Hub-Signature-256` over the exact raw body bytes with the secret stored on the connection (compared with `MessageDigest.isEqual`, body bound as `byte[]`, never as JSON). It answers 404 until `SECMAN_GITHUB_WEBHOOKS_ENABLED=true`; before anything is parsed or stored: body over `max-body-bytes` (1 MiB) 413, no `Content-Length` 411 (`GithubWebhookRequestFilter`, inside the security-headers filter), unknown/disabled connection, no secret, malformed or wrong signature one generic 401. Then dedupe on `X-GitHub-Delivery` (duplicate 200, nothing queued), explicit-field parsing, an event allowlist (`dependabot_alert`, `repository`, `installation_repositories`, `custom_property_values`; everything else `IGNORED`) and 202 with enqueue only; a full queue answers 503. `GithubWebhookDrainScheduler` (every 10 s, guarded claim, `QUEUED`→`PROCESSING`→`DONE`/`FAILED`/`IGNORED`) re-reads GitHub through the installation token (`GET /repositories/{id}`, alerts, the import's `persistRepo`; 404 or an unlisted repository sets `removed_at` for that repository only; `custom_property_values` clears `owner_discovered_at`), coalesces repeated deliveries, ignores installations the connection does not import, never uses the payload for counts or owners, takes no import lease and deletes deliveries after 7 days. New: `GET /api/github/webhooks/{deliveries,status}` (ADMIN), MCP `list_github_webhook_deliveries` and `get_github_webhook_status` (ADMIN, `INTEGRATIONS_READ`, secret reported as a boolean only), a Webhook deliveries tab and webhook URL and secret indicator on the connection card, `scripts/examples/github-dependabot/webhook-test.sh`, `scripts/test/test-e2e-github-webhooks.sh`. Flyway V325. Keys `SECMAN_GITHUB_WEBHOOKS_ENABLED`, `SECMAN_GITHUB_WEBHOOKS_MAX_BODY_BYTES`. See `docs/GITHUB_REPOS.md` (Webhooks). **Verified here**: backend and CLI compile, 104 backend unit tests run through a JUnit launcher outside Gradle (signature, routing, receipt order, worker, client, filter, controllers, MCP tools and permission tables), frontend `npm test` (501) and build; **not verified here**: the database-backed `GithubWebhookEndpointIntegrationTest` and `GithubWebhookDisabledIntegrationTest` (real filter chain, raw body binding of `byte[]` under a JSON content type, stale-cookie anonymous access), V325 against MariaDB, the isolated E2E script, clean backend startup (bean wiring, Flyway). **OWASP: A01/A03/A04/A08/A09 touched** — the one public endpoint is justified and gated by the signature checked before parsing, bounded body and queue, explicit DTO fields, no payload stored, logs carry delivery id, event, connection and outcome only with header values sanitised, admin and MCP reads are ADMIN only and never return a secret.

- **GitHub manual owner notifications (2026-12-19)** — Dependabot alerts now reach repository owners through one manual command, with no scheduler: `notify-github-repo-owners --policy digest|non-decrease|new-critical [--dry-run] [--allowed-domains a,b] [--min-severity] [--retry-failed] [--repo owner/name] [--force] [--format table|json]`, the MCP tools `preview_github_repo_notifications`, `send_github_repo_notifications` (needs `confirm: true`) and `list_github_repo_notifications`, and a Notifications tab with Preview, Send (confirm dialog), Retry failed and the outbox log. **Policies**: `digest` (open alerts at or above `--min-severity`, default high, `low` never notified; counts, change since the previous digest, oldest critical, top 10 alerts), `non-decrease` (the 30-day rule, `--force` unchanged) and `new-critical` (critical alerts first seen since the last successful send); all skip archived, removed, excepted and non-OK repositories. **Oversight mail** in the same command to every enabled ADMIN and SECCHAMPION user whose address passes the filter: unowned repositories with the best suggestion, repositories whose recipients were all rejected by the domain filter (domains only), invalid owner property, alerts not improving for `escalate-after-days` (60), repositories with status DISABLED/FORBIDDEN/ERROR; no deliverable address means `oversightUndeliverable` and CLI exit 1. **Domain filter**: `--allowed-domains` (exact domains, omitted = no restriction, empty = nothing allowed) intersected with the optional ceiling `SECMAN_GITHUB_NOTIFY_ALLOWED_DOMAINS`. **Outbox** `github_repo_notification` (Flyway V324): `INSERT IGNORE` on `event_key` (SHA-256 of policy, recipient, period, repo ids, content hash; period = ISO week, or the send id for new-critical), send outside any transaction, mark SENT/FAILED; an identical second send mails nobody (`alreadySent`); `--retry-failed` resends the failed rows of the current period, at most 5 attempts; a dry run writes nothing and plans exactly what a send mails; logs carry actor, policy, counts and recipient domains only. The 30-day alert (`alert-github-repo-owners`, `send_github_repo_alerts`, `POST /api/cli/github-repo-alerts/send`) keeps its contract, gains `allowedDomains`, and now also skips non-OK repositories and goes through the outbox. New: `POST /api/github/notifications/preview` (ADMIN/VULN/SECCHAMPION), `POST .../send` (ADMIN/SECCHAMPION), `GET /api/github/notifications` (ADMIN/VULN/SECCHAMPION); MCP `list_/create_/delete_github_repo_alert_exception` (reads `VULNERABILITIES_READ`, writes `INTEGRATIONS_WRITE`, send `NOTIFICATIONS_SEND`); CLI `github-exceptions add|list|remove`. The digest, new-critical and oversight templates are byte-identical to secman_source's (`${name}` placeholders through `EmailTemplateRenderer.renderDollar`; `scripts/check-integration-contract.sh` compares them). See `docs/GITHUB_REPOS.md` (Manual notifications). **Verified here**: backend and CLI compile, 470 backend unit tests run through a JUnit launcher outside Gradle (all policies, exclusions, oversight, domain intersection, event keys, dedupe, retry cap, dry run, escaping, MCP confirm, RBAC annotations), `./gradlew :cli:test`, frontend `npm test` (494) and build; **not verified here**: the database-backed outbox race test (`GithubNotificationOutboxIntegrationTest`), V324 against MariaDB, clean backend startup (bean wiring, Flyway) and real SMTP delivery. **OWASP: A01/A03/A04/A09 touched** — endpoints `@Secured` with the REST roles, MCP LISTING + CALLING + role guard, every query value bound, the send needs `confirm: true` over MCP, recipient domains filtered server-side, stored bodies cleared once sent, logs name actor, policy, counts and recipient domains only.

- **GitHub owner resolution, contacts and identity links (2026-12-19)** — who a GitHub repository belongs to is now worked out in SecMan, with or without metadata. A pure resolver (`GithubOwnerResolver`) implements the shared contract `docs/contracts/github-owner-resolution-v1.json` (all 72 owner cases pass): a decisive **custom property** (`owner-email`, `security-contact`; optional, an absent, empty or forbidden property falls through) beats the inference chain (manual or confirmed contacts, application register, CODEOWNERS incl. team maintainers, repository admins, signature-verified committers, owner mapping); only AUTHORITATIVE, HIGH and MEDIUM exist, never LOW. Collectors (`GithubEvidenceClient`) read property values, CODEOWNERS (`.github/`, root, `docs/`, 128 KiB cap), admin collaborators, teams, team maintainers, commits since the lookback and SCIM users with the installation token through the classified, same-origin `readEvidence` call; a 403/404 degrades only that source. `GithubOwnerDiscoveryService` runs after an import when `SECMAN_GITHUB_OWNER_DISCOVERY_ENABLED=true`, on demand and as a dry run, in short batch transactions, never changing manual, confirmed or rejected contacts; suggestions not seen for 180 days are deleted. The effective recipients live on `github_repository` (`recipients`, `unowned`, `owner_property_invalid`) so the Unowned filter is a query, and the 30-day alert now mails them (`ownerEmail` is only the manual override). **Behaviour change**: the import and the owner-mapping create/update no longer write `ownerEmail`; mappings are the ORG_MAPPING source, and V323 releases the values the old import had filled (equal to the mapping) from the manual slot while carrying them over as recipients. Identity links (`github_identity_link`: GitHub login to verified e-mail) come from GitHub sign-in (`OAuthService`, never breaks the login), admin entry/CSV/MCP, SCIM and signed commits, filtered by `trusted-email-domains`. New: `POST /api/github/owner-discovery/jobs` (ADMIN/VULN), `GET /api/github/repositories/{id}/contacts` and `POST .../contacts/{cid}/{confirm,reject}` (ADMIN/VULN/SECCHAMPION, audited), `GET/POST/DELETE /api/github/identity-links`, `POST .../import`, `POST .../upload-csv` (ADMIN); repositories carry `recipients`, `unowned`, `bestSuggestion`; MCP `run_github_owner_discovery`, `list_/confirm_/reject_github_repo_contact(s)`, `set_github_repo_owner_email`, `list_/create_/delete_github_identity_link`, `import_github_identity_links` (reads `VULNERABILITIES_READ`, writes `INTEGRATIONS_WRITE`); CLI `github-owner-discovery`, `github-repo-contacts`, `manage-github-identities`; UI recipients chips, owner candidates with Confirm/Reject, Unowned and Identity links tabs. Flyway V323. Keys `SECMAN_GITHUB_OWNER_DISCOVERY_ENABLED`, `SECMAN_GITHUB_OWNER_PROPERTIES`, `SECMAN_GITHUB_TRUSTED_EMAIL_DOMAINS`. See `docs/GITHUB_REPOS.md` (How the owner is found). **Verified here**: backend and CLI compile, 365 backend unit tests run through a JUnit launcher outside Gradle (vectors, stub-server evidence client, orchestration, recipients, identity links, MCP tools, RBAC annotations), `./gradlew :cli:test`, frontend `npm test` (484) and build; **not verified here**: the database-backed tests, V323 against MariaDB, clean backend startup (bean wiring, Flyway). **OWASP: A01/A03/A08/A09/A10 touched** — endpoints `@Secured` with the REST roles, MCP LISTING + CALLING + role guard, bound parameters only, CSV upload checks size, extension and content type before parsing, every decision and link change logged with actor, target and outcome (recipient domains only), evidence calls pinned to the API origin with validated names and no response body kept.
