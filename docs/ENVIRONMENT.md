# Environment Variables

Resolution order (Micronaut): system properties → env vars → `application.yml` → defaults. CLI: same plus `~/.secman/{credentials.conf,crowdstrike.yaml}`.

## Backend

### Database (required)
| Var | Default | Notes |
|---|---|---|
| `DB_CONNECT` | `jdbc:mariadb://localhost:3306/secman` | full JDBC URL |
| `DB_USERNAME` | `secman` | |
| `DB_PASSWORD` | `CHANGEME` | replace in production |

### Auth & crypto (required in production)
| Var | Default | Notes |
|---|---|---|
| `JWT_SECRET` | dev default | ≥256 bits. `openssl rand -base64 32` |
| `SECMAN_ENCRYPTION_PASSWORD` | dev default | for sensitive fields (OAuth secrets, API keys). `openssl rand -hex 32`. **Never rotate**: orphans encrypted data. |
| `SECMAN_ENCRYPTION_SALT` | dev default | exactly 16 hex chars. `openssl rand -hex 8`. Same warning. |
| `SECMAN_AUTH_COOKIE_SECURE` | `true` | set `false` only for local HTTP dev |
| `SECMAN_ONBOARDING_TRUSTED_PROXY_CIDRS` | `127.0.0.1/32,::1/128` | Comma-separated CIDRs of proxies whose `X-Forwarded-For` is believed; the only setting that makes that header trusted. Used for onboarding questionnaire and login rate limiting (5 failures per account and address, 30 per address, per 15 minutes). Behind an AWS ALB (`docker/aws`: ALB -> nginx -> backend) it MUST include the ALB/VPC subnet. Otherwise every client resolves to the ALB's address and shares one login budget, so 30 failures from anyone block password login for everyone for 15 minutes. The yml default is backtick-quoted because Micronaut splits placeholder defaults on `:`. |

### URLs
| Var | Default | Notes |
|---|---|---|
| `SECMAN_BACKEND_URL` | `http://localhost:8080` | used for CORS + email links + OAuth callbacks |
| `FRONTEND_URL` | `http://localhost:4321` | same |

### SMTP
| Var | Default |
|---|---|
| `SMTP_HOST` | `smtp.example.com` |
| `SMTP_PORT` | `587` |
| `SMTP_USERNAME`, `SMTP_PASSWORD` | placeholders |
| `SMTP_FROM_ADDRESS` | `noreply@secman.example.com` |
| `SMTP_FROM_NAME` | `Security Management System` |
| `SMTP_ENABLE_TLS` | `true` |

