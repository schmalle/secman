# Scanner integration optimization plan: `secman_source` and `secman_web_check`

*Evaluated 2026-12-11 against SecMan `f9ed767`, `secman_source` `16b7f01` and
`secman_web_check` `d31de37`. This document is the coordinating plan. Each extension
has its own plan for its side:*

- `secman_source`: `docs/secman-integration-optimization-plan.md`
- `secman_web_check`: `docs/plans/2026-12-11-secman-integration-optimization.md`

*Status: Phases 0-2 implemented on 2026-12-11 (see section 6); Phase 3 awaits decisions.*

---

## 1. How the integration works today

| | `secman_source` (SOURCE_CODE) | `secman_web_check` (WEB_SECURITY / VISUAL) |
|---|---|---|
| Write path | `POST /api/integrations/v1/runs` only | `POST /runs` (scanner-bound) **and** `POST /direct-runs` (`--secman-direct`, modes `security`, `security-extended`, `visual`, `pqc`) |
| Subject selection | explicit `--secman-scanner-id` + `--secman-subject-id`; `--secman-target` scans a GitHub-bound subject | URI/hostname/AWS-account matching against all subjects, `--targets-from-secman`, or server-side match on direct runs |
| Auth | `SECMAN_TOKEN` (bearer JWT) or username/password login | same |
| HTTP stack | stdlib `urllib`, no proxy, no redirects | `httpx` + `truststore`, no proxy env, no redirects |
| Queue | `integration_outbox.py` (SQLite, private dir, sender lock) | near-identical copy, extended for direct records |
| Coverage | always `completeCoverage=false` (enforced again by SecMan) | resolves only for an approved passive baseline profile, live 200 response, no redirect |
| Contract test | top-level key subset against `integration-run-v1.json` | key-set test against `integration-direct-run-v1.json` (see 2.1) |

Both clients are careful: credentials never enter the queue, retries replay an identical
body under the same `runKey`, terminal failures block a scanner until an explicit
`--resume-blocked`, and secret-looking text is replaced before upload (source). The
server side (`IntegrationRunValidator`, `IntegrationScanService`,
`IntegrationDirectRunService`, `IntegrationAccessService`) enforces limits, run-key
idempotency, the stale-snapshot check and asset scope. All existing integration tests
pass (`secman_source`: 8, `secman_web_check`: 40 in the four integration modules).

The plan below keeps every one of those properties. It targets efficiency, contract
safety and data quality, not a redesign.

## 2. Findings

Severity is about integration impact, not exploitability. No finding is an access
control bypass.

### 2.1 Contract gate does not test what ships (high)

1. **The CI workflow cannot pass.** `scripts/check-integration-contract.sh` compares the
   fixture copy in `extensions/secman_source`, but
   `.github/workflows/integration-contract.yml` neither takes a `secman_source` revision
   nor checks it out. The first `cmp` fails, so the manual workflow has been red since
   `secman_source` joined the gate.
2. **`secman_web_check` tests a payload builder production does not use.**
   `secman.build_run_body` / `build_direct_run_body` are exercised by
   `tests/test_secman_direct.py` (the only fixture conformance test) and
   `tests/test_secman_integration_results.py`, but the CLI uploads through
   `delivery.templates` / `delivery.direct_templates`, which build the body again from
   the JSON report. The two builders already differ: the dead one resolves on
   `result.complete`, the live one requires the approved baseline hash. A wire change in
   `delivery.py` is invisible to the fixture test, and reviving the dead builder would
   silently weaken the resolution rule.
3. The web copy of `integration-run-v1.json` is compared byte-for-byte but read by no test.
4. The gate script does not run `tests/test_secman_direct.py` (or its replacement).
5. The source fixture test checks top-level keys only, not finding keys.

### 2.2 Subject discovery is N+1 over HTTP and unbounded on the server (high, performance)

- Both clients call the full paged `GET /scanners/{id}/subjects` listing inside
  `prepare()`, **once per queued item**. `secman_web_check` uploads one item per target,
  so a 200-target list with 300 bound subjects costs 200 × 3 listing requests before the
  first run is submitted. `secman_source --secman-target` lists everything to find one ID.
- Server side, `IntegrationReadService.subjects` binds `AssetFilterService.getAuthorizedAssetIds()`
  into `s.assetId IN :assets`. For ADMIN and SECCHAMPION that is `findAllIds()`: every
  asset ID in the database, loaded and bound on every page request. The same pattern is
  in `RUNS`, `FINDINGS` and `WEB_EXPOSURES`. Direct-run callers are ADMIN or VULN, so the
  heaviest client is the one hitting the global path.
- There is no single-subject or filtered lookup (`IntegrationReadService.subject(id)`
  exists but is only used for the bind response; there is no `GET` route).

### 2.3 Duplicated client infrastructure with drift (medium)

`integration_outbox.py` exists twice. The copies already differ (string vs integer
blocking key, `runId` vs `id` acknowledgement). Login, error mapping
(`http_<code>`, retryable 408/429/5xx, `Retry-After`) and URL validation are also written
twice. Neither client re-authenticates: an expired JWT or session becomes `http_401`,
which blocks the scanner until a human runs `retry --resume-blocked`.

