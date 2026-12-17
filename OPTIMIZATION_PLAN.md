# secman simplification plan

Goal: the same behavior in less, clearer code. Dead code goes, copy-paste becomes one helper, oversized files get a clear seam, dependencies that nothing imports go away.

Written 2026-12-13 against branch `dev` by a read-only survey. **No code was changed to produce it. This file is deliberately untracked: do not `git add` it.**

The plan is for a Sonnet-class implementer. Each step is small, independent unless it says "needs", and ends with a "Verify" line. Do the steps in order inside a phase, and stop after every step to run its Verify line. One step is one commit.

---

## 0. Ground rules (read first, apply to every step)

1. **Behavior must not change.** No endpoint path, JSON field, MCP tool name/schema, CLI flag/output, DB column or email text may change unless a step says so. If a refactor would change one, stop and skip the step.
2. **Branching.** Work on `dev` or a `task/<name>` branch created from `dev` (CLAUDE.md). Never commit to `main`. Do not push or merge unless asked. Before each commit run `git status` and stage only the files the step touched (never `git add -A`).
3. **Security gates stay binding.** After any backend edit run `./scripts/owasp-check.sh` and state the one-line OWASP verdict. Never loosen `@Secured`, `McpToolPermissions`, `McpToolGuards`, `ExcelSanitizer`, CSP, or validators while "simplifying". A step that removes code in an auth/access path (`AssetFilterService`, `McpTool*`, `SecurityService`) needs a second read of the diff.
4. **Skills have two trees** (`.claude/skills/` and `.agents/skills/`). Any change to one must land in the other in the same commit; `./scripts/check-skill-sync.sh` must exit 0.
5. **Extensions** (`extensions/*`) are separate git repos, gitignored here. Commit inside them path-scoped: `git -C extensions/<repo> commit -m "..." -- <files>`. Never push them, never `git add -A`. Their steps are in Phase 8 and are independent of everything else.
6. **"Delete unused code" steps** must be verified twice: (a) grep the symbol across `src/`, `extensions/`, `tests/`, `scripts/`, docs and `*.yml`/`*.xml`/resources, because Micronaut wires beans, routes, `@EventListener`s, Jackson fields and MCP tool ids by reflection or by string; (b) compile and run the affected tests. Anything referenced from a string, annotation, YAML, SQL or Flyway file is **not** dead.
7. Use the repo's own runners, never raw `./gradlew test`:
   - Backend compile + unit: `./scripts/runbackendtests.sh --tests "*<ServiceName>*"`
   - Whole backend build: `./scripts/test/run-isolated-e2e.sh --database-only -- ./gradlew build`
   - CLI: `./gradlew :cli:test`
   - Frontend: `cd src/frontend && npm test && npm run build`
   - Relay (Go): `cd src/relay && go build ./... && go vet ./... && gofmt -l . && go test ./...`
   - Hygiene gates (diff-scoped): `./scripts/humanizer-scan.sh`, `./scripts/optimizer-scan.sh`
8. **Baseline before touching anything**: run the whole backend build, `:cli:test`, `npm test && npm run build` once and record the pass counts at the top of your working notes. After each phase re-run the affected one and compare. A drop in test count means a test was deleted by mistake.
9. When unsure whether something is dead or one concept vs two that rhyme, **leave it and list it** under "Left alone" in your final report.
10. Final gate (one time, after all phases): `/finalizer` (it owns the full build, `/e2ejs` and `/e2evulnexception`). Workers report "ready for integration" only.

### How big is the prize (measured 2026-12-13)

| Area | Source LOC (non-test) | Notes |
|---|---|---|
| backend `src/main` | 162,414 (1,943 files) | 318 services, 117 controllers, 136 MCP tools, 182 entities |
| backend tests | 55,326 | leave alone except for helper extraction |
| frontend | 91,882 (519 files) | 299 components, 30 files over 600 lines |
| CLI | 33,071 | 52 command classes, 6 copies of the login code |
| shared | 9,145 | `CrowdStrikeApiClientImpl.kt` alone is 2,664 |
| relay (Go) | 11,865 | already stdlib only, leave alone |
| extensions | 43,080 | web_check 20k, source 14.5k, intra_mon 4.4k, ios 4k |

Scanner counts (`./scripts/optimizer-scan.sh --all`, `./scripts/humanizer-scan.sh --all`, repo-wide incl. tests/scripts): 1,287 DUP-BLOCK, 240 FUNC-MAX (>100 lines), 30 FILE-LONG. Most DUP-BLOCKs inside `scripts/` and `tests/` are shared import headers and are noise; the real clusters are listed below.

Realistic outcome of Phases 1-6: roughly 8-12k fewer lines with no behavior change (dead code ~1-2k, MCP tool boilerplate ~3k, CLI ~1.5k, frontend ~3-4k, backend helper dedupe ~1k), plus about 12 dependencies removed.

---

## Phase 1: hygiene and dead files (lowest risk, do first)

### 1.1 Untrack IDE and stray files
- **Files**: `.idea/**` (13 tracked files incl. `dataSources.xml`, `dataSources.local.xml`, `workspace.xml`), `src/frontend/Secman.session.sql`, `src/frontend/cookies.txt`, `src/frontend/package.json-E`, `src/frontend/restart.sh`.
- **Change**: `git rm -r --cached .idea` and the four frontend files; add `.idea/` to `.gitignore`. For `restart.sh` first `grep -rn "frontend/restart.sh\|restart.sh" scripts docs .claude .agents` and delete only if nothing calls it (the root `scripts/restartfrontend.sh` is the canonical one). Do **not** read or print `cookies.txt`; just untrack it. If `cookies.txt` or the `.idea/dataSources*` contain real hostnames or session data, tell the owner in the final report (CLAUDE.md forbids committing confidential data).
- **Payoff**: removes IDE noise and a possible secret/host leak from history going forward.
- **Verify**: `git status` shows only deletions from the index; `git ls-files .idea src/frontend | grep -E 'cookies|session.sql|-E$'` is empty; build unaffected.