Gmail requires an [App Password](https://support.google.com/accounts/answer/185833), not the account password.

### OAuth retry (race tolerance for fast Microsoft SSO)
| Var | Default |
|---|---|
| `OAUTH_STATE_RETRY_MAX_ATTEMPTS` | `5` |
| `OAUTH_STATE_RETRY_INITIAL_DELAY` | `100` (ms) |
| `OAUTH_STATE_RETRY_MAX_DELAY` | `500` (ms) |
| `OAUTH_STATE_RETRY_BACKOFF_MULTIPLIER` | `1.5` |
| `OAUTH_TOKEN_EXCHANGE_MAX_RETRIES` | `2` (retries on 5xx + timeouts; never on 4xx) |
| `OAUTH_TOKEN_EXCHANGE_RETRY_DELAY` | `500` (ms) |

State retry default sequence: 100 → 150 → 225 → 337 → 500 ms. Increase max-attempts/delay if "login session not found" appears under DB replication lag.

### Memory optimization (Feature 073)
| Var | Default | Notes |
|---|---|---|
| `MEMORY_LAZY_LOADING` | `true` | LAZY fetch on entity relationships |
| `MEMORY_BATCH_SIZE` | `1000` | range 100–10000 (cleanup + streaming) |
| `MEMORY_STREAMING_EXPORTS` | `true` | streams large exports |

Monitor: `GET /memory` (used/max/free/total MB). Set to `false` to roll back.

### Materialized view refresh debounce
The refresh chain (outdated-asset view + statistics cache + heatmap + AWS KPI) is expensive and
is triggered once per CrowdStrike import sub-batch. These two gates stop it running repeatedly
mid-import. The manual admin "Refresh Now" endpoint bypasses both.

| Var | Default | Effect |
|---|---|---|
| `MATERIALIZED_VIEW_REFRESH_MIN_INTERVAL_SECONDS` | `60` | Minimum gap between one refresh cycle completing and the next starting. |
| `MATERIALIZED_VIEW_REFRESH_QUIET_PERIOD_SECONDS` | `120` | A deferred refresh waits until this long has passed with **no** new request, so a whole import coalesces into one refresh. Raise if imports still overlap a refresh; lower for fresher dashboards sooner after an import. |

### Chat notifications (Slack, Telegram)
Per-user, per-channel subscriptions to reportable events (currently: CrowdStrike import run
completed, AWS account import completed). All credentials — the workspace bot tokens, each
user's Slack webhook URL and each user's Telegram chat ID / personal bot token — live in the
database, encrypted; **none of them are environment variables**. These settings only cover
transport endpoints and timing.

| Var | Default | Effect |
|---|---|---|
| `SECMAN_SLACK_WEBHOOK_URL_PREFIX` | `https://hooks.slack.com/` | Required prefix (and host) for a user-supplied Slack incoming webhook. This is the **SSRF boundary** — the backend performs the outbound request against a value a non-admin user typed, so only point this at a deliberately chosen Slack-compatible relay. |
| `SECMAN_SLACK_API_BASE_URL` | `https://slack.com/api` | Base URL for `chat.postMessage` (workspace-bot delivery). |
| `SECMAN_SLACK_TIMEOUT_SECONDS` | `10` | Connect/read timeout for Slack calls. |
| `SECMAN_TELEGRAM_API_BASE_URL` | `https://api.telegram.org` | Base URL for `sendMessage`. Fixed configuration, never user input. |
| `SECMAN_TELEGRAM_TIMEOUT_SECONDS` | `10` | Connect/read timeout for Telegram calls. |
| `SECMAN_CHAT_CROWDSTRIKE_QUIET_PERIOD_SECONDS` | `180` | A CrowdStrike import run counts as finished after this long with no import activity. A full CLI import arrives as ~94 sub-batch requests across 3 concurrent workers with no well-defined last batch, so exactly one "report completed" message is sent once the run goes quiet. Raise if one run is reported as several; lower for a faster message after an import. |

### Vulnerability dating
| Var | Default | Effect |
|---|---|---|
| `VULN_REQUIRE_PATCH_PUBLICATION_DATE` | `false` | only import vulns with patch-publication date. A filter, not the SLA anchor: the CrowdStrike anchor is first detection on the host, see docs/CROWDSTRIKE_IMPORT.md §SLA anchor. `VULN_USE_PATCH_PUBLICATION_DATE` was removed on 2026-11-13 and is ignored. |

### End-of-life catalogue (see `docs/EOL.md`)
Source of the EOL lifecycle data. Operator configuration only — no request value ever reaches this URL.

`SECMAN_EOL_BASE_URL` and `SECMAN_EOL_ALLOWED_HOSTS` are a **pair**: changing the base URL without adding the new host to the allowlist fails closed by design (§A10). That is the SSRF guard working, not a misconfiguration to relax. Point both at an internal mirror for a restricted network.

| Var | Default | Effect |
|---|---|---|
| `SECMAN_EOL_BASE_URL` | `https://endoflife.date` | upstream catalogue; https only, default port only, no credentials |
| `SECMAN_EOL_ALLOWED_HOSTS` | `endoflife.date` | comma-separated host allowlist checked on every request; resolved addresses that are loopback/link-local/RFC-1918/metadata are rejected regardless |
| `SECMAN_EOL_HORIZON_MONTHS` | `12` | how far ahead counts as "approaching EOL"; also the default look-ahead of `send-eol-notifications`, so lowering it shrinks what that mail can report |
| `SECMAN_EOL_TIMEOUT_SECONDS` | `20` | connect + request timeout per upstream call |
| `SECMAN_EOL_MAX_RESPONSE_BYTES` | `8388608` | response size cap |
| `SECMAN_EOL_MAX_PRODUCTS` | `2000` | bound on the upstream-controlled product index, so one admin action cannot become an unbounded crawl |
| `SECMAN_EOL_SCAN_PAGE_SIZE` | `500` | page size for the inventory sweep (coerced to 50..5000) |

### GitHub App API hosts (see `docs/GITHUB_REPOS.md`)
Operator allowlist for the REST API host of a GitHub App configuration (A10). The API base URL must be `https`, default port, no credentials, and its host must be listed; the check runs on create/update, on **Test connection** and before every import and owner discovery.

| Var | Default | Effect |
|---|---|---|
| `SECMAN_GITHUB_ALLOWED_API_HOSTS` | `api.github.com` | comma-separated exact hosts; add `api.<tenant>.ghe.com` for a GHE.com tenant and the appliance host for GHES (`https://<host>/api/v3`); resolved addresses must be public unless the host is also in the next variable |
| `SECMAN_GITHUB_PRIVATE_API_HOSTS` | *(empty)* | subset of the allowlist that may resolve to private or loopback addresses (GHES on an internal network); link-local (cloud metadata), unspecified and multicast addresses stay refused |
| `SECMAN_GITHUB_IMPORT_STATUS_REFRESH_DAYS` | `7` | `secman.github.import.status-refresh-days`: with the Administration permission the importer checks whether Dependabot alerts are on for repos missing from an organisation alert stream, at most this often per repo |

| `SECMAN_GITHUB_IMPORT_ENABLED` | `false` | `secman.github.import.enabled`: turns on the scheduled import of all enabled connections. Manual triggers (UI, CLI, MCP) work regardless |
| `SECMAN_GITHUB_IMPORT_CRON` | `0 40 5 * * ?` | `secman.github.import.cron`: Quartz-style cron of the scheduled import (server time, daily 05:40) |
| `SECMAN_GITHUB_IMPORT_RATE_LIMIT_RESERVE` | `500` | `secman.github.import.rate-limit-reserve`: stop reading an installation when GitHub reports fewer calls than this left; the run ends `PARTIAL` with `rate_limited` |
| `SECMAN_GITHUB_IMPORT_LEASE_TTL` | `2h` | `secman.github.import.lease-ttl`: how long a crashed instance keeps the import lease before another may take it; the running import renews it |
| `SECMAN_GITHUB_WEBHOOKS_ENABLED` | `false` | `secman.github.webhooks.enabled`: switches on the public `POST /api/public/github/webhooks/{connectionId}` endpoint (HMAC-verified) and the queue worker; off, the endpoint answers 404. The secret lives on each connection, not here |
| `SECMAN_GITHUB_WEBHOOKS_MAX_BODY_BYTES` | `1048576` | `secman.github.webhooks.max-body-bytes`: larger bodies are refused with 413 before verification (bounded 1 KiB to 8 MiB). Further keys without an env name: `max-queued` (1000), `drain-batch` (50), `drain-interval` (10s), `retention-days` (7) |
| `SECMAN_GITHUB_OWNER_DISCOVERY_ENABLED` | `false` | `secman.github.owner-discovery.enabled`: run the owner discovery after every import (needs `owner_discovery_enabled` on the connection). On-demand runs (UI, CLI, MCP) work regardless |
| `SECMAN_GITHUB_OWNER_PROPERTIES` | `owner-email,security-contact` | `secman.github.owner-discovery.custom-property-names`: organisation custom properties that hold the owner address(es), first valid one wins (optional: nothing breaks when they do not exist) |
| `SECMAN_GITHUB_TRUSTED_EMAIL_DOMAINS` | *(empty = any)* | `secman.github.owner-discovery.trusted-email-domains`: identity e-mails (GitHub sign-in, SCIM, signed commits, manual and CSV) must be in these exact domains; other addresses are ignored (manual entries rejected) |
| `SECMAN_GITHUB_NOTIFY_ALLOWED_DOMAINS` | *(empty = no ceiling)* | `secman.github.notify.allowed-recipient-domains`: optional server ceiling for manual GitHub notifications (digest, non-decrease, new-critical, oversight and `--retry-failed`); exact domains, subdomains are not implied; intersected with the per-call `--allowed-domains` / `allowedDomains` |
| *(application.yml only)* | | `secman.github.notify.min-severity` (`HIGH`: default digest severity), `non-decrease-days` (30), `escalate-after-days` (60: repositories not improving that long go to the oversight mail), `max-repos-per-mail` (100: lines per oversight section, the rest is summarised). There is no notification schedule |
| *(application.yml only)* | | `secman.github.owner-discovery.commit-lookback-days` (180), `max-commit-pages` (3, 100 commits each), `bot-logins` (`dependabot,renovate,github-actions`), `refresh-days` (7), `retention-days` (180: suggestions not seen that long are deleted), `max-codeowners-bytes` (131072). The API budget guard is `secman.github.import.rate-limit-reserve` |

The host check applies to **every** enabled connection (several GitHub instances can be imported side by side); each connection's host must be on the list.

### CrowdStrike stale-asset cleanup

Set `CROWDSTRIKE_CLEANUP_AFTER_IMPORT=true` on the backend to enable cleanup after an ADMIN runs a complete streaming `query servers --save` import (including `scripts/import.sh`). Deploy the matching CLI and backend. The switch defaults to false and operates independently of the 02:30 job. Look in the cleanup history on `/admin/falcon-config` for `import:<run ID>:<device type>`, candidate and deletion counts, and any abort reason.

Post-import cleanup uses a fixed 30-day UTC sensor-contact cutoff and the existing `CROWDSTRIKE_CLEANUP_MAX_DELETE_PERCENT` brake. It checks the complete Falcon device-type inventory before the recent-contact filter used for fetching findings. An asset must have a unique matching Falcon enrollment and both its stored and freshly queried contact must be strictly older than the cutoff. Missing devices, unknown contact, manual or scan-owned assets, and ambiguous bindings are retained. Single-host queries, individual batch uploads, failed runs, reconcile previews and imports without complete inventory evidence cannot trigger deletion. The cleanup shares the import and scheduler lease. Its results are recorded asynchronously.

Daily scheduled job (02:30 server TZ) that deletes assets whose `crowdStrikeLastImportedAt` is older than `STALE_DAYS`. Every trigger below is recorded in `crowdstrike_cleanup_run`, distinguished by `triggered_by`.

**Triggering it by hand.** Two different things are on offer — pick by whether you want the *nightly policy* or an *ad-hoc threshold*:

| Trigger | Threshold | Safety brake | `triggered_by` |
|---|---|---|---|
| The 02:30 scheduler | `STALE_DAYS` | **applied** | `scheduler` |
| `POST /api/crowdstrike/cleanup/run-now` (ADMIN) — "Run scheduled cleanup now" on `/admin/falcon-config` | `STALE_DAYS` | **applied** | `manual:<username>` |
| `POST /api/assets/delete-not-seen-by-crowdstrike` (ADMIN) — the ad-hoc form on the same panel | request `days` | ignored | `<username>` |
| CLI `secman delete-asset-not-seen <days> [--dry-run]` | argument | ignored | `<username>` |
| MCP `delete_asset_not_seen` (ADMIN, delegated) | argument | ignored | delegated email |

`run-now` replays the nightly job exactly — same threshold, same `INCLUDE_LEGACY` default, brake included — so use it to pull tonight's run forward or to confirm what it will do. It returns `409` when `CROWDSTRIKE_CLEANUP_ENABLED=false`. A tripped brake is **not** an error: the response is `200` with status `ABORTED_SAFETY_BRAKE` and nothing is deleted. The other four take an ad-hoc threshold and deliberately run brake-free, so they can delete more than the scheduler ever would — dry-run first.

| Var | Default | Effect |
|---|---|---|
| `CROWDSTRIKE_CLEANUP_ENABLED` | `false` | opt-in master switch for the scheduled job |
| `CROWDSTRIKE_CLEANUP_STALE_DAYS` | `30` | delete CrowdStrike-tracked assets last imported > N days ago |
| `CROWDSTRIKE_CLEANUP_MAX_DELETE_PERCENT` | `10` | abort the scheduled run if candidates exceed this % of CrowdStrike-tracked assets; set `100` to disable the brake |
| `CROWDSTRIKE_CLEANUP_INCLUDE_LEGACY` | `false` | also delete legacy CrowdStrike-imported assets where `crowdStrikeLastImportedAt IS NULL` (Feature 087, "rule B"). Four-part fence: `owner='CrowdStrike Import'` AND no import timestamp AND no `manualCreator` AND no `scanUploader` AND `COALESCE(lastSeen, updatedAt, createdAt) < cutoff`. Gates BOTH the scheduled job AND the configured default of the manual-run override (which can override per-run via the `includeLegacy` request field). Manually-created and scan-uploaded assets are protected. |

Notifications: ADMIN users receive an email whenever a run deletes ≥1 asset, hits errors, or trips the safety brake. "Boring" runs (0 deletions, 0 errors) are silent.

Rule A is **agent-seen aware**: an asset whose `crowdStrikeAgentSeenAt` is within the window is never a candidate, even when `crowdStrikeLastImportedAt` is stale — that column is only stamped for hosts with findings, so a fully-patched host with a live Falcon sensor would otherwise age into the delete window. The brake also **fails closed**: an unverifiable tracked-asset count (0 while candidates exist) aborts the run as `ABORTED_SAFETY_BRAKE` instead of silently running unbraked.

### Inactive user cleanup
Nightly job (03:15) that warns, then deletes, accounts inactive for `USER_CLEANUP_INACTIVE_DAYS`. Opt-in and dry-run by default. Behaviour, reason codes and rollout: `docs/USER_CLEANUP.md`.

| Var | Default | Effect |
|---|---|---|
| `USER_CLEANUP_ENABLED` | `false` | master switch for the nightly job and `POST /api/user-cleanup/run-now` |
| `USER_CLEANUP_DRY_RUN` | `true` | report only: no mail, no deletion, only the run record |
| `USER_CLEANUP_INACTIVE_DAYS` | `365` | days without login (or since creation) before deletion |
| `USER_CLEANUP_WARNING_DAYS` | `30` | warning lead time; deletion needs a warning at least this old. Must be `> 0` and `< INACTIVE_DAYS` |
| `USER_CLEANUP_MAX_DELETE_PERCENT` | `10` | safety brake: no deletions at all when more than this % of all users would go |
| `USER_CLEANUP_MAX_USERS_PER_RUN` | `500` | cap on warnings and on deletions per run |

### CrowdStrike reconcile sweep (post-import stale-row cleanup)

The CLI's `query servers --save` ends with `POST /api/crowdstrike/servers/reconcile-stale`, which deletes CrowdStrike-sourced vulnerability **rows** (never assets) that this run's queried hosts did not refresh. Every sweep is recorded in `crowdstrike_reconcile_job` with its scope statistics (`queried_host_count`, `resolved_asset_count`, `excluded_failed_host_count`, `stale_candidates`, `refreshed`, `dry_run`).

Safety measures (2026-08-21 incident: a timezone-skewed cutoff's fallback deleted 727,637 rows the run had just imported):
- **Cutoff translation**: new CLIs send `clientNow`; the backend measures the clock offset and translates the cutoff into its own clock. Without `clientNow`, a future cutoff **aborts** the sweep (delete nothing) instead of guessing a fallback.
- **Failure-aware scope**: hosts whose Falcon fetch failed/truncated or whose backend persist failed are excluded from the sweep's scope — their un-refreshed rows are not "stale", they were simply never fetched. A failed name excludes a host only when it names the same machine: equal ignoring case, or one side is a bare short name. Two different FQDNs sharing a short label (`web01.a.example`, `web01.b.example`) no longer shield each other (2026-11-13).
- **Percentage brake** (below) plus the existing zero-refresh and empty-scope brakes; the percentage brake fails closed on count errors.
- **Dry run**: `secman query servers --save --reconcile-dry-run` reports what the sweep would delete without deleting.

| Var | Default | Effect |
|---|---|---|
| `CROWDSTRIKE_RECONCILE_MAX_DELETE_PERCENT` | `20` | abort the sweep when stale candidates exceed this % of ALL in-scope rows (source + swept severities + resolved assets); set `100` to disable |

### AI-assisted risk assessment answers (Feature 088)
Opt-in. Lets ADMIN/SECCHAMPION users trigger an LLM (OpenRouter, web search enabled via the `:online` model suffix) to pre-fill compliance answers as draft `Response` rows. Each answer carries a confidence score and citations; the human reviews and edits before submitting.

| Var | Default | Effect |
|---|---|---|
| `AI_RISK_ASSESSMENT_ENABLED` | `false` | Master feature flag. When `false`, all `/api/risk-assessments/{id}/ai-suggestions/*` endpoints return 403 and the UI button is hidden. |
| `AI_RISK_ASSESSMENT_MODEL` | `anthropic/claude-sonnet-4.6:online` | OpenRouter model id. The `:online` suffix enables built-in web search; citations come back as `message.annotations[].url_citation`. |
| `AI_RISK_ASSESSMENT_MAX_COST` | `5.0` | Per-job hard cap in USD. Pre-flight rejects runs whose projected cost exceeds this; mid-flight aborts when actual usage crosses it. Partial successes are retained. |
| `AI_RISK_ASSESSMENT_MAX_JOBS` | `2` | Global concurrent-job limit. Prevents thundering-herd spend if multiple SECCHAMPIONs trigger whole-assessment runs at once. |
| `OPENROUTER_API_KEY` | unset | OpenRouter API key. Resolve via `pass-cli` per repo convention. Without it the feature stays disabled regardless of the flag. |

What is sent to OpenRouter (audit guarantee, NFR-4 in spec):
- Requirement text + norm/chapter.
- Asset basis: name, type, groups, cloudAccountId, osVersion. Nothing else.
- Demand basis: description only.
- Up to three already-answered sibling requirements as few-shot.

What is NEVER sent: owner emails, IP addresses, internal hostnames, full asset descriptions. Verified by a unit test on the prompt builder.

### Profile pictures
Uploads are validated and **re-encoded** (decode → centre-crop → scale → re-encode), never stored
as sent. That round trip is what removes polyglot payloads and EXIF metadata, so lowering these
limits weakens nothing but raising `max-source-*` raises the memory a single request can demand.

| Var | Default | Effect |
|---|---|---|
| `SECMAN_PROFILE_PICTURE_MAX_UPLOAD_BYTES` | `2097152` (2 MB) | hard cap on the uploaded bytes. Independent of `micronaut.server.multipart.max-file-size`, which stays at 100 MB for the XLSX/vulnerability importers. |
| `SECMAN_PROFILE_PICTURE_MAX_SOURCE_DIMENSION` | `10000` | max pixels per edge, read from the image header **before** any raster is allocated (decompression-bomb guard). |
| `SECMAN_PROFILE_PICTURE_MAX_SOURCE_PIXELS` | `40000000` | max total pixels, same header-only guard. A 2 MB PNG can otherwise decode to a multi-GB `BufferedImage`. |
| `SECMAN_PROFILE_PICTURE_TARGET_EDGE` | `256` | edge length of the stored square thumbnail. Sources smaller than this are not upscaled. |

### Requirement export templates
An uploaded company Word template is an untrusted ZIP that Apache POI will parse, so the three caps
below are decompression-bomb guards checked **before** any parse — not tuning knobs. See
`docs/REQUIREMENT_EXPORT_TEMPLATES.md`.

| Var | Default | Effect |
|---|---|---|
| `SECMAN_REQUIREMENT_TEMPLATE_MAX_UPLOAD_BYTES` | `5242880` (5 MiB) | hard cap on the uploaded `.docx`. Well below `micronaut.server.multipart.max-file-size`, which stays at 100 MB for the XLSX importers. |
| `SECMAN_REQUIREMENT_TEMPLATE_MAX_UNCOMPRESSED_BYTES` | `20971520` (20 MiB) | max inflated size across all ZIP entries, accumulated while streaming so a bomb is never fully expanded. |
| `SECMAN_REQUIREMENT_TEMPLATE_MAX_ZIP_ENTRIES` | `512` | max entries in the package (zip-bomb / entry-flood guard). |
| `SECMAN_REQUIREMENT_TEMPLATE_SEED_EXAMPLE` | `true` | install the shipped example template on first start, so a fresh installation exports in a company design. Only ever seeds into a **completely empty** table, so retiring the example does not resurrect it. |

### ISMS workspace (see `docs/ISMS.md`)

| Var | Default | Effect |
|---|---|---|
| `SECMAN_ISMS_MAX_DOCUMENT_BYTES` | `20971520` (20 MiB) | hard cap on one uploaded ISMS document version, checked against the declared size before the body is read and again on the bytes. |
| `SECMAN_ISMS_OVERDUE_CRON` | `0 40 6 * * *` | when the daily overdue check runs (documents past their review date, open corrective actions and risk treatments past their due date). It publishes the `ISMS_ITEMS_OVERDUE` chat event only when something is overdue. |
| `SECMAN_ISMS_AUDIT_PACKAGE_MAX_BYTES` | `1073741824` (1 GiB) | the auditor export ZIP is refused with 400 before streaming when its files would exceed this. |
| `SECMAN_ISMS_AI_ENABLED` | `false` | turns on AI document generation and review. Also needs `OPENROUTER_API_KEY`. Off by default because document content is sent to OpenRouter. |
| `SECMAN_ISMS_AI_MODEL` | `anthropic/claude-sonnet-4.6` | OpenRouter model id used for generation and review. |
| `SECMAN_ISMS_AI_TIMEOUT_SECONDS` | `180` | per-request timeout of one OpenRouter call. |
| `SECMAN_ISMS_AI_MAX_INPUT_CHARS` | `150000` | document text sent for a review is truncated to this many characters. |
| `SECMAN_ISMS_AI_ALLOW_CONFIDENTIAL` | `false` | when `false`, documents classified `CONFIDENTIAL` or `RESTRICTED` are never sent to OpenRouter. |

### Source-scan privacy notifications (see `docs/INTEGRATION_RESULTS.md`)

| Var | Default | Effect |
|---|---|---|
| `SECMAN_PRIVACY_NOTIFICATION_ALLOWED_DOMAINS` | empty (off) | comma-separated exact mail domains, such as `example.com,privacy.example.org`, that `POST /api/integrations/v1/privacy-notifications` may mail. The privacy contact comes from the source checker's command line and need not be a SecMan user, so this list keeps the endpoint from becoming a mail relay. Subdomains are not included automatically. Empty: the endpoint answers 403. |

### Debug & logging
| Var | Default | Effect |
|---|---|---|
| `SECMAN_DEBUG` | `false` | logs all `/mcp/**` and `/api/**` headers + decoded JWT claims (signature never logged). **Production OFF** — header logs may contain secrets. |
| `SECMAN_LOGGING` | unset | `NO` (silent except security audit), `ALL` (TRACE/DEBUG), `ERROR`, or unset (INFO app / WARN frameworks). Security audit log (`logs/security-audit.log`) is always active per NFR-002. |
| `LOG_LEVEL_SECMAN` | `INFO` | level for the `com.secman` logger. `DEBUG` costs real allocation on the CrowdStrike import path (every per-server/per-batch debug line is formatted whether or not anyone reads it) — raise for triage, then put it back. `scripts/startbackenddev.sh` exports `DEBUG`. |
| `LOG_LEVEL_SECURITY` | `INFO` | level for `io.micronaut.security`. `DEBUG` logs authentication internals; leave at `INFO` in production. `scripts/startbackenddev.sh` exports `DEBUG`. |

### JVM heap & out-of-memory behaviour
Not read by the application — passed to the JVM via `JAVA_OPTS` (containers) or
`applicationDefaultJvmArgs` (`gradle run`).

| Context | Setting | Notes |
|---|---|---|
| `docker/aws` (all-in-one) | `-XX:MaxRAMPercentage=45.0` | Three processes share the cgroup limit. See [Memory sizing](DOCKER_AWS.md#memory-sizing). Override the limit with `SECMAN_MEM_LIMIT` under compose. |
| `docker/backend` (backend only) | `-XX:MaxRAMPercentage=75.0` | JVM is the only process in the image. |
| systemd | `-Xmx2g` | See `INSTALL.md` / `docs/DEPLOYMENT.md`. |
| `gradle run` (dev) | `-Xmx1g` | Deliberately bounded so unbounded-query regressions reproduce locally instead of only in production. Override per-run: `./gradlew :backendng:run -PsecmanDevHeap=4g`. |

All four also set `-XX:+HeapDumpOnOutOfMemoryError` and `-XX:+ExitOnOutOfMemoryError`: a JVM
that has thrown `OutOfMemoryError` is in an undefined state, so it dumps and exits and the
supervisor (ECS / compose `restart:` / systemd `Restart=on-failure`) starts a clean one.

Sample debug output:
```
DEBUG c.s.filter.McpDebugHeaderFilter - Debug headers [POST /mcp]:
  Content-Type: application/json
  X-MCP-API-Key: sk-...
  X-MCP-User-Email: user@example.com
DEBUG c.s.filter.McpDebugHeaderFilter - JWT claims [GET /api/assets]:
  {"sub":"admin","roles":["ADMIN"],"iss":"secman-backend-ng","exp":1711756800}
```

## Frontend

| Var | Default | Notes |
|---|---|---|
| `PUBLIC_API_URL` | auto | dev (`localhost`): `http://localhost:8080`; prod: empty (relative URLs through nginx) |

## CLI

CrowdStrike credentials for the Kotlin CLI. The shared Kotlin OAuth and device clients are bound to `https://api.crowdstrike.com`. The config loader accepts `CROWDSTRIKE_BASE_URL`, but those clients do not use it to select a region.
| Var | Notes |
|---|---|
| `FALCON_CLIENT_ID` | alias for `CROWDSTRIKE_CLIENT_ID` |
| `FALCON_CLIENT_SECRET` | alias for `CROWDSTRIKE_CLIENT_SECRET` |



Backend auth (for `--save`):
| Var | Notes |
|---|---|
| `SECMAN_ADMIN_NAME`, `SECMAN_ADMIN_PASS` | required for `--save` and `manage-user-mappings list --send-email` |
| `SECMAN_BACKEND_URL` | default `http://localhost:8080` |
| `SECMAN_INSECURE` | accept self-signed TLS (CLI/JS scanner) |
| `SECMAN_HOST` | shared host URL used by tests; resolved via `pass-cli` |

AWS S3 operations (`asset-match-clear`, `manage-user-mappings import-s3`, `list-bucket`):
| Var | Notes |
|---|---|
| `AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY` | standard SDK chain (or use `--aws-access-key-id` / `--aws-secret-access-key`) |
| `AWS_SESSION_TOKEN` | required when using ASIA-prefix temporary credentials |
| `AWS_REGION` | region for S3 operations (SDK chain fallback otherwise) |
| `AWS_ASSET_BUCKET_NAME` | S3 bucket name for the `asset-match-clear` snapshot JSON |
| `AWS_ASSET_BUCKET_KEY_NAME` | S3 object key for the `asset-match-clear` snapshot JSON |
| `AWS_ACCOUNT_BUCKET_NAME` | S3 bucket name for the `manage-user-mappings import-s3` mapping file (fallback when `--bucket` is omitted) |
| `AWS_ACCOUNT_BUCKET_KEY_NAME` | S3 object key for the `manage-user-mappings import-s3` mapping file (fallback when `--key` is omitted) |

`scripts/secman` and `scripts/secmancli` resolve the AWS credentials, region,
and asset snapshot bucket/key from `secmanpp.env` using Proton Pass. See
[Asset match-clear](CLI_ASSET_MATCH_CLEAR.md#environment-variables) for the
vault field mappings and preview command.

## adread (workgroup import and AWS asset synchronization)

`src/adread/read.py` — see [AD read/import](ADREAD.md) and
[AWS asset synchronization](WORKGROUP_ASSET_SYNC.md) for usage.

### Azure AD (AD read/import only; not needed for asset synchronization)
| Var | Description |
|---|---|
| `AZURE_TENANT_ID` | Azure AD tenant ID |
| `AZURE_CLIENT_ID` | Service principal client ID |
| `AZURE_CLIENT_SECRET` | Service principal secret |

### secman backend (required with `--import` or `sync-workgroup-assets`)
| Var | Default | Description |
|---|---|---|
| `SECMAN_BACKEND_URL` | — | Backend base URL; required and HTTPS-only for asset synchronization |
| `SECMAN_ADMIN_NAME` | — | secman ADMIN username |
| `SECMAN_ADMIN_PASS` | — | secman ADMIN password |

`LOG_LEVEL` (optional, default `INFO`) controls verbosity for this script as well.

`./scripts/sync-workgroup-assets.sh` resolves the three SecMan variables above
through Proton Pass, using `Test/SECMAN/SECMAN_BACKEND_BASE_URL`,
`Test/SECMAN/SECMAN_ADMIN_NAME`, and `Test/SECMAN/SECMAN_ADMIN_PASS` unless the
corresponding environment variables are supplied. It does not consume
`SECMAN_HOST`, AWS SDK credentials, or the Kotlin CLI's configuration files.
For a private backend CA, set `REQUESTS_CA_BUNDLE` to a trusted PEM bundle.
The production alternative `./scripts/sync-workgroup-assets-aws.sh` reads those
three fields from AWS Secrets Manager and requires an explicit
`SECMAN_AWS_SECRET_ID`. It honors `AWS_REGION` / `AWS_DEFAULT_REGION` and the AWS
CLI's existing identity. See [secret schema and commands](WORKGROUP_ASSET_SYNC.md#aws-secrets-manager-for-production).
The synchronization command rejects `--insecure` and a true `SECMAN_INSECURE`;
the Kotlin CLI TLS options described above do not apply to it.

## Templates

`/etc/secman/backend.env`:
```bash
DB_CONNECT=jdbc:mariadb://localhost:3306/secman
DB_USERNAME=secman
DB_PASSWORD=REPLACE
JWT_SECRET=REPLACE                               # openssl rand -base64 32
SECMAN_ENCRYPTION_PASSWORD=REPLACE               # openssl rand -hex 32
SECMAN_ENCRYPTION_SALT=REPLACE                   # openssl rand -hex 8
SMTP_HOST=smtp.gmail.com
SMTP_PORT=587
SMTP_USERNAME=noreply@example.com
SMTP_PASSWORD=REPLACE
SMTP_FROM_ADDRESS=noreply@example.com
SMTP_FROM_NAME=Security Management System
SMTP_ENABLE_TLS=true
SECMAN_BACKEND_URL=https://api.example.com
FRONTEND_URL=https://secman.example.com
SECMAN_AUTH_COOKIE_SECURE=true
# optional
# VULN_REQUIRE_PATCH_PUBLICATION_DATE=false
# SECMAN_DEBUG=false
# SECMAN_LOGGING=
# MEMORY_LAZY_LOADING=true
# MEMORY_BATCH_SIZE=1000
# MEMORY_STREAMING_EXPORTS=true
# OAUTH_STATE_RETRY_MAX_ATTEMPTS=5
# OAUTH_STATE_RETRY_INITIAL_DELAY=100
# OAUTH_STATE_RETRY_MAX_DELAY=500
# OAUTH_STATE_RETRY_BACKOFF_MULTIPLIER=1.5
# OAUTH_TOKEN_EXCHANGE_MAX_RETRIES=2
# OAUTH_TOKEN_EXCHANGE_RETRY_DELAY=500
# CROWDSTRIKE_CLEANUP_ENABLED=false
# CROWDSTRIKE_CLEANUP_STALE_DAYS=30
# CROWDSTRIKE_CLEANUP_MAX_DELETE_PERCENT=10
# CROWDSTRIKE_CLEANUP_INCLUDE_LEGACY=false
```

`/etc/secman/frontend.env`:
```bash
PUBLIC_API_URL=
NODE_ENV=production
HOST=127.0.0.1
PORT=4321
```

`~/.secman/credentials.conf`:
```bash
FALCON_CLIENT_ID=...
FALCON_CLIENT_SECRET=...
SECMAN_ADMIN_NAME=...
SECMAN_ADMIN_PASS=...
SECMAN_BACKEND_URL=https://api.example.com
```

`~/.secman/crowdstrike.yaml`:
```yaml
clientId: ...
clientSecret: ...
baseUrl: https://api.crowdstrike.com
```

## CYBERDEF account tickets

All optional; defaults shown. Details: [`CYBERDEF_TICKETS.md`](CYBERDEF_TICKETS.md).

| Variable | Default | Meaning |
|---|---|---|
| `CYBERDEF_SLA_CRITICAL_DAYS` / `_HIGH_` / `_MEDIUM_` / `_LOW_` / `_INFO_DAYS` | 2 / 7 / 30 / 90 / 0 | Default due window per severity; 0 = no deadline |
| `CYBERDEF_MAIL_INCLUDE_SUMMARY` | `false` | Include description and comments in ticket mail |
| `CYBERDEF_MAIL_NOTIFY_SUBMITTER` | `false` | Mail the submitter when owners change the status |
| `CYBERDEF_MAX_RECIPIENTS` | 50 | Recipient cap per ticket |
| `CYBERDEF_MAX_TICKETS_PER_HOUR` | 600 | Submissions per submitter per hour |
| `CYBERDEF_RECIPIENT_OVERRIDE_DOMAINS` | empty | Comma list of domains an explicit `recipients` list may mail; empty = only addresses known to SecMan |

## Mobile relay

Two processes, two sets of variables. secman pushes an admin-level status
snapshot **out** to a standalone relay in a DMZ; the relay serves it read-only
to mobile devices and can never reach back. Design and threat model:
[`RELAY.md`](RELAY.md).

### secman side (`SECMAN_RELAY_*`)

Everything is off until `SECMAN_RELAY_ENABLED=true` — that single switch is what
"forces secman to establish a connection to the external server". With it unset,
no outbound connection is ever attempted.

| Var | Default | Notes |
|---|---|---|
| `SECMAN_RELAY_ENABLED` | `false` | master switch |
| `SECMAN_RELAY_URL` | *(empty)* | e.g. `https://relay.example.com`, or the private ingest address. https required |
| `SECMAN_RELAY_TOKEN` | *(empty)* | bearer credential. **Secret** — `pass-cli` |
| `SECMAN_RELAY_HMAC_KEY` | *(empty)* | signs every request body. **Secret**, and must differ from the token: a leaked bearer token alone must not be enough to forge a snapshot |
| `SECMAN_RELAY_INSTANCE_ID` | `secman` | stable per deployment. The relay refuses a snapshot whose instance id differs from the one it is serving, so two environments cannot interleave onto one phone |
| `SECMAN_RELAY_PUBLISH_INTERVAL` | `60s` | measured end-to-start, so a slow relay stretches the interval rather than piling up pushes |
| `SECMAN_RELAY_TIMEOUT_SECONDS` | `10` | per outbound call |
| `SECMAN_RELAY_SECTIONS` | all six | `totals,kpis,exceptions,imports,top-products,top-servers`. **The data-minimisation control**: a section not listed is never assembled, so it cannot leak |
| `SECMAN_RELAY_ALLOW_PLAINTEXT_URL` | `false` | development only |

### Relay side (`RELAY_*`)

Full example: `src/relay/deploy/relay.env.example`. The relay **fails to boot**
on a missing, short (<32 chars) or well-known-placeholder secret — the same
posture as `JwtSigningValidator`.

**Listeners and TLS**

| Var | Default | Notes |
|---|---|---|
| `RELAY_LISTEN_ADDR` | `:8443` | the selectable public port |
| `RELAY_INGEST_LISTEN_ADDR` | *(empty)* | when set, ingest gets its own listener — bind it to a private interface. Recommended |
| `RELAY_TLS_MODE` | `acme` | `acme` \| `file` \| `off` |
| `RELAY_PLAINTEXT_ACK` | `false` | **required** for `off`. Makes ALB-terminated plaintext a deliberate choice, never an accident |
| `RELAY_ACME_DOMAINS` | *(empty)* | comma list. No wildcards — HTTP-01 cannot satisfy them |
| `RELAY_ACME_EMAIL` | *(empty)* | CA contact |
| `RELAY_ACME_ACCEPT_TOS` | `false` | must be true to request a certificate |
| `RELAY_ACME_DIRECTORY_URL` | Let's Encrypt production | point at staging while testing; production limits can lock you out for a week |
| `RELAY_ACME_HTTP01_ADDR` | `:80` | must be reachable from the internet during issuance |
| `RELAY_ACME_CACHE_DIR` | `$RELAY_STATE_DIR/acme` | account key and certificate, 0700 |
| `RELAY_TLS_CERT_FILE` / `RELAY_TLS_KEY_FILE` | *(empty)* | `file` mode; reloaded within a minute of changing |
| `RELAY_TRUSTED_PROXY_CIDRS` | *(empty)* | the **only** thing that makes `X-Forwarded-For` believed. Empty means always use the TCP peer |

**Credentials** (all secret, all ≥32 chars, all mutually distinct)

| Var | Notes |
|---|---|
| `RELAY_INGEST_TOKEN` | must match `SECMAN_RELAY_TOKEN` |
| `RELAY_INGEST_HMAC_KEY` | must match `SECMAN_RELAY_HMAC_KEY` |
| `RELAY_TOKEN_SIGNING_KEY` | signs the relay's own device access tokens |
| `RELAY_INGEST_MAX_CLOCK_SKEW` | default `5m`; also the replay-nonce window |
| `RELAY_INGEST_ALLOWED_CIDRS` | optional; checked against the TCP peer, never a header |

**Identity providers**

| Var | Default | Notes |
|---|---|---|
| `RELAY_APPLE_ENABLED` | `false` | |
| `RELAY_APPLE_AUDIENCES` | *(empty)* | the app's bundle id. A security control: an Apple ID token minted for another app is a *valid* token, and `aud` is what refuses it |
| `RELAY_GOOGLE_ENABLED` | `false` | |
| `RELAY_GOOGLE_AUDIENCES` | *(empty)* | the iOS OAuth client id |
| `RELAY_GITHUB_ENABLED` | `false` | |
| `RELAY_GITHUB_CLIENT_ID` | *(empty)* | |
| `RELAY_GITHUB_CLIENT_SECRET` | *(empty)* | **Secret.** Stays on the relay; never reaches a device |
| `RELAY_GITHUB_REDIRECT_URI` | *(empty)* | the relay's own callback, https |
| `RELAY_APP_CALLBACK_SCHEME` | `secman-relay` | must match the app's `CFBundleURLSchemes` |
| `RELAY_PRIVILEGED_ROLES` | `ADMIN` | roles that demand a strong provider |
| `RELAY_STRONG_PROVIDERS` | `apple,google` | providers accepted for those roles. Re-checked on **every** token issue, so a promotion invalidates a weakly-bound device |
| `RELAY_ENROLLMENT_CODES_ENABLED` | `true` | set false for federated-login-only |
| `RELAY_LOGIN_TIMEOUT` | `15s` | per outbound provider call |

The relay refuses to start if a privileged role is configured but none of the
strong providers is enabled — otherwise an admin could never sign in and the
failure would look like an app bug.

**Limits and state**

| Var | Default |
|---|---|
| `RELAY_STATE_DIR` | `/var/lib/secman-relay` (0700; `devices.json` 0600) |
| `RELAY_SNAPSHOT_MAX_AGE` | `15m` — past this, responses are flagged `stale` (still served) |
| `RELAY_MAX_BODY_BYTES` | `4194304` |
| `RELAY_RATE_LIMIT_RPS` / `_BURST` | `5` / `20`, per client per route family |
| `RELAY_MAX_DEVICES` | `500` |
| `RELAY_TOKEN_TTL` | `15m` |
| `RELAY_CHALLENGE_TTL` | `2m` |
| `RELAY_ENROLLMENT_TTL` | `15m` |
| `RELAY_READ_TIMEOUT` / `_WRITE_TIMEOUT` / `_IDLE_TIMEOUT` | `15s` / `30s` / `90s` |
| `RELAY_LOG_LEVEL` | `info` |

## Hygiene

- Never commit credentials. Use `pass-cli` (Proton Pass) for shared secrets — see `docs/PASS_CLI.md`.
- `chmod 600 /etc/secman/*.env ~/.secman/credentials.conf`.
- Rotate ≤90 days. Keep `SECMAN_ENCRYPTION_*` constant for the lifetime of encrypted data.
- Per-environment credentials (dev/staging/prod).

## Common errors

| Symptom | Likely cause |
|---|---|
| `JWT signature verification failed` | `JWT_SECRET` < 32 bytes or differs across instances |
| `Failed to decrypt sensitive data` | `SECMAN_ENCRYPTION_PASSWORD`/`SALT` changed since data was written — revert |
| `SMTP authentication failed` | wrong `SMTP_HOST`/`SMTP_PORT`; for Gmail use App Password |
| CrowdStrike `401 Unauthorized` | check `FALCON_CLIENT_*`, API scopes and the tenant’s Falcon cloud |
| OAuth `Your login session was not found` | state expired/lost — increase `OAUTH_STATE_RETRY_MAX_ATTEMPTS`/`MAX_DELAY`; check `oauth_states` cleanup job |
| OAuth `Could not complete authentication` | token exchange failed (network/IdP) — bump `OAUTH_TOKEN_EXCHANGE_MAX_RETRIES`; check provider logs |
| OAuth `Your login session expired` | user took >10 min at IdP login — UX issue, not a config bug |
| Relay: `no way to bind a device` at boot | every provider and enrollment codes are all disabled |
| Relay: `RELAY_PRIVILEGED_ROLES is set but none of RELAY_STRONG_PROVIDERS is enabled` | an ADMIN could never sign in; enable Apple or Google |
| Relay push `401` | token or HMAC key mismatch, or clock skew beyond `RELAY_INGEST_MAX_CLOCK_SKEW` |
| Relay push `409` | a snapshot not newer than the stored one, or a different `SECMAN_RELAY_INSTANCE_ID` |
| Relay push `400 section has no policy entry` | a section was added to `RelaySnapshotBuilder` without a row in `SECTION_POLICIES` |
| App: "this account is not authorized" | no `RelayIdentity` links that provider subject to a secman user |
| App: "requires a stronger login method" | the account holds ADMIN and tried GitHub or an enrollment code — working as intended |

### AI buddy(beta)

Default off. Configure AI buddy in the existing **Admin → LLM Configuration** form, using the active OpenRouter record’s key, URL, model and token limit. Additional enablement, approved-provider, budget and evidence settings are stored in that same record; no AI buddy environment variables are needed or read. See [AI_BUDDY.md](AI_BUDDY.md) for migration, privacy, single-instance and rollout/rollback requirements. BETA adds eligibility without adding object access; ADMIN and SECCHAMPION are implicitly eligible. Reports are temporary advice only.

## Current asset visibility

See [Current asset inventory](CURRENT_ASSETS.md) for observation sources, cache expiry, and the boundary between current and stored records.