### 2.4 Data the clients have but do not send (medium, data quality)

- `secman_source` publishes GitHub issues and stores their `html_url`
  (`tracking.py`), but never sends `issueUrl`. Responders in SecMan cannot follow a
  finding to its issue.
- `secman_source` sends no `url`. A GitHub blob link pinned to `commitSha` and line is
  derivable and passes the validator.
- `secman_source` sends `lineRange` `"-"` when a finding has no line, and `"12-12"` for a
  single line.
- `secman_web_check` hard-codes `"scannerVersion": "0.3.0"` in run metadata.

### 2.5 Overlapping ownership of source-code findings (medium)

`secman-web-check audit import` (used by the `/cloudflare-security-audit` skill) uploads
code-audit findings with `filePath`, `lineRange` and `commitSha` to a WEB_SECURITY scanner
matched by target URL. Source findings then live under two scanner sources, and the audit
upload bypasses the delivery queue (no retry, no acknowledgement check). Its `startedAt`
is "now", so re-importing the same file never replays.

### 2.6 Smaller items

- Page DTOs disagree: `IntegrationPage` uses `number`, `PqcObservationPage` uses `page`.
- No discovery of server limits or supported modes; clients hard-code 500 findings,
  500 components, 5 MiB and the four direct modes.
- One HTTP request and one transaction per target for direct runs. Not a problem at
  today's volumes; measure before changing (Phase 3).

## 3. Plan

Phases are ordered so that every step is independently shippable and backward
compatible. Backend changes are additive; clients feature-detect them and fall back.

### Phase 0: make the gate honest (no wire change)

| # | Repo | Change |
|---|---|---|
| 0.1 | secman | Add `source_extension_ref` (40-char SHA) and a `schmalle/secman_source` checkout + venv to `integration-contract.yml`. |
| 0.2 | secman | `check-integration-contract.sh` also runs the web direct conformance test and the source finding-key test; list the test files in one place. |
| 0.3 | web_check | Conformance tests run against `delivery.templates` / `direct_templates`; delete the unused builders in `secman.py` (or make them thin wrappers over the delivery path). See the web_check plan. |
| 0.4 | source | Fixture test compares finding keys and value types, not just top-level keys. |
| 0.5 | secman | `/integration-contract-test` skill text (both `.claude/skills/` and `.agents/skills/`, same commit, `check-skill-sync.sh`) lists `secman_source` and the new test names. |

Acceptance: a deliberate rename of a finding field in either client's **production**
builder fails `scripts/check-integration-contract.sh --run` and the CI workflow.

### Phase 1: cheap subject resolution (additive API)

| # | Repo | Change |
|---|---|---|
| 1.1 | secman | Route `GET /api/integrations/v1/subjects/{id}` to the existing `IntegrationReadService.subject` (stored-record scope, 404 outside scope). |
| 1.2 | secman | Optional filters on `GET /scanners/{id}/subjects`: `assetId`, `githubRepositoryId`, `host` (exact, lower-cased), `cloudAccountId`. Bound parameters only; `host` and `cloudAccountId` length-checked. |
| 1.3 | secman | Replace the `IN :assets` ID list with the shared `AssetAccessSql` predicate (or an `:unscoped` shortcut for ADMIN/SECCHAMPION, as `SCANNERS` already does) in `SUBJECTS`, `RUNS`, `FINDINGS`, `WEB_EXPOSURES`. Authorization stays in `AssetFilterService` semantics; add an integration test proving a scoped user still sees only scoped rows. |
| 1.4 | both clients | Memoize the subject listing per `synchronize()` call and per scanner; use 1.1/1.2 when available, fall back to the full listing on 404/400 from an older server. |

Acceptance: a 200-target web upload makes at most one subject request per scanner per
synchronize (or one filtered request per target); an ADMIN subject page no longer loads
all asset IDs. Owner: backend first, clients after.

### Phase 2: one client contract, better evidence

| # | Repo | Change |
|---|---|---|
| 2.1 | secman | `GET /api/integrations/v1/capabilities` (authenticated, no data): contract version, limits (findings, components, attachments, bytes, page size), sources, direct modes. Pinned by a fixture `docs/contracts/integration-capabilities-v1.json`. |
| 2.2 | both clients | Read capabilities once per session; fail before upload when a limit or mode is unsupported. Fall back to today's constants on 404. |
| 2.3 | secman | Write `docs/contracts/delivery-queue-v1.md`: the queue semantics both clients must keep (persist before HTTP, immutable body, per-scanner blocking, retryable codes, acknowledgement validation, capacity bounds). Each client keeps its own stdlib copy (independent repos, `secman_source` has zero runtime dependencies) and adds a parity test against the spec. |
| 2.4 | both clients | Re-authenticate once per sender run on 401 when username/password are configured and resend the same persisted body; a static `SECMAN_TOKEN` still blocks. Never log or queue the credential. |
| 2.5 | source | Send `issueUrl`, a commit-pinned blob `url`, and a correct `lineRange` (`"12"` or `"12-18"`, omitted when unknown). Links are built only from trusted inputs (operator-selected GitHub host, hex commit, no `..`/absolute paths, issue URL matching the scanned repository), never from report text alone. |
| 2.6 | web_check | `scannerVersion` from package metadata. |
| 2.7 | secman | Align page DTOs: add `page` to `IntegrationPage` beside `number` (keep `number` for existing clients). |