### 1.2 Delete unreferenced frontend modules
Static scan found no importer for these. Re-verify each with `grep -rn "<Name>" src/frontend/src src/frontend/test tests` (also `.astro` pages, `client:` directives and string imports) before deleting:
- `src/components/NotificationConfigManagement.tsx` (705 lines)
- `src/components/NoEdrExceptionRequestModal.tsx`
- `src/components/PermissionDenied.tsx`
- `src/components/McpSetupGuide.tsx`
- `src/components/MainContent.tsx`
- `src/components/RequirementFileUpload.tsx`
- `src/components/statistics/TemporalTrendsChart.tsx`
- `src/services/normMappingService.ts`
- `src/utils/releaseFilters.ts`
- Check but expect to delete: `src/components/McpDashboard.tsx`, `src/components/statistics/VulnerabilityByAssetType.tsx` (the only hits were on the file's own name).
- Do **not** delete `src/utils/auth-init.ts` (its name appears in other files; keep unless a real import search proves otherwise).
- **Payoff**: about 2,000 lines.
- **Verify**: `cd src/frontend && npm test && npm run build` (a missing import fails the build).

### 1.3 Delete unused backend classes
Zero references in main and test (verify by grep first, including `@Serdeable` DTOs that a client may deserialize from JSON, which a name search alone would miss; check `docs/` and `src/frontend/src/types` before removing a DTO):
`AffectedAssetRow`, `BatchMappingResult`, `MappingOperation`, `McpApiKeyDelegationRequest`, `McpApiKeyDelegationResponse`, `McpBulkApiKeyRequest`, `McpBulkOperationResponse`, `McpConfigUpdateRequest`, `McpHealthCheckResponse`, `McpPingResult`, `McpServerConfig`, `McpSseEvent`, `McpToolDefinition`, `OutdatedAssetStatsRow`, `CrowdStrikeIdentityLock` (and `CrowdStrikeEnrollmentHistory`, `VulnerabilityStatsRawRow` only if their sole references are tests that you also delete).
- **Verify**: `./scripts/runbackendtests.sh --tests "*Mcp*"` then the full backend build in Phase end.

### 1.4 Delete unused repository methods (23, zero references anywhere)
See Appendix A. For each: remove the method (and its `@Query` if any). Keep a method if a Flyway/JPQL named query or a test references it. Beware `claimToken`, `claimOutstandingReminder`, `releaseOutstandingReminderClaim`: they look like concurrency claims that may be called through reflection or planned for a scheduler; grep scheduler/ and service/ for the claim name before deleting.
- **Verify**: backend compiles; `./scripts/runbackendtests.sh --tests "*Repository*"`.

### 1.5 Delete never-called helper methods and private functions
Appendix B lists 142 non-controller functions that nothing references (main or test). Highest-yield files, all candidates for whole-block deletion:
`SecurityService` (6 unused validators), `InputValidationService` (4), `McpAuditService` (4 analytics methods), `McpAuditLog`, `McpSession`, `McpOperation`, `McpConnectionType`, `McpToolPermission`, `McpEventType`, `EmailProvider`, `EmailStatus`, `TestAccountStatus`, `NotificationConfigService` (6 query helpers), `UserService` (6), `RequirementService` (4), `VersionedEntity`, `EmailNotificationLog`, `RiskAssessmentCreatedEvent`, `McpDelegationService`, `McpAuthenticationService`.
Also the 7 unused `private fun`s: `createManualPage` (in `GetAssetsTool` and `GetAllVulnerabilitiesDetailTool`), `ResponseController.getCurrentUserEmail`, `AlignmentService.hasChanges`, `JwksValidationService.parseJwtWithoutVerification`, `EmailService.sendEmailWithConfigEnhanced`, CLI `QueryCommand.parseDaysOpenToInt`.
- If a whole class becomes empty, delete the class; if a class is then unused, delete its tests too (a test of dead code is dead).
- Skip controller endpoints (the scanner could not see their annotations; Appendix B excludes them on purpose).
- `JwksValidationService` and `SecurityService` are auth code: treat their removals as auth-path changes (rule 3).
- **Verify**: full backend build via the isolated runner; `./scripts/owasp-check.sh`.

### 1.6 Remove the deprecated Risk-Assessment legacy surface (needs owner decision)
`RiskAssessmentController` lines ~136, 150, 763, 784 and `domain/RiskAssessment.kt` lines ~88, 93 carry `@Deprecated` endpoints and fields. Removing them changes the API and the column mapping, so **ask the owner first**; do not do this step on your own.

---

## Phase 2: dependencies that can go

Do one dependency per commit. Remove, then build, then start-check where noted.

### 2.1 Backend (`src/backendng/build.gradle.kts`)
Zero source imports found (main or test):
- `org.jetbrains.kotlinx:kotlinx-serialization-json` (no `import kotlinx.serialization`).
- `io.micronaut.kotlin:micronaut-kotlin-extension-functions` (no use).
- `io.micronaut:micronaut-retry` (no `io.micronaut.retry`/`@Retryable` in backend).
- `org.apache.poi:poi-scratchpad` (only ooxml classes are imported; no hwpf/hslf).
- `org.jetbrains.kotlin:kotlin-stdlib-jdk8` (empty artifact since Kotlin 1.8; `kotlin-stdlib` comes in transitively).
- `org.springframework:spring-core` and `commons-logging` (nothing imports them directly). **Careful**: `spring-security-crypto` needs a logging bridge; remove both, build, and if `BCryptPasswordEncoder` fails at class load, put back only `commons-logging`. Run a login test.
- `jakarta.validation:jakarta.validation-api` is already pulled in by `micronaut-validation`; remove the explicit line.
Keep (verified used): janino + logstash (`logback.xml` `<if>` conditions and encoder), webauthn4j (1 file, real feature), jsoup (5 files), owasp-java-html-sanitizer (1 file: `MaintenanceBannerService`), commons-csv, commons-net (1 file: `IpAddressParser` uses `SubnetUtils`).
- **Optional, only if trivial**: `commons-net` can be replaced by about 15 lines of `java.net.InetAddress`/`BigInteger` CIDR math in `IpAddressParser`, but its tests must stay green and CIDR edge cases (/31, /32, IPv6) must be pinned by new tests first. Skip if tests are thin.
- **Verify**: `./scripts/test/run-isolated-e2e.sh --database-only -- ./gradlew build`; then, because "compile-clean is not runtime-clean", the finalizer's isolated full-stack startup (Micronaut wiring only fails at boot).

### 2.2 Shared and CLI
- `src/shared/build.gradle.kts`: `micronaut-retry` is used in exactly one file; if that file's `@Retryable` can be a plain loop, drop it; otherwise keep. `micronaut-kotlin-extension-functions` unused: drop. `kotlin-stdlib-jdk8`: drop.
- `src/cli/build.gradle.kts`: hard-coded `2.5.0` in two Kotlin lines; use the existing `kotlinVersion` property like the other modules. Drop `kotlin-stdlib-jdk8`. `micronaut-context` is a transitive of `micronaut-runtime`: try removing.
- **Verify**: `./gradlew :cli:shadowJar :cli:test`; run `./scripts/secman --help` once.

### 2.3 Frontend (`src/frontend/package.json`)
- Remove `chartjs-plugin-zoom` (no import anywhere).
- Bootstrap is loaded twice: `Layout.astro` imports `bootstrap/dist/css/bootstrap.min.css` from npm **and** loads `bootstrap.bundle.min.js` from jsDelivr (`BaseLayout.astro` also loads the CSS and icons from there; check `PublicLayout.astro` for the same), pinned to 5.3.3 while npm has 5.3.9. Pick the npm copy: import `bootstrap/dist/js/bootstrap.bundle.min.js` and `bootstrap-icons/font/bootstrap-icons.css` in the layouts and delete the CDN tags in `Layout.astro`, `PublicLayout.astro`, `BaseLayout.astro`. This also lets the CSP drop the CDN origin. `src/layouts/layoutCsp.test.ts` encodes the CSP: update that test with the same change and never loosen the policy.
- `BaseLayout.astro` is used by exactly one page (`pages/login.astro`) and `Layout.astro` by 96. Fold `BaseLayout` into `PublicLayout` or `Layout` and delete it.
- **Verify**: `npm test && npm run build`, then open `/login`, `/` and one data page with the dev server (use `./scripts/startfrontenddev.sh` outside the sandbox) and confirm styles, icons and dropdown/modal JS still work; `/e2ejs` is the finalizer's job.

### 2.4 Root
- `package.json`/`package-lock.json` at repo root exist only for `mcp-remote` and a `qs` override. Check `grep -rn "mcp-remote" scripts docs .claude .agents`; if unused, delete both files and root `node_modules` (ignored).

---

## Phase 3: backend duplication (highest payoff per line)

For every step: introduce the helper, switch **one** caller, run its tests, then switch the rest in the same commit.

### 3.1 One `escapeHtml`
`EmailTemplateRenderer.escapeHtml` already exists (escapes `& < > "`). Ten other classes define their own private copy: `GdprWelcomeEmailListener`, `OAuthService`, `ExceptionRequestNotificationService`, `ApplicationRegisterReminderService`, `UserMappingStatisticsService`, `EolFindingTableRenderer`, `GithubRepoAlertService`, `VulnerabilityExceptionExpiryReminderService`, `NewAccountNotificationService`, `AdminNotificationEmailGenerator`, `AccountFindingAgeReportService`.
- **Catch**: three copies also escape the single quote (`GdprWelcomeEmailListener`, `ExceptionRequestNotificationService`, `UserMappingStatisticsService`). Make the shared one escape `'` as `&#39;` too (superset, safer, A03). Check the email template tests for exact expected strings and update only if a test hard-codes an un-escaped quote.
- Move it to `util/` (there is already `EmailHtmlSanitizer.kt` there), call it from the renderer and the callers, delete the private copies.
- **Payoff**: about 80 lines and one security-relevant function instead of eleven. **Verify**: `./scripts/runbackendtests.sh --tests "*Email*"` and `--tests "*Notification*"`.

### 3.2 One logo loader
`private fun loadLogoInlineImage` exists in 8 services and `EmailTemplateRenderer.loadLogoInlineImage()` is the real implementation. Open each private copy: if it only delegates, inline the call and delete it; if it differs (cache, fallback), keep the difference as a parameter on the shared one.
- **Verify**: same email tests as 3.1.

### 3.3 Excel export boilerplate
Five exporters define `createHeaderRow`, four `setFixedColumnWidths` (`AssetExportService`, `ExceptionRequestExportService`, `VulnerabilityExportService`, `ExportJobService`, `ApplicationRegisterExportService`, plus `RequirementController`). Their header **lists** differ but the loop is identical. Add to `util/ExcelCellUtils.kt`: `Sheet.writeHeader(headers: List<String>, style: CellStyle)` and `Sheet.fixColumnWidths(widths)`. Do **not** touch the `ExcelSanitizer.sanitize()` calls on data cells.
- A duplicated 70-line block also sits in `VulnerabilityExportService:278`, `ExportJobService:918` and `ApplicationRegisterExportService` (about 76 lines each): diff the three, extract the common part (style creation, streaming into the response) into one internal class `ExcelWorkbookWriter`.
- **Payoff**: about 300 lines. **Verify**: `ExcelSanitizerTest`, `--tests "*Export*"`; export a small file in an isolated stack and open it (no E2E opens exports, so a regression here is invisible otherwise).

### 3.4 One error-response helper
There is already `data class ErrorResponse(val error: String)`, yet controllers write `HttpResponse.badRequest(mapOf("error" to ...))` 180 times (20 of them the identical string `"An internal error occurred"`, 5 `"User not found"`, 5 `"UseCase not found"`).
- Add `controller/Responses.kt` with `fun badRequest(msg)`, `notFound(msg)`, `internalError()` returning `HttpResponse<ErrorResponse>`. **JSON shape must stay `{"error": "..."}`** (frontend and the `extensions/` clients read `error`).
- Convert controllers file by file, starting with the ones that have the most hits (`grep -c 'mapOf("error"' src/backendng/src/main/kotlin/com/secman/controller/*.kt | sort -t: -k2 -nr | head`).
- Never put exception text (`e.message`) into a client response while converting (A05); 5 sites do (`mapOf("error" to e.message)`): switch those to a generic message and log the exception. List them in the report since it is a (tiny, security-positive) behavior change.
- **Verify**: controller tests; `grep -rn 'mapOf("error"' controller | wc -l` falls toward 0.

### 3.5 MCP tool boilerplate (biggest single backend win)
136 files in `mcp/tools/`, 151 hand-written `inputSchema` nested `mapOf(...)` trees and about 240 `arguments["x"] as? String/Number` casts (59 of them `as? Number)?.toInt()`). Example: `GetAssetsTool` spends about 45 lines describing 7 parameters.
- Step A: add `mcp/McpArgs.kt` with extension functions on `Map<String, Any>`: `string(key)`, `int(key, default)`, `long`, `bool`, `stringList`. Replace the casts in **one** tool and run its test.
- Step B: add a tiny schema builder in the same package: `objectSchema { string("name", "Filter by asset name", maxLength = 255); int("page", "Page number", min = 0, default = 0) }` producing exactly the same `Map` as today. Convert one tool and assert with a unit test that the produced map `==` the old literal (copy the old literal into the test as the expectation, then keep the test as a guard for the builder).
- Step C: convert the tools in batches of 10 (alphabetical), running `--tests "*Mcp*"` after each batch. **The tool `name`, `description`, schema contents and `McpToolPermissions.LISTING/CALLING` entries must not change** (CLAUDE.md A01: a missing entry fails closed, a missing guard fails open). Do not touch `McpToolGuards` calls.
- Also collapse near-twins that share an 83-line block: `GetAssetsTool`, `GetScansTool`, `GetVulnerabilitiesTool`, `GetAllAssetsDetailTool`, `GetAllVulnerabilitiesDetailTool`, `GetAllAccessibleVulnerabilitiesTool`, `GetAssetScanResultsTool` (paging, bound checks, access filtering): extract a shared `McpPagedQuery` helper for the page/pageSize clamp (500 max / 50,000 total) and the result envelope.
- **Payoff**: about 3,000 lines. **Verify**: `tools/list` output before and after must be byte-identical: write a throwaway test that serializes `McpToolRegistry` `tools/list` to JSON, run it on the baseline commit and after each batch, and diff.

### 3.6 Self-duplicated service code
- `AlignmentEmailService`: blocks at 204 and 278 (71 lines), 762 and 837 (72 lines) are copies of each other: extract two private functions parameterized by the differing label/template.
- `CrowdStrikeQueryService`: 423 and 497 (65 lines), same treatment.
- Re-run the optimizer scan for backend `src/main` only: `./scripts/optimizer-scan.sh --all | grep 'DUP-BLOCK' | grep 'backendng/src/main'`, and handle the top 10 by line count after the ones above.
- **Verify**: the matching `*ServiceTest*`.

### 3.7 Two copies of the CrowdStrike client types have drifted
`src/shared/.../CrowdStrikeVulnerabilityDto.kt` and `src/backendng/.../dto/CrowdStrikeVulnerabilityDto.kt` (74 duplicate lines), `CrowdStrikeQueryResponse.kt`, `JacksonObjectMapperFactory.kt`, `EmailConfig.kt`, `Vulnerability.kt` exist in more than one module under the same simple name. The shared one already has `ipAddresses`, `adDomain`, `osVersion` that the backend copy lacks, and the backend copy carries validation annotations.
- **Do only the DTO and `JacksonObjectMapperFactory` pair, and only after reading both**: make the backend DTO the one used for validated request bodies, and have it extend or map from the shared one rather than copying it. If that needs `@Valid` cascade changes, **stop and ask**: CLAUDE.md notes the null-timestamp handling here is a deliberate security decision (unknown detection date must stay unknown).
- **Verify**: `--tests "*CrowdStrike*"` and `./gradlew :cli:test`.

### 3.8 Config controllers and `findAll()` followed by a filter
38 FETCH-ALL-FILTER hits; the cheap, safe group is the "singleton configuration row" controllers (`EmailConfigController:79`, `FalconConfigController:52`, `GithubConfigController:61`, `TranslationConfigController:104`, `DemandClassificationController:128`, `UserController:132`, `StandardController:81`, `RequirementController:194`). Replace `findAll().filter { ... }.firstOrNull()` with a derived query (`findFirstByActiveTrueOrderByUpdatedAtDesc`-style). `ConfigBundleService` has 13 more at lines 362-761: leave it, it is an admin export/import that reads whole tables on purpose; only add a comment saying so.
- **Verify**: the matching controller tests; behavior identical for empty and multi-row tables (add one test each if missing).

### 3.9 Split the files that mix concerns (do not count this toward line savings)
Only split where there is an obvious seam, moving code verbatim:
- `controller/RequirementController.kt` (1,751 lines): lines 450-1700 are Word/Excel export plus translation. Move them into `service/RequirementExportService.kt` (and `RequirementTranslatedExportService.kt`), leaving the controller as routes. Also the eight `exportToDocx*` / `exportToExcel*` endpoints differ only by "all vs use-case" and "plain vs translated": make the use-case filter a parameter.
- `controller/WorkgroupController.kt` (1,413), `AlignmentController.kt` (1,246), `VulnerabilityManagementController.kt` (1,240), `AssetController.kt` (1,234): move private helpers and request/response DTOs to sibling files; keep `@Controller`/`@Secured` annotations untouched so routes and roles do not move.
- `repository/VulnerabilityRepository.kt` (1,813 lines, 15 duplicate blocks): the many near-identical native queries differ by `WHERE` fragments. **Do not build queries by string concatenation (A03).** Instead group by purpose into interfaces only if Micronaut Data allows; otherwise leave it and note it.
- `service/VulnerabilityService.kt` (1,807), `service/OAuthService.kt` (1,236), `service/CrowdStrikeVulnerabilityImportService.kt` (1,474), `shared/.../CrowdStrikeApiClientImpl.kt` (2,664): leave the CrowdStrike import (CLAUDE.md "Transactional replace" is a documented incident area). Split `CrowdStrikeApiClientImpl` by API area (auth, hosts, vulnerabilities, remediation) only if each piece is already a cohesive group of private functions.
- **Verify**: class-by-class unit tests; routes unchanged (`GET /` route listing from the isolated stack's startup log before/after).

---

## Phase 4: CLI (`src/cli`)

### 4.1 One login implementation
The "POST `/api/auth/login`, read `secman_auth` from Set-Cookie" code is copy-pasted in `CliHttpClient`, `VulnerabilityStorageService`, `RequirementCliService`, `UserMappingCliService`, `AccountOnboardingCliService` and `DeduplicateVulnerabilitiesCommand` (80 duplicate lines each). `CliHttpClient.authenticate` already exists: make the other five call it and delete their copies (keep each class's own log wording only if a test asserts it).
- **Payoff**: about 400 lines. **Verify**: `./gradlew :cli:test`, plus `./scripts/secman` with a wrong password still exits with the same message.

### 4.2 Picocli mixins
`--backend-url` and friends are redeclared in 28 commands; the S3 options (`--bucket`, `--key`, `--file-format`, `--show-errors`, `--aws-region`, `--aws-profile`) in `DownloadParseCommand`, `DownloadS3Command`, `ListBucketCommand`, `PrintS3Command`, `ImportS3Command`, `ListCommand` (119-121 duplicate lines).
- Create `commands/options/BackendOptions.kt`, `AuthOptions.kt`, `S3Options.kt` as picocli `@Mixin` classes carrying the same option names, descriptions and defaults, and replace the fields. **Option names, aliases, defaults, descriptions and required flags must be identical**: capture `./scripts/secman <cmd> --help` for every command before and after and diff them (script it with a loop over `./scripts/secman --help`).
- `ListCommand:222-343` and `ImportS3Command:672-790` are the same 120 lines (S3 object listing and format sniffing): move to `service/S3DownloadService.kt`, which already exists.
- **Payoff**: about 1,000 lines. **Verify**: help-output diff is empty; `:cli:test`.

### 4.3 Notification command template
About 21 commands (`SendPatchNotificationsCommand`, `AlertGithubRepoOwnersCommand`, `NotifyNewAccountsCommand`, `SendExceptionExpiryRemindersCommand`, `SendEolNotificationsCommand`, `SendApplicationRegisterRemindersCommand`, `SendAdminSummaryCommand`, `NotifyUsersOverdueCommand`, ...) share a 90-line skeleton: resolve URL and credentials, authenticate, POST a body, print a banner and a summary. Extract an abstract `BackendCommand : Runnable` with `protected fun call(path, body)` and `printSummary(...)`; keep each command's own request-building and summary lines.
- **Verify**: help diff (as 4.2); run each with `--dry-run` against an isolated stack where it supports one.

### 4.4 Oversized CLI files
`SecmanCli.kt` (1,539 lines), `UserMappingCliService.kt` (1,512), `VulnerabilityStorageService.kt` (1,351), `ServersCommand.kt` (756), `ImportS3Command.kt` (793). Inspect first; `SecmanCli.kt` is likely a registration list plus helpers: move helpers out, keep the `@Command(subcommands = [...])` list in place. Do 4.1-4.3 first, since they remove most of the length.

---

## Phase 5: frontend (`src/frontend`)

Rules: the Node test runner cannot import `.tsx`, so pull logic into `.ts` modules (with `*.test.ts`) when extracting; run `npm test && npm run build` after each step.

### 5.1 One config-management shell
`EmailConfigManagement` (769), `TranslationConfigManagement` (688), `GithubConfigManagement` (499), `FalconConfigManagement` (449), `SlackConfigManagement` (253), `TelegramConfigManagement` (198) repeat load/save/test/error-banner state (61 duplicate lines between Falcon and Github alone). Extract `hooks/useConfigForm.ts` (load, dirty tracking, save, test-connection, error/success state) and a `ConfigCard` component. Convert Falcon and Github first, review, then the rest. Keep the `***HIDDEN***` "keep existing secret" semantics exactly.
- **Payoff**: about 1,000 lines.

### 5.2 Import/Export pages
`Export.tsx` (784, 19 duplicate blocks), `ImportExport.tsx` (736, 17), `Import.tsx` (670, 10) overlap. First check what `pages/export.astro`, `import-export.astro`, `import.astro` expose in the nav (`workspaceNav.ts`): if two pages offer the same function, **ask the owner** whether one route can be removed. Otherwise extract the shared upload form, progress and result table into `components/import/*` and use them in all three.

### 5.3 Shared table/pagination
60-68 line identical table + pager blocks sit in `ReleaseList`, `ReleaseDetail`, `ProductsOverview`, `OutdatedAssetsList`, `OutdatedAssetDetail`, `NotificationLogs`, `AwsAccountSharingManager`, `Ec2ComplianceDashboard`. Extract `components/common/Pager.tsx` and `useSort.ts` first (low risk), then a `DataTable` only if three call sites really share props.

### 5.4 One HTTP convention
Three styles coexist: `axios` (15 files), raw `fetch` (26), the `authenticated*` helpers (about 166 call sites). All send the HttpOnly cookie. Do not add more styles. Convert the 26 raw `fetch` files to `authenticatedFetch` (`utils/auth.ts`) where they hit `/api/*`. Removing `axios` entirely (15 files, one global interceptor in `utils/csrf.ts`) is optional and only worth it if the CSRF behavior is re-verified: leave it unless the owner asks.
- `services/exceptionRequestService.ts` has 12 duplicate blocks: collapse its request wrappers into one generic function.

### 5.5 Split the 1,000+ line components
`RequirementManagement.tsx` (1,513), `UserManagement.tsx` (1,437), `AssetManagement.tsx` (1,334), `CurrentVulnerabilitiesTable.tsx` (1,298), `CrowdStrikeVulnerabilityLookup.tsx` (1,209), `RiskAssessmentManagement.tsx` (1,091), `ApplicationRegister.tsx` (1,005), `AwsAccountSharingManager.tsx` (987). For each: move modals into their own files, move fetch/state into a `useX` hook, move pure helpers (formatting, filtering, sorting) into a tested `.ts`. Do one file per commit, never change JSX output.
- **Verify**: `npm run build`; view the page in the dev stack; `/e2ejs` at the end.

### 5.6 Dependencies after the above
After 5.1-5.5 re-run `grep -rlE "from 'date-fns'" src` (2 files) and `exceljs` (3 files in `utils/`): if date-fns is only used for formatting in one place, replace with `Intl.DateTimeFormat` and drop it; leave exceljs (real feature).

---

## Phase 6: scripts and tests

### 6.1 Collapse the `*aws.sh` twins
Seven script pairs differ only in where secrets come from: `startbackenddev(aws)`, `startfrontenddev(aws)`, `e2e-test(aws)`, `release-e2e-test(aws)`, `import(aws)`, `deleteoutdated(aws)`, `sync-workgroup-assets(-aws)`, plus `secmanngaws`, `secmanreportenvaws`, `secmansercaaws`. A resolver already exists: `scripts/lib/mcp-credentials.sh` (`--secrets pass|aws`) and `scripts/lib/aws-secrets.sh`. Make the plain script accept `--secrets aws|pass` (default `pass`), source the lib, and turn each `*aws.sh` into a 3-line wrapper or delete it. **CLAUDE.md says the dev-start scripts are canonical: keep their names and behavior for `pass-cli`**; the AWS variant stays reachable under its old name as a thin wrapper so cron/systemd units (`scripts/systemd/`) keep working.
- **Verify**: `./scripts/test/mcp-credentials-test.sh`, `bash -n` on every touched script, and `shellcheck` if installed. Do not run the dev-start scripts inside a sandbox.
- Not dead (do not delete): `scripts/e2e-test.2.sh` is called by `e2e-test.sh` and `e2e-testaws.sh`.

### 6.2 Shell tests with 200-440 line `check_prerequisites`
`tests/release-e2e-test.sh` (401-line function), `tests/mcp-e2e-workgroup-test.sh` (441), `tests/s3-user-mapping-import-e2e-test.sh` (274), `tests/s3-list-bucket-e2e-test.sh` (232), `tests/mcp-e2e-default-roles-test.sh` (199) repeat the same `assert_*` helpers and color variables (`NC` in each). Move them into `tests/lib/assert.sh` (there is already `tests/lib/secman-test-tls.sh`) and source it. Do not run these unless the isolated runner is used (CLAUDE.md database safety).
- **Verify**: `bash -n`; run one converted test via `./scripts/test/run-isolated-e2e.sh -- <test>`.

### 6.3 Playwright specs
`tests/e2e/*.spec.ts` repeat a 19-line login/setup header (`admin-asset-vuln`, `vuln-lense`, `ai-risk-assessment`). Move to `tests/e2e/fixtures.ts`. Low value, do last.

### 6.4 Backend tests
Leave alone except: when a Phase 1 deletion makes a test dead, delete that test in the same commit. The 55k lines of tests are the safety net for everything above.

---

## Phase 7: skills, docs, config (owner decisions flagged)

- `.claude/skills/` and `.agents/skills/` hold two near-identical 376-424 KB copies kept in sync by `scripts/check-skill-sync.sh`. A generator (one source, two renderings) would halve the maintenance, but CLAUDE.md defines the two-tree rule as canonical: **only propose this to the owner, do not implement**.
- `CLAUDE.md`'s "Recent Changes" is about 12 KB of prose that is already duplicated in `docs/CHANGELOG.md` (184 KB). Keep only the three newest as one-liners with a link: shortens every agent's context for free. Edit `AGENTS.md` consistently where it mirrors (the two files are meant to be synced).
- `docs/superpowers/` (364 KB) and `docs/plans/` (188 KB) look like planning artifacts: ask whether they are still needed before archiving.
- Root clutter: `review.cloudfile.txt`, `review.cov.txt` (ignored, delete locally), `logs/`, `output/` (ignored). `secman.env`, `secmanpp.env`, `src/adread/adread.env` are tracked but contain only `pass://` references (no secrets): fine, but `secman.env` and `secmanpp.env` differ only in vault name case; ask the owner if both are needed.
- `src/supplier-portal`, `src/webdep`, `src/adread` are not mentioned in `CLAUDE.md`'s stack list; either document them in one line or ask the owner whether they are live.

---

## Phase 8: extensions (separate repos, independent of the rest)

Commit inside each repo path-scoped; never push. Run each repo's own tests (`pytest` in its venv; `uv run pytest` where `uv.lock` exists). `secman_ai_github` and `secman_visual_check` are listed in `extensions/README.MD` but are **not cloned** here: not reviewed. The web-check client appears to contain the visual checker (`src/visual.py`).

### 8.1 `secman_web_check`
- `src/cli.py` (1,448 lines): `scan()` is a single **716-line function**. Split it into stage functions (resolve targets, build config, run scanners, persist, deliver) with an explicit small dataclass passing state; behavior and flags identical (`typer` options stay on `scan`). Also split `audit_import` (111) and `delivery_command` (95). Verify with `pytest tests/test_cli.py tests/test_orchestrator.py` and a diff of `--help` output.
- `orchestrator.py` (966) and `visual.py` (948): after the above, extract only clear seams.
- `scripts/`: `scan-list.sh`, `scan-list-aws-secrets.sh`, `scan-list-proton-pass.sh`, `scan-with-proton-pass.sh`, `scan-with-aws-secrets.py` are secret-source variants of one script; apply the same `--secrets` idea as 6.1.
- `src/external_worker.py` showed no importer: confirm whether it is launched as `python -m` or by path before deleting.
- Docs: `docs/ARCHITECTURE_REVIEW.md`, `docs/plans/`, `docs/superpowers/` are review/plan artifacts; ask whether to archive.
- The contract fixture (`docs/contracts/integration-direct-run-v1.json` in secman) must still pass `./scripts/check-integration-contract.sh --run` after any change to the client's submission code.

### 8.2 `secman_source`
- Twelve launcher scripts (`startscan`, `startrepos`, `startissues`, `startweb` x plain/`-aws`/`-pass`, 9-126 lines each): the `-aws`/`-pass` variants embed the secret lookup. Move it to one `scripts/secret-env.sh` (or `src/secman/secret_launch.py`, which already exists) and make each variant a 3-line caller of one `start.sh <tool> [--secrets aws|pass]`.
- `review.py` (746), `cli.py` (641), `privacy.py` (525), `scanners.py` (504): leave unless a function exceeds 100 lines.
- Untracked-in-repo: `test.json`, `output/`, `dist/`: confirm ignored; if tracked, untrack.

### 8.3 `secman_intra_mon`
- `src/secman_intra_mon/cli.py` (971 lines): same function-split treatment as 8.1. `storage.py` (497) and `output.py` (410): check for duplicated row-to-dict code.

### 8.4 Cross-repo duplication (leave, but record)
`integration_outbox.py` exists in `secman_web_check` (168 lines) and `secman_source` (159 lines) with about 23 differing lines, and each repo has its own `secman.py`/`integration.py` REST client. The repos are deliberately independent (own remote, own review), so a shared package would add a dependency between them. **Do not merge them.** Instead keep the two outbox files line-for-line identical apart from names so a fix in one can be copied to the other.

### 8.5 `secman_app_ios`
No findings worth a change (4k lines, no dependencies, relay-only). Leave it.

---

## Phase 9: relay and other Go (leave)
`src/relay` is stdlib-only, 11.9k lines, gate-clean by contract: do not touch. `src/supplier-portal` and `scripts/mcp` are tiny; the DUP-BLOCK hits there are identical import headers.

---

## Performance findings (out of scope for "shorter", listed so they are not lost)
`./scripts/optimizer-scan.sh --all` reports 93 QUERY-IN-LOOP, 38 FETCH-ALL-FILTER, 17 UNPAGED, 3 TXN-BLOCKING-IO (`AlignmentEmailService:743`), 1 TIMER-LEAK. Real candidates: `ImportController:837`, `AssetImportService:101/263`, `AssetMergeService:315`, `RequirementController:265-384`, `WorkgroupController:1065/1154`, `AssetFilterService:113/230` (UNPAGED in the access-control path: do not touch without a second reviewer). Treat as a separate task.

---

## Order of work and stop points

1. Phase 1 (1.1-1.5), then build + tests. **Stop, report counts.**
2. Phase 2 (2.1-2.4), then backend/CLI/frontend builds. Backend needs the isolated full-stack startup check before merge.
3. Phase 3 in this order: 3.1, 3.2, 3.3, 3.4, 3.6, 3.5 (largest), 3.8, 3.7, 3.9.
4. Phase 4 (4.1, 4.2, 4.3, 4.4), Phase 5 (5.1, 5.3, 5.4, 5.2, 5.5, 5.6), Phase 6.
5. Phase 8 whenever convenient; it never blocks the others.
6. Phase 7 and the owner-decision items last or never.

Final report format for the implementer: per step, the commit, lines removed (`git diff --shortstat`), the Verify command and its result, and anything skipped with the reason. End with the one-line OWASP verdict required by CLAUDE.md.

---

## Appendix A: repository methods with zero references (main, test, anywhere in `src/`)

Generated 2026-12-13 by a token-count scan; re-run the grep before deleting each.

- `AccountOnboardingInviteRepository.kt`: `findByAwsAccountIdOrderByCreatedAtDesc`
- `AccountOnboardingQuestionRepository.kt`: `findByActiveTrueOrderByDisplayOrderAscIdAsc`
- `AccountOnboardingRuleRepository.kt`: `findByActiveTrueAndIsDefaultTrue`
- `AccountOnboardingRuleRepository.kt`: `findByUseCaseId`
- `AssessmentTokenRepository.kt`: `findValidTokensByRiskAssessmentId`
- `AssessmentTokenRepository.kt`: `claimToken`
- `AssetRepository.kt`: `findAccessibleAssetPage`
- `AssetRepository.kt`: `findByCrowdStrikeLastImportedAtBefore`
- `DemandClassificationRepository.kt`: `findByOverriddenBy_Id`
- `DemandRepository.kt`: `findByApproverId`
- `EolProductRepository.kt`: `findBySourceKey`
- `EolReleaseRepository.kt`: `findByEolProductId`
- `EolReleaseRepository.kt`: `findByEolProductIdAndCycle`
- `FalconConfigRepository.kt`: `findMostRecent`
- `IsmsReviewParticipantRepository.kt`: `existsByReviewIdAndUserId`
- `RelayIdentityRepository.kt`: `deleteByUserIdAndProvider`
- `RelayIdentityRepository.kt`: `countByUserId`
- `RequirementRepository.kt`: `findCurrentByNormName`
- `RequirementRepository.kt`: `findCurrentByUsecaseNameOrTextField`
- `RiskAssessmentRepository.kt`: `claimOutstandingReminder`
- `RiskAssessmentRepository.kt`: `releaseOutstandingReminderClaim`
- `ScanRepository.kt`: `findByUploadedByInOrderByScanDateDesc`
- `UserRepository.kt`: `findByWorkgroupsIdInOrderByUsernameAsc`

## Appendix B: non-controller functions with zero references

Caveat: `getX`/`isX` methods on entities and DTOs can be serialized by Jackson/Serde or read by JPA property access; confirm the class is not `@Serdeable`/`@Entity` accessed by property, and that no Thymeleaf template or JSON contract uses the name, before deleting. Functions in `controller/` are excluded on purpose (route annotations hide their use).

- `service/NotificationConfigService.kt`: `getConfigurationByName`, `getConfigurationsByTiming`, `getConfigurationsByFrequency`, `getImmediateNotificationConfigs`, `getScheduledNotificationConfigs`, `getMatchingConfigurations`, `getConfigurationsContainingEmail`, `getConfigurationsWithConditions`, `getConfigurationsWithoutConditions`, `getConfigurationsByPriority`, `getConfigurationsDueForScheduledNotification`, `getConfigurationsCreatedBetween`, `getRecentlyUpdatedConfigurations`, `cleanupOldInactiveConfigurations`, `countConfigurationsByStatus`, `countConfigurationsByTiming`, `countConfigurationsByFrequency`
- `service/UserService.kt`: `getAllUsers`, `getUserByEmail`, `getUserByUsernameOrEmail`, `createUser`, `updateUser`, `searchUsers`, `getActiveUsers`, `getUsersByRole`, `countAdminUsers`
- `domain/McpAuditLog.kt`: `getContextDataAsJson`, `isPerformanceEvent`, `isDelegatedRequest`, `getPerformanceMetrics`, `createToolCall`, `securityEventsQuery`, `performanceIssuesQuery`, `userActivityQuery`
- `service/SecurityService.kt`: `userHasAccessToRiskAssessment`, `isValidUsername`, `sanitizeTextInput`, `validatePath`, `isValidUrl`, `containsSqlInjectionPattern`, `generateSecureToken`
- `domain/McpSession.kt`: `getCapabilitiesAsJson`, `getClientVersion`, `getConnectionTimeoutMinutes`, `createCapabilitiesJson`, `isExpiredQuery`
- `domain/EmailNotificationLog.kt`: `markAsRetrying`, `isRetryDue`, `getTimeUntilRetry`, `getDeliverySummary`
- `domain/McpOperation.kt`: `getHttpMethods`, `isModifying`, `requiresElevatedPermissions`, `getRiskLevel`
- `domain/VersionedEntity.kt`: `markAsHistorical`, `markAsCurrent`, `isCurrentVersion`, `belongsToRelease`
- `service/InputValidationService.kt`: `validatePhoneNumber`, `validateAlphanumeric`, `validateJson`, `validateDateString`
- `service/McpAuditService.kt`: `getSecurityEvents`, `generateComplianceReport`, `analyzeUserBehavior`, `getPerformanceOverview`
- `service/RequirementService.kt`: `getAllRequirements`, `getRequirementsByLanguage`, `getRequirementsByUsecaseId`, `getRequirementsByNormId`
- `domain/McpApiKey.kt`: `requiresAdminPrivileges`, `validatePermissionsString`, `generateKeyId`
- `domain/McpConnectionType.kt`: `getMaxConcurrentConnections`, `getContentType`, `requiresKeepAlive`
- `domain/RiskAssessmentNotificationConfig.kt`: `withUpdatedRecipients`, `withUpdatedConditions`, `toggleActive`
- `domain/User.kt`: `isRisk`, `isReq`, `isSecChampion`
- `domain/enums/EmailProvider.kt`: `getDefaultSmtpConfig`, `getDefaultImapConfig`, `requiresAppPassword`
- `event/RiskAssessmentCreatedEvent.kt`: `shouldTriggerImmediateNotification`, `getEventType`, `getEventSeverity`
- `service/McpAuthenticationService.kt`: `validateApiKeyFormat`, `getAuthenticationStats`, `getRecentAuthFailures`
- `service/McpDelegationService.kt`: `getFailureCount`, `clearFailures`, `isDelegationStructurallyAllowed`
- `domain/AlignmentSnapshot.kt`: `forAdded`, `forModified`
- `domain/Asset.kt`: `isPublicIp`, `isInternetFacing`
- `domain/McpEventType.kt`: `isErrorEvent`, `getLogLevel`
- `domain/McpToolPermission.kt`: `getEffectiveRateLimit`, `isCachingAllowed`
- `domain/TestEmailAccount.kt`: `withTestResult`, `getLastTestResultMap`
- `domain/enums/EmailStatus.kt`: `afterFailedRetry`, `afterSuccessfulSend`
- `domain/enums/TestAccountStatus.kt`: `afterSuccessfulVerification`, `afterFailedVerification`
- `service/EmailService.kt`: `sendBulkNotificationEmails`, `validateEmailConfigConnectivity`
- `service/ExceptionRequestAuditService.kt`: `logStatusChange`, `getAuditTrail`
- `service/McpSessionService.kt`: `getSessionsForApiKey`, `closeAllSessionsForApiKey`
- `service/McpToolPermissionService.kt`: `revokePermission`, `grantReadOnlyPermissions`
- `service/RiskAssessmentAccessService.kt`: `canViewAwsAccountAssessment`, `canAnswerAwsAccountAssessment`
- `service/VulnerabilityExceptionService.kt`: `isVulnerabilityExcepted`, `findMatchingException`
- `cli/commands/ManageWorkgroupsCommand.kt`: `getAdminUserOrThrow`
- `cli/export/ExportService.kt`: `exportToMultiple`
- `cli/model/BatchMappingResult.kt`: `toSummaryString`
- `cli/service/CliHttpClient.kt`: `postString`
- `crowdstrike/auth/CrowdStrikeAuthService.kt`: `getCachedToken`
- `crowdstrike/model/Host.kt`: `vulnerabilitiesBySeverity`
- `domain/AdminNotificationSettings.kt`: `validateSenderEmail`
- `domain/AssetHeatmapEntry.kt`: `calculateHeatLevel`
- `domain/Demand.kt`: `validateAssetInformation`
- `domain/EmailConfig.kt`: `getImapProperties`
- `domain/RiskAssessment.kt`: `getBasisValidationErrors`
- `domain/ScanResult.kt`: `getEffectiveName`
- `domain/UserMapping.kt`: `isAppliedMapping`
- `service/AccessDenialLogger.kt`: `logAccessDenial`
- `service/AdminNotificationService.kt`: `getSenderEmail`
- `service/AwsAccountSharingService.kt`: `listSharingRulesForSourceUser`
- `service/IntegrationAccessService.kt`: `requireCurrentAsset`
- `service/IpAddressParser.kt`: `numericToIp`
- `service/NotificationService.kt`: `processNewVulnerabilityNotifications`
- `service/OAuthService.kt`: `findStateByValue`
- `service/OutdatedAssetService.kt`: `getVulnerabilitiesForAssetWithAuth`
- `service/ReminderStateService.kt`: `resetState`

Total: 142 functions in 54 files.