### Phase 3: decisions required before implementation

These change trust or ownership boundaries and need the owner's decision. Recommended
option first.

1. **Source-code findings belong to `SOURCE_CODE`.** Recommended: `audit import` moves to
   `secman_source` (`secman-integrations audit-import`), uploads to a `SOURCE_CODE`
   scanner through the queue, and `secman_web_check audit import` becomes a deprecated
   alias for one release. Alternative: keep it in web_check but require a `SOURCE_CODE`
   scanner and route it through the outbox. Either way, update the
   `/cloudflare-security-audit` skill in both trees.
2. **Scanner-scoped REST credentials.** Unattended scanners use a human-style JWT or
   password today. Recommended: per-scanner integration API keys (BCrypt-hashed like MCP
   keys, `INTEGRATIONS_WRITE` only, bound to one scanner or to direct-run modes, revocable
   in Scanner settings). Needs `/security-review`; A02/A07 apply.
3. **`SOURCE_CODE` direct mode** for GitHub repositories already in SecMan's GitHub
   inventory (identity = GitHub instance + numeric repository ID, no asset auto-creation,
   `completeCoverage` forced false). Removes manual scanner/subject IDs for the common case.
4. **Batch submission** (`POST /direct-runs/batch`, at most 25 runs, one transaction per
   run, per-item acknowledgement). Only if measurement after Phase 1 shows per-request
   overhead dominates.

## 4. Rollout order

1. Phase 0 in all three repos (independent; no deployment).
2. Backend Phase 1 + 2.1/2.7, deployed before any client that uses them.
3. Client Phase 1.4/2.2/2.4–2.6, each with fallback to the old server behavior.
4. Phase 3 items one at a time after a decision, each with its own plan and security review.

Per CLAUDE.md principle 5b, every backend change above ships with the matching client
changes and a `/finalizer` extension-contract pass. Extension commits are path-scoped in
the extension repos and are not pushed from the SecMan workflow.

## 5. Verification per phase

- SecMan: focused tests through `./scripts/runbackendtests.sh` (`*Integration*` read,
  validator, writer and direct-run tests, plus a new scoped-subject test), then
  `./scripts/owasp-check.sh`. `/finalizer` owns the full build and E2E gates.
- Clients: `.venv/bin/python -m pytest` in each repo, plus
  `scripts/check-integration-contract.sh --run` from SecMan.
- OWASP focus: A01 (subject filters and the replacement of the ID list must not widen
  scope), A03 (new filters bound), A04 (limits stay server-enforced; capabilities are
  informative only), A07 (re-auth and API keys), A09 (actor + target + outcome on new
  denials).

## 6. Implementation status (2026-12-11)

Implemented on `claude/practical-mayer-ybpyxn` in all three repositories.

| Step | Status | Notes |
|---|---|---|
| 0.1, 0.2 | done | Workflow checks out `secman_source` (`source_extension_ref`); the gate runs the web conformance and direct tests. |
| 0.3 | done | `secman_web_check` conformance tests target `delivery.templates` / `direct_templates`; the unused builders were deleted and their assertions ported. |
| 0.4 | done | Source fixture test checks finding keys and value types. |
| 0.5 | done | `/integration-contract-test` updated in both skill trees. |
| 1.1 | done | `GET /subjects/{id}`. |
| 1.2 | **cut** | Subject filters (`assetId`, `host`, `cloudAccountId`). With the per-run cache the N+1 is gone; a server filter on `host` would also have to reproduce the client's URI/name matching exactly. Revisit only if measurements show large listings still hurt. |
| 1.3 | done for subjects and runs | `ADMIN`/`SECCHAMPION` use an `unscoped` predicate. Findings and web-exposure reads are current-only and keep their scope calls. |
| 1.4 | done | Both clients cache one listing per scanner and run; `secman_source` uses `GET /subjects/{id}` with a cached-listing fallback. |
| 2.1, 2.2 | done | `GET /capabilities` from the validator constants; clients check limits (and source / direct mode) before sending and ignore a 404. The planned `integration-capabilities-v1.json` fixture was not added; the integration test pins the values. |
| 2.3 | **deferred** | Queue spec and parity tests; the two queue copies still differ as before. |
| 2.4 | done | One re-login per client, same persisted body and run key. |
| 2.5 | done | `lineRange`, commit-pinned `url`, `issueUrl` (only for the scanned repository; dropped when the report's repository is not the subject's; run key recomputed). |
| 2.6 | done | `scannerVersion` from package metadata. |
| 2.7 | done | `page` next to `number`. |

Verification and open gates are recorded in the pull request descriptions. Backend
tests that need MariaDB were written but not run in this environment; `/finalizer`
owns them.
