# CLI Reference

Wrappers (canonical):

- `./scripts/secman <cmd>` — symlink to `secmancli`, resolves secrets via `pass-cli`.
- `./scripts/secmanng <cmd>` — alternative wrapper with explicit env exports (e.g. `SECMAN_INSECURE=1` for self-signed TLS).

Legacy `java -jar secman-cli.jar` invocation is shown in some examples for clarity. Prefer the wrappers in real use. See `docs/PASS_CLI.md` for the secret resolution map.

## Python workgroup asset synchronization

`./scripts/sync-workgroup-assets.sh [--dry-run]` replaces the assets in each
enabled, owner-backed workgroup with the AWS assets resolved through its normalized
canonical owner email, using the existing Python AD importer and SecMan REST APIs.
Manual and stale assignments in touched workgroups are removed. See
[command syntax, data flow, and limitations](WORKGROUP_ASSET_SYNC.md).

```bash
./scripts/sync-workgroup-assets.sh --dry-run
./scripts/sync-workgroup-assets.sh
```

For production with AWS Secrets Manager, select your secret and use the `-aws`
wrapper with the same options:

```bash
export SECMAN_AWS_SECRET_ID=prod/secman/credentials
export AWS_REGION=eu-central-1
./scripts/sync-workgroup-assets-aws.sh --dry-run
./scripts/sync-workgroup-assets-aws.sh
```

Both wrappers require Python 3.11+, `uv`, and a SecMan ADMIN account over verified
HTTPS. The original wrapper requires authenticated `pass-cli`; the AWS wrapper
requires AWS CLI, `jq`, and permission to read the explicitly selected secret.
They resolve `SECMAN_BACKEND_URL`, `SECMAN_ADMIN_NAME`, and `SECMAN_ADMIN_PASS`.
See [secret fields and production setup](WORKGROUP_ASSET_SYNC.md#aws-secrets-manager-for-production).
The synchronization itself uses stored SecMan data and needs no Azure access.
This is a separate Python entry point, not a Kotlin `secman` subcommand; the
Kotlin build, configuration-file resolution and TLS bypass flags below apply to
the Kotlin client only. For private CAs, use `REQUESTS_CA_BUNDLE`.

Run after imports with one sync process at a time. Dry-run still logs in and reads
the backend, emits JSON counters on stdout and diagnostics on stderr, and sends
no asset assignments. Exit codes: `0` success, `1` record/request/configuration
errors, `2` invalid arguments, `130` interrupted.

## Build

```bash
./gradlew :cli:shadowJar
ls src/cli/build/libs/cli-0.1.0-all.jar
# Deploy:
scp src/cli/build/libs/cli-0.1.0-all.jar user@server:/opt/secman/bin/secman-cli.jar
```

## Configuration

Resolution order: system properties → env vars → `~/.secman/*.{conf,yaml}` → defaults.

CrowdStrike API:
```bash
export FALCON_CLIENT_ID=…       # alias of CROWDSTRIKE_CLIENT_ID
export FALCON_CLIENT_SECRET=…
```

The shared Kotlin Falcon client connects to `https://api.crowdstrike.com`. Changing the stored base URL currently has no effect on that client’s routing.

Backend (for `--save` operations):
```bash
export SECMAN_ADMIN_NAME=…
export SECMAN_ADMIN_PASS=…
export SECMAN_BACKEND_URL=https://api.example.com   # default http://localhost:8080
```

`~/.secman/credentials.conf` mirrors the env vars (no spaces around `=`); `~/.secman/crowdstrike.yaml` carries `clientId/clientSecret/baseUrl`. `chmod 600` both.

### TLS / self-signed certificates

If the backend uses a self-signed or otherwise untrusted certificate, the CLI will fail with `PKIX path building failed: unable to find valid certification path to requested target`. Two ways to bypass certificate verification (use only on trusted networks):

- Add `--insecure` to the command (e.g. `secman delete-asset-not-seen 30 --dry-run --insecure`).
- Export `SECMAN_INSECURE=true` (also accepts `1`, `yes`, `on`) before invoking. The wrapper scripts in `scripts/` already honour this — `deleteoutdated.sh` resolves the value via `pass-cli`.

Both routes set the Micronaut HTTP client property `micronaut.http.client.ssl.insecure-trust-all-certificates=true` for the entire CLI process. The flag is parsed before the application context starts, so it applies to every subcommand (including ones that use the injected `CliHttpClient`).

Full env reference: `docs/ENVIRONMENT.md`.

## Commands

### `user-access-overview` — explain effective access for an email address

```bash
./scripts/user-access-overview-macos.sh --email user@example.com
./scripts/user-access-overview-aws.sh --email user@example.com --format json
```

To show only AWS account information:

```bash
./scripts/secman user-access-overview --email person@example.com --format json |
  jq '{user, globalAccess, awsAccounts}'
```

The report describes SecMan visibility, not AWS IAM login or role access. The MCP
counterpart is `get_user_access_overview`; both use the same backend service.

Requires an ADMIN caller. Reports the target user's visible assets, AWS accounts,
AD domains and grant reasons, including grants with no matching assets. The
command retrieves all asset pages and separates asset visibility from permission
to open the current vulnerability list. See [options, output fields, secret
providers and exit codes](USER_ACCESS_OVERVIEW.md). This command always verifies
TLS and ignores the insecure setting described above.

### `query` — single-host CrowdStrike query

```bash
./scripts/secman query --hostname web-01 --severity HIGH,CRITICAL
./scripts/secman query --hostname web-01 --format csv --output findings.csv
```

Required: `--hostname`. Optional filters are `--severity`, `--product`, and
`--limit` (default 100). Output is `json` or `csv`; `--save` persists through
the configured backend. Use `query servers` for batch collection.

### `config` — CrowdStrike CLI configuration

```bash
./scripts/secman config --show
./scripts/secman config --client-id ID --client-secret SECRET --base-url https://api.crowdstrike.com
```

`--show` prints the effective non-secret configuration. `--format` selects the
configuration format. Prefer `pass-cli`/environment resolution over putting a
secret on the command line.

### `monitor` — recurring high/critical monitoring

```bash
./scripts/secman monitor --interval 5 --hostnames web-01,web-02 --dry-run
```

Options: `--interval` minutes (default 5), `--hostnames`, `--backend-url`,
`--config`, `--no-storage`, `--dry-run`, and `--verbose`. See
[`src/cli/MONITOR.md`](../src/cli/MONITOR.md) for lifecycle and configuration.

### `eol-sync` and `send-eol-notifications`

```bash
./scripts/secman eol-sync --products ubuntu,rhel --horizon-months 12
./scripts/secman eol-sync --scan-only
./scripts/secman send-eol-notifications --months 12 --dry-run
```

`eol-sync` refreshes the configured catalogue and re-matches inventory; use
`--no-scan` or `--scan-only` for one half only. `send-eol-notifications` reads
stored matches and supports `--include-already-eol`, `--only-email`, and
`--dry-run`. Both require ADMIN. Full behavior: [`EOL.md`](EOL.md).

### `query servers` — CrowdStrike vulnerability query

```bash
./scripts/secman query servers --hostnames web-01,web-02 --severity HIGH,CRITICAL --min-days-open 30 --dry-run
./scripts/secmanng query servers --severity CRITICAL,HIGH --save --device-type SERVER_FAMILY \
  --last-seen-days 1 --verbose
```

| Option | Default | Notes |
|---|---|---|
| `--hostnames` | — | Comma-separated hostnames. |
| `--all-matches` | false | Query each independent device matching the named host. |
| `--aid` | — | Select one exact Falcon agent ID. |
| `--severity` | `HIGH,CRITICAL` | `CRITICAL,HIGH,MEDIUM,LOW` |
| `--device-type` | `SERVER` | `SERVER`, `DOMAIN_CONTROLLER`, `SERVER_FAMILY`, `WORKSTATION`, `ALL`; `SERVER_FAMILY` queries servers and domain controllers separately, while `ALL` also includes workstations. **Ignored with `--hostnames`.** |
| `--min-days-open` | 30 | Detection-age filter for read-only queries. |
| `--overdue-threshold` | 30 | days for the printed "Vulnerability Age Summary"; a finding counts once first detection on the host is older than this, the same rule as the backend (`docs/CROWDSTRIKE_IMPORT.md` §SLA anchor) |
| `--last-seen-days` | 3 (0 = all) | recent-checkin window; **ignored with `--hostnames`** |
| `--limit` | 4000 | Requested pagination size. The API client applies endpoint-specific limits. |
| `--save` | false | Persist through the backend. |
| `--dry-run` | false | Query without persisting. |
| `SECMAN_ADMIN_NAME` / `SECMAN_ADMIN_PASS` | — | Backend credentials for a saved query. |
| `--backend-url` | `http://localhost:8080` | |
| `--verbose` | false | Print more detail. |
| `--reconcile-dry-run` | false | Preview only the reconciliation sweep. With `--save`, finding batches are still written. Use `--dry-run` for a read-only query. |

`--min-days-open` filters read-only results by detection age. Saved queries fetch every age in the requested severity scope so an age filter cannot remove younger findings from a replacement snapshot. `--overdue-threshold` controls the CLI age summary.

`--device-type` values are case-insensitive but use the underscore-separated
names shown above. For production server imports, prefer `SERVER_FAMILY`; the
bare CLI default remains `SERVER` for backward compatibility. Domain controllers
are persisted as SecMan `SERVER` assets, not as a new asset type.

**Per-host mode.** A hostname selects the device with the latest valid contact.
Use `--all-matches` for every independent match or `--aid` for a specific
device. Hostname queries ignore `--device-type` and `--last-seen-days`.
For a read-only query, review each hostname status even if the command succeeds. Saved queries also fail on fetch, persistence, or reconciliation errors.

After a `--save` run the CLI triggers the backend's stale-vulnerability
reconcile as an async job (POST returns `202` + jobId, then status polling —
see `docs/CROWDSTRIKE_IMPORT.md`). Polling cadence is configurable via
`secman.crowdstrike.reconcile-poll-interval-ms` (default `5000`) and
`secman.crowdstrike.reconcile-poll-timeout-ms` (default `900000`, 15 min).
A failed, timed-out, or conflicting (409) reconcile exits with code `2`.

### `installed-products` — CrowdStrike Discover software inventory

Imports installed product/application rows from CrowdStrike Discover into SecMan for assets that already exist in the backend. Use this after `query servers --save` or another asset import has populated the systems table; the command does **not** create missing assets. Unknown hosts are counted as skipped `unknown systems` so operators can identify inventory gaps.

```bash
# Preview Discover coverage without authenticating to SecMan or writing backend data
./scripts/secman installed-products --device-type SERVER_FAMILY --dry-run

# Import software inventory for known servers
./scripts/secman installed-products --device-type SERVER_FAMILY --backend-url https://secman.example.com

# Include servers and workstations, with smaller CrowdStrike pages for constrained environments
./scripts/secman installed-products --device-type ALL --limit 500 --verbose
```

| Option | Default | Notes |
|---|---|---|
| `--device-type` | `SERVER` | CrowdStrike Discover host filter: `SERVER`, `DOMAIN_CONTROLLER`, `SERVER_FAMILY`, `WORKSTATION`, or `ALL`. Composite scopes query exact categories separately and deduplicate by Falcon agent ID. |
| `--dry-run` | false | Queries CrowdStrike and prints per-batch/summary counts only; does not authenticate to SecMan and does not write backend data. |
| `--limit` | 1000 | CrowdStrike page size; values are coerced to the API-safe range `1..1000`. This is not a total-row cap. |
| `--backend-url` | `SECMAN_BACKEND_URL`, then `SECMAN_HOST`, then `http://localhost:8080` | Backend API URL for import mode. `SECMAN_HOST` may be a bare hostname; the CLI prefixes `https://`. |
| `--client-id` / `--client-secret` | config/env | CrowdStrike API credentials; both must be provided to override `FALCON_CLIENT_ID` / `FALCON_CLIENT_SECRET` or `~/.secman` config. |
| `--verbose` | false | Prints backend import errors, capped by the backend response. |

As with `query servers`, the device-scope names are case-insensitive and
underscore-separated. Production inventory imports should use `SERVER_FAMILY`
to include both Falcon `Server` and `Domain Controller` categories while still
excluding workstations.

Import mode requires `SECMAN_ADMIN_NAME` and `SECMAN_ADMIN_PASS`; the authenticated user must have backend access to `POST /api/installed-products/import` (`ADMIN` or `VULN`). The UI/API listing endpoint `GET /api/installed-products` is available to `ADMIN`, `VULN`, and `SECCHAMPION`, and non-admin listings are filtered to assets the user can access.

Backend import semantics:

- Each CLI batch is posted to `/api/installed-products/import`, which accepts at most 5,000 product rows per request.
- **Clean-state replace:** the import is a per-server snapshot, not a merge. The first time a server appears in a run, its previously imported products are deleted so the result reflects exactly what CrowdStrike currently reports (products uninstalled since the last run are removed). Servers not present in the import are untouched. The summary reports `Products deleted (stale removed)`.
  - The CLI sends a single `importRunId` (UUID) on every batch of one run. The backend only deletes a server's rows that are **not** stamped with the current run id, so a server whose products span multiple batches is replaced once and later batches never wipe rows an earlier batch in the same run inserted.
- Rows are matched to an existing asset by case-insensitive hostname; if the CrowdStrike hostname is fully qualified, the short name before the first dot is tried as a fallback.
- Within a run, products are upserted by `(externalId, asset)` when CrowdStrike provides an external ID, otherwise by logical duplicate `(asset, name, vendor, version)`.
- Product names are required. Blank names, unknown systems, and external IDs already assigned to a different asset are skipped and reflected in the summary.
- Imported fields include CrowdStrike AID, product name, vendor, version, category, installation path, installed timestamp, last-used timestamp, last-updated timestamp, and SecMan import timestamp.

### `import-github-repos` — GitHub repository import via GitHub App

Triggers the backend to import every repository accessible to **every enabled GitHub App connection** configured under **Admin → GitHub App** (`POST /api/github/import/jobs`, then polls the run) — github.com and enterprise tenants side by side, all installations of each App. For each repository, the backend reads the open Dependabot alerts, stores the critical/high/medium/low counts on the repository record (with `lastImportAt` / `lastHighCriticalFindingAt`) and writes one finding snapshot per run — the history behind `alert-github-repo-owners`. The summary also shows the medium and low totals and how many repos a complete listing no longer contained; `--verbose` adds one line per connection. Repos surface in the UI under **Vulnerability Management → GitHub**.

GitHub credentials live in the backend (encrypted GitHub App key, configured under Admin → GitHub App); this command needs only secman credentials. Re-runs upsert by the stable numeric GitHub repository id (rename-safe). Run it regularly (e.g. daily via cron) to build the 30-day comparison history. Each import also replaces every repo's per-alert detail (package, CVE/GHSA, vulnerable range, patched version) — see `docs/GITHUB_REPOS.md`.

```bash
./scripts/secman import-github-repos
./scripts/secman import-github-repos --verbose
./scripts/secman import-github-repos --no-wait
./scripts/secman import-github-repos --timeout 2h
```

The import runs as a background **job** under a lease that the scheduled import and every other trigger share, so only one import runs at a time (a second trigger prints the running run id and exits 1). The command polls the run every 5 seconds, so no proxy idle timeout applies. `--wait` is the **default**, which keeps the old synchronous behaviour for scripts and cron (the result is printed and the exit code tells the outcome); `--no-wait` only starts the run and prints its id. Against an older backend without the jobs endpoint the command falls back to the synchronous `POST /api/github/import`.

| Option | Default | Notes |
|---|---|---|
| `--wait` / `--no-wait` | wait | wait for the run and report it, or only start it |
| `--timeout` | `30m` | longest wait (`90s`, `30m`, `2h`); the import keeps running in the backend after a timeout |
| `--verbose` | false | list every per-repo error and repos with alerts disabled |
| `--backend-url` | `SECMAN_HOST`, `SECMAN_BACKEND_URL`, then `http://localhost:8080` | backend API URL |
| `--username` / `--password` | `SECMAN_ADMIN_NAME` / `SECMAN_ADMIN_PASS` | ADMIN (the REST endpoint also accepts VULN) |

Exit codes: `0` run `SUCCESS`, `1` run `PARTIAL` (per-repo errors or the API rate-limit reserve was reached) or `FAILURE`, wait timeout, another import already running, or no enabled GitHub App connection; `2` invalid option value. Repos with Dependabot alerts disabled/inaccessible are recorded with 0/0 counts and listed in the summary — they do not fail the run. See `docs/GITHUB_REPOS.md`.

### `github-import-runs` — GitHub import history

Shows the import runs recorded by every trigger (scheduler, UI, CLI, MCP): `GET /api/github/import/runs` (ADMIN/VULN/SECCHAMPION, read-only). Without `--id` it lists the newest runs; with `--id` it prints one run in full (counts, rate-limit flag, errors).

```bash
./scripts/secman github-import-runs
./scripts/secman github-import-runs --id 42 --verbose
./scripts/secman github-import-runs --format json
```

| Option | Default | Notes |
|---|---|---|
| `--id <run>` | — | one run in full; exit 1 unless it ended `SUCCESS` |
| `--limit <1-100>` | `20` | runs to list |
| `--format table\|json` | `table` | |
| `--backend-url`, `--username` / `--password`, `--verbose` | as `import-github-repos` | `--verbose` prints every error of a run |

Exit codes: `0` success, `1` request failed or run not found, `2` invalid option value.

### `list-github-repos` — inventory with alert counts

Lists the imported repositories (`GET /api/github/repositories`, read-only, ADMIN/VULN/SECCHAMPION): instance, repository, open **critical / high / medium / low** alerts, alerts status (`OK`, `DISABLED`, `FORBIDDEN`, `ERROR`, `UNKNOWN`) and owner email. Repos that a complete GitHub listing no longer contains are not shown.

```bash
./scripts/secman list-github-repos
./scripts/secman list-github-repos --instance ghe.corp.example --min-severity high
./scripts/secman list-github-repos --unowned --format json
```

| Option | Default | Notes |
|---|---|---|
| `--instance <host>` | all | one GitHub instance web host, e.g. `github.com` or `ghe.corp.example` |
| `--unowned` | false | only repos without a notification email |
| `--min-severity <level>` | all | `critical`, `high`, `medium` or `low`: repos with an open alert of at least that severity |
| `--format <table\|json>` | `table` | `json` prints the repository rows as one array |
| `--backend-url`, `--username` / `--password`, `--verbose` | as `import-github-repos` | |

Exit codes: `0` success, `1` authentication or request failed, `2` invalid option value. Filters are sent as query parameters and validated again by the backend.

### `alert-github-repo-owners` — 30-day non-decrease alerting

Alerts GitHub repo owners whose open **high+critical** Dependabot alert count has **not decreased** over the last `--days` days (`POST /api/cli/github-repo-alerts/send`). The baseline is the newest import snapshot at least that old; a repo alerts when its current count is `> 0` and `>=` the baseline. One consolidated email per recipient (the repository's effective recipients: manual `ownerEmail`, confirmed contacts, owner custom property or inferred contacts; see `github-owner-discovery`).

```bash
./scripts/secman alert-github-repo-owners --dry-run
./scripts/secman alert-github-repo-owners
./scripts/secman alert-github-repo-owners --days 60 --verbose
./scripts/secman alert-github-repo-owners --force
./scripts/secman alert-github-repo-owners --only-email owner@example.com
```

| Option | Default | Notes |
|---|---|---|
| `--days` | 30 | comparison window |
| `--dry-run` | false | compute + print recipients, send nothing |
| `--force` | false | alert every eligible owner with open high/critical alerts, bypassing the non-decrease comparison (also alerts repos with no baseline snapshot yet, skipping the "skipped" bucket for them) |
| `--only-email` | (all owners) | restrict the run to repos owned by this email address (case-insensitive) |
| `--allowed-domains` | (no restriction) | comma-separated exact recipient domains (subdomains are not implied); an empty value allows nothing; also limited by `SECMAN_GITHUB_NOTIFY_ALLOWED_DOMAINS` |
| `--verbose` | false | per-recipient status |
| `--backend-url` | `SECMAN_HOST`, `SECMAN_BACKEND_URL`, then `http://localhost:8080` | backend API URL |
| `--username` / `--password` | `SECMAN_ADMIN_NAME` / `SECMAN_ADMIN_PASS` | ADMIN role required |

The summary reports three special buckets: **excepted** repos (active `github_repo_alert_exception` — managed in the GitHub view), **unmapped** repos (non-decreasing but no effective recipient), and **skipped** repos (no snapshot ≥ `--days` old yet — run the import regularly; suppressed by `--force`). Exit codes: `0` success/dry-run, `1` failure or partial failure, `2` usage error. Pure DB operation — no GitHub access needed. See `docs/GITHUB_REPOS.md`.

### `notify-github-repo-owners` — manual owner notifications

Mails the owners of GitHub repositories under a policy and the oversight message to every enabled ADMIN and SECCHAMPION user (`POST /api/github/notifications/{preview,send}`). **There is no schedule**: nothing is mailed unless this command, the MCP tool `send_github_repo_notifications` or the UI button runs. Preview needs ADMIN, VULN or SECCHAMPION; sending needs ADMIN or SECCHAMPION.

```bash
./scripts/secman notify-github-repo-owners --policy digest --dry-run --allowed-domains corp.example
./scripts/secman notify-github-repo-owners --policy digest --allowed-domains corp.example
./scripts/secman notify-github-repo-owners --policy new-critical --allowed-domains corp.example,other.example
./scripts/secman notify-github-repo-owners --policy non-decrease --repo acme/payments --force
./scripts/secman notify-github-repo-owners --policy digest --retry-failed
```

| Option | Default | Notes |
|---|---|---|
| `--policy` | required | `digest` (open alerts), `non-decrease` (30-day rule), `new-critical` (critical alerts first seen since the last successful send) |
| `--dry-run` | false | preview the owner and oversight mails; nothing is written or sent |
| `--allowed-domains a,b` | no restriction | exact recipient domains; an empty value allows nothing; intersected with `SECMAN_GITHUB_NOTIFY_ALLOWED_DOMAINS` |
| `--min-severity` | `high` | digest only: `critical`, `high` or `medium` (`low` is never notified) |
| `--retry-failed` | false | resend the failed mails of the current period (at most 5 attempts); plans nothing new; not with `--dry-run` |
| `--repo owner/name` (`--instance`) | all | only this repository |
| `--force` | false | `non-decrease` only: ignore the trend and the missing history |
| `--format table\|json` | table | `json` prints the response |
| `--verbose` | false | every mail, full lists, stack traces |

Exit codes: `0` sent or dry run without failures, `1` failure, partial failure, or an oversight mail that nobody can receive (no enabled ADMIN/SECCHAMPION address passes the domain filter), `2` usage error. An identical second send in the same period (ISO week; per send for `new-critical`) mails nobody and reports `already sent`.

### `github-exceptions` — alert exceptions

`github-exceptions add --repo owner/name --reason TEXT [--until 2027-06-30T00:00:00Z] [--instance HOST]`, `list`, `remove --id N` (`/api/github/repo-alert-exceptions`; add and remove need ADMIN or VULN, list also SECCHAMPION). A repository with an active exception receives no digest, non-decrease or new-critical mail.

### `github-owner-discovery` — resolve who owns GitHub repositories

Starts the owner discovery (`POST /api/github/owner-discovery/jobs`, ADMIN/VULN): for repositories that are new, were pushed since their last resolution or are older than the refresh window it reads the owner custom property, CODEOWNERS, repository admins, verified recent committers and owner mappings, stores the candidate owners and the effective recipients, and prints the totals and the first outcomes. Manual, confirmed and rejected contacts are never changed. Not run on a schedule by the CLI: with `SECMAN_GITHUB_OWNER_DISCOVERY_ENABLED=true` the backend runs it after each import.

```bash
./scripts/secman github-owner-discovery --dry-run
./scripts/secman github-owner-discovery --repo acme/payments --verbose
./scripts/secman github-owner-discovery --limit 1000
```

| Option | Default | Description |
|---|---|---|
| `--dry-run` | false | resolve and report, write nothing |
| `--repo <owner/name>` | all due | only this repository (`--instance` when the name exists on several instances) |
| `--limit <1-1000>` | 200 | repositories per call; run again for the rest |
| `--verbose`, `-v` | false | one line per repository instead of the first 25 |
| `--backend-url`, `--username` / `--password` | as `import-github-repos` | ADMIN or VULN |

Exit codes: `0` success or dry run, `1` failure, partial run (rate limit, unreadable repositories) or another discovery already running, `2` invalid option value.

### `github-repo-contacts` — review the candidate owners of a repository

Lists the candidates of `--repo owner/name` with status, confidence, source and (with `--verbose`) the evidence (`GET /api/github/repositories/{id}/contacts`); `confirm --contact ID` makes a candidate authoritative, `reject --contact ID` keeps it as a rejection that rediscovery never reverses (ADMIN/VULN/SECCHAMPION, audited).

```bash
./scripts/secman github-repo-contacts --repo acme/payments
./scripts/secman github-repo-contacts --repo acme/payments confirm --contact 17
./scripts/secman github-repo-contacts --repo acme/payments reject --contact 18
```

Exit codes: `0` success, `1` failure or contact not found.

### `manage-github-identities` — GitHub login to e-mail links

Manages `/api/github/identity-links` (ADMIN): `add --login jdoe --email jane.doe@corp.example [--instance github.com]`, `list [--search text]`, `remove --id N` and `import --file links.csv` (columns `instance,login,email` in any order; comma, semicolon or tab; at most 5000 rows, sent in chunks of 1000). An address outside `secman.github.owner-discovery.trusted-email-domains` is rejected. Other sources (GitHub sign-in, SCIM, signed commits) fill the same table automatically.

```bash
./scripts/secman manage-github-identities add --login jdoe --email jane.doe@corp.example
./scripts/secman manage-github-identities import --file links.csv
./scripts/secman manage-github-identities list --search corp.example
```

### `manage-github-owner-mappings` — GitHub owner → default email mappings

Maps a GitHub owner (org/user login) to a default notification email, as the organisation-wide candidate for every repository under that owner (the ORG_MAPPING source of the owner resolution). A mapping does **not** write `ownerEmail` any more and changes the recipients only at the next `github-owner-discovery`. See `docs/GITHUB_REPOS.md`.

```bash
./scripts/secman manage-github-owner-mappings add --owner acme-corp --email security@acme-corp.example.com
./scripts/secman manage-github-owner-mappings list
./scripts/secman manage-github-owner-mappings remove --owner acme-corp
./scripts/secman manage-github-owner-mappings import --file mappings.csv
./scripts/secman manage-github-owner-mappings discover --dry-run
```

| Subcommand | Options | Notes |
|---|---|---|
| `add` | `--owner`, `--email` (both required) | 409 if the owner is already mapped |
| `list` | — | table: id, owner, email, repo count, created by |
| `remove` | `--owner` (required) | looks up the mapping id by owner, then deletes it |
| `import` | `--file`/`-f` (required) | CSV with `owner,email` columns; one `add`-equivalent call per row, reports imported/skipped/errors |
| `discover` | `--dry-run` | best-effort auto-discovery via the GitHub API (`GET /users/{owner}` public email) for repos with no `ownerEmail`; only touches owners without an existing mapping; `--dry-run` previews without creating mappings |

`--username` / `--password` / `--backend-url` (or `SECMAN_ADMIN_NAME` / `SECMAN_ADMIN_PASS` / `SECMAN_HOST`) apply to all subcommands; ADMIN or VULN role required.

### `delete-asset-not-seen` — CrowdStrike stale asset cleanup

Deletes assets that have not appeared in a CrowdStrike import for more than N days. Always run `--dry-run` first.

```bash
./scripts/secman delete-asset-not-seen 30 --dry-run --verbose
./scripts/secman delete-asset-not-seen 90
```

| Option | Default | Notes |
|---|---|---|
| `<days>` | required | positive integer; assets older than this cutoff are candidates |
| `--dry-run` | false | print candidates without deleting |
| `--backend-url` | `SECMAN_HOST`, `SECMAN_BACKEND_URL`, then `http://localhost:8080` | backend API URL |
| `--username` / `--password` | `SECMAN_ADMIN_NAME` / `SECMAN_ADMIN_PASS` | ADMIN role required |
| `--insecure` | false | accept self-signed TLS; equivalent to `SECMAN_INSECURE=true` |
| `--verbose` | false | print candidate asset details |

Eligibility is based on `asset.crowdstrike_last_imported_at`, which is updated whenever an asset appears in `query servers --save` / CrowdStrike vulnerability imports. Generic `lastSeen` is not used because it is also touched by other scan/import paths.

Existing assets start with `crowdstrike_last_imported_at = NULL` after the schema migration. Those assets are ignored by this command until a future CrowdStrike import sees them, or an admin performs an explicit one-time backfill. A conservative backfill is to set `crowdstrike_last_imported_at = last_seen` only for assets that are known to be CrowdStrike-managed, for example `owner = 'CrowdStrike Import'` or assets with CrowdStrike-imported vulnerability rows. Do not blanket-fill every asset unless the environment only contains CrowdStrike-managed inventory.

### `send-notifications` — outdated-asset & new-vuln emails

Overdue reminders include only assets with actual Falcon sensor contact within the
last 24 hours (inclusive), evaluated at notification time. Missing or future contact
timestamps are excluded; SecMan import time does not establish eligibility.
The MCP `send_outdated_notifications` tool applies the same recency rule.

```bash
./scripts/secman send-notifications --dry-run --verbose
./scripts/secman send-notifications --outdated-only
```

| Option | Default | Notes |
|---|---|---|
| `--dry-run` | false | print plan only |
| `--verbose` | false | per-asset detail |
| `--outdated-only` | false | skip new-vuln notifications |

For each outdated asset (an asset with overdue vulnerabilities), the recipients are
the deduplicated, case-insensitive union of — keyed on the asset's AWS account
(`cloud_account_id`):

1. **AWS account owner(s)** — every `UserMapping` row whose `aws_account_id` matches
   the account (plus, for backward compatibility, the legacy `asset.owner` lookup).
2. **Workgroup members** — every member of any workgroup that contains an asset in
   the account (asset → workgroup → users).
3. **Sharing recipients** — every user granted access to the account via the AWS
   Account Sharing feature (directional, honoring per-rule account selection).

This mirrors the `send-notification-users` recipient fan-out. Each recipient receives
one consolidated email covering all outdated assets they can access; an asset is
notified at most once per day regardless of how many recipients it reaches. An asset
with no recipients in any category is skipped (logged with `--verbose`).

### `send-notification-users` — per-AWS-account vulnerability emails

All modes, including dry runs and verbose details, include only assets with actual
Falcon sensor contact within the last 24 hours (inclusive). Missing or future contact
timestamps are excluded; `last_seen` and import time are not used as fallbacks.
Counts and affected accounts reflect only eligible assets. The same rule applies
to the MCP vulnerability and patch notification tools.

Finds AWS accounts whose EC2 assets have vulnerabilities open longer than
`--days` (excluding active exceptions) and sends each recipient one consolidated
email summarizing their affected accounts.

In the **global** flow (no `--notification-user`, or an ADMIN `--notification-user`)
the recipients for each affected account are the union of:

1. **AWS account owner(s)** — every `UserMapping` row whose `aws_account_id` matches the account.
2. **Workgroup members** — every member of any workgroup that contains an EC2 asset in the account (asset → workgroup → users).
3. **Sharing recipients** — every user granted access to the account via the AWS Account Sharing feature (directional, honoring per-rule account selection).

Emails are deduplicated case-insensitively, so a user who qualifies through more
than one path is notified only once. An account with no recipients in any of the
three categories is reported under "Unmapped accounts". A non-ADMIN
`--notification-user` is scoped to only the accounts that user can access.

`--notall` forces a `--notification-user` run into a restricted scope regardless of
role: instead of the ADMIN global-bypass view (or the narrower UserMapping+sharing
view every other role, including SECCHAMPION, gets by default), the run is limited
to only the AWS accounts backing assets the user directly owns (manual creator,
scan uploader, or `owner` field), belongs to via workgroup membership, has via a
direct AWS UserMapping or a workgroup-assigned AWS account, or has been granted via
AWS account sharing. Has no effect without `--notification-user`.

```bash
./scripts/secman send-notification-users --dry-run --verbose
./scripts/secman send-notification-users --days 60
./scripts/secman send-notification-users --notification-user user@example.com
./scripts/secman send-notification-users --notification-user admin@example.com --notall
```

| Option | Default | Notes |
|---|---|---|
| `--days <n>` | 30 | vulnerability age threshold in days |
| `--dry-run` | false | print planned recipients only |
| `--verbose` | false | per-recipient delivery status |
| `--notification-user <email>` | — | only notify this user (ADMIN ⇒ global, otherwise self-scoped) |
| `--notall` | false | with `--notification-user`, force the owned/mapped/workgroup/shared-only restriction regardless of role (chiefly for ADMIN/SECCHAMPION) |
| `--username` / `--password` | env | `SECMAN_ADMIN_NAME` / `SECMAN_ADMIN_PASS` |
| `--backend-url` | env | `SECMAN_HOST` / `SECMAN_BACKEND_URL` |

### `notify-users-overdue` and `show-notified-users` — workgroup overdue digests

Both commands count assets only through enabled workgroups whose names start with
the exact, case-sensitive prefix `aws-`. For example, `aws-DevOps` qualifies but
`AWS-Backend-Operations`, `Aws-DevOps`, and `root` do not. This applies to direct
asset assignments and AWS-account grants. Other memberships remain visible in the
overview for diagnosis but contribute no affected assets or findings.

A separate notification function from `send-notification-users`, with its own
recipient rule and its own email (subject `SecMan: Overdue vulnerabilities on your
workgroup assets`). A user is mailed about an asset only through the workgroups they
are a **direct, enabled member** of:

- `DIRECT_ASSIGNMENT` — the asset is assigned to an enabled workgroup the user belongs to.
- `AWS_WORKGROUP` — an enabled workgroup the user belongs to has a whole-account grant
  for the asset's AWS account. Assets that appear in the account later are included.

AWS account owner mappings, AWS account sharing, asset `owner`/creator/uploader
metadata, workgroup hierarchy and ADMIN/SECCHAMPION global visibility never make
someone a recipient here. Each user gets at most one email per run, listing each asset
once with every reason it reached them. Full rule, edge cases and examples:
[`OVERDUE_NOTIFICATIONS.md`](OVERDUE_NOTIFICATIONS.md).

`show-notified-users` is the sender's dry run for one user. It reads, never sends.

```bash
./scripts/secman show-notified-users --email user@example.com
./scripts/secman show-notified-users --email user@example.com --days 60 --format json
./scripts/secman notify-users-overdue --dry-run --verbose
./scripts/secman notify-users-overdue
./scripts/secman notify-users-overdue --notification-user user@example.com
```

`show-notified-users` options:

| Option | Default | Notes |
|---|---|---|
| `--email <email>` | required | trimmed and compared case-insensitively |
| `--days <n>` | 30 | overdue threshold, 1..3650 |
| `--format table\|json` | table | `json` prints the backend report unchanged |
| `--backend-url` | env | `SECMAN_HOST` / `SECMAN_BACKEND_URL`; HTTPS, or HTTP to loopback only |

Sample table output:

```text
User: member@example.com (member, ID 42)
Status: WOULD_BE_NOTIFIED
The user would receive one email listing the assets below.
Threshold: 30 days
Observation window (UTC): 2026-10-23T09:00 .. 2026-10-26T09:00

WORKGROUPS (direct membership)
Only enabled workgroups whose names start with lowercase aws- contribute to overdue asset totals; other groups are ignored.
Name | ID | Enabled | Assigned assets | AWS accounts
aws-DevOps-uuorndojrd | 17 | yes | 0 | 012345678901

OVERDUE ASSETS
ID | Name | AWS account | Overdue | Critical | High | Medium | Low | Oldest | Reasons
311 | ip-10-0-1-5 | 012345678901 | 3 | 1 | 2 | 0 | 0 | 64d | AWS_WORKGROUP:aws-DevOps-uuorndojrd/012345678901

Totals: 1 assets, 3 overdue findings (1 critical, 2 high)
```

The status is one of `USER_NOT_FOUND`, `USER_DISABLED`, `NO_PATHS` (no enabled
workgroup with assigned assets or AWS accounts), `NO_OVERDUE_ASSETS` and
`WOULD_BE_NOTIFIED`. Each prints its own explanation line. All five exit `0`.

`notify-users-overdue` options:

| Option | Default | Notes |
|---|---|---|
| `--days <n>` | 30 | overdue threshold, 1..3650 |
| `--dry-run` | false | resolve recipients and print them; send nothing |
| `--verbose`, `-v` | false | one line per recipient: outcome, asset count, overdue count, workgroups |
| `--notification-user <email>` | — | process only this user |
| `--backend-url` | env | as above |

Sample summary:

```text
Threshold:            30 days
Recipients resolved:  4
Emails sent:          4
Emails failed:        0
Skipped (already notified today): 0
Status:               SUCCESS
```

A recipient who already received this digest successfully during the current UTC
calendar day is skipped (`SKIPPED_ALREADY_NOTIFIED`), so a repeated or retried run
does not mail anyone twice. Failed deliveries are not recorded as sent and are retried
by the next run.

Exit codes (both commands): `0` success or dry run; `1` at least one delivery failed
(`notify-users-overdue` only); `2` invalid input, including an unknown
`--notification-user`; `3` authentication or authorization failure; `4` backend or
transport failure. Credentials come only from `SECMAN_ADMIN_NAME` / `SECMAN_ADMIN_PASS`
(no `--username`/`--password` flags). Backend: `GET /api/overdue-notifications/users`
and `POST /api/overdue-notifications/send`, both ADMIN only.

### `send-patch-notifications` — missing-patch emails by email first character

Notifies users about missing patches (overdue vulnerabilities) in deterministic
alphabetical batches. The mandatory positional argument is the **first character of
the email address** (e.g. `a` → every user whose login email starts with `a`).
Reuses the user-vulnerability-notification pipeline: finds AWS accounts with
vulnerabilities open longer than `--days`, resolves the recipients for each account
(see `send-notification-users` below), then keeps only recipients matching the prefix
before sending one consolidated email each.
Requires `ADMIN`. Mirrored by MCP tool `send_patch_notifications`.

```bash
./scripts/secman send-patch-notifications a --dry-run
./scripts/secman send-patch-notifications m --days 60 --verbose
```

| Argument / Option | Default | Notes |
|---|---|---|
| `<emailPrefix>` | — | **required**; first character of the email to notify (e.g. `a`) |
| `--days <n>` | 30 | missing-patch (vulnerability) age threshold in days |
| `--dry-run` | false | print planned recipients only |
| `--verbose` | false | per-recipient delivery status |
| `--username` / `--password` | env | `SECMAN_ADMIN_NAME` / `SECMAN_ADMIN_PASS` |
| `--backend-url` | env | `SECMAN_HOST` / `SECMAN_BACKEND_URL` |

### `notify-new-accounts` — new AWS account mapping notifications

Notifies users who have been mapped to one or more new AWS accounts within a
configurable look-back window (default: **last 24 hours**). A "new account"
is a `UserMapping` row whose `aws_account_id` is set and whose `created_at`
timestamp falls inside the window (i.e. it was created via a recent import).
Users with at least one such mapping receive one consolidated email listing all
their newly-mapped account IDs.

The **notification body text is read from a local file** supplied via `--file`
(`-f`). This lets operators customise the message per-deployment (e.g. with
data-classification instructions, team contacts, or regulatory context) without
redeploying the application. The list of new account IDs is always appended
below the custom text.

Requires `ADMIN`. Backend endpoint: `POST /api/cli/new-account-notifications/send`.

```bash
# Notify users who received new AWS account mappings in the last 24 hours:
./scripts/secman notify-new-accounts --file /etc/secman/welcome-aws.txt

# Preview planned recipients (dry run):
./scripts/secman notify-new-accounts --file welcome-aws.txt --dry-run

# 48-hour window with per-recipient detail:
./scripts/secman notify-new-accounts --file welcome-aws.txt --hours 48 --verbose
```

| Option | Default | Notes |
|---|---|---|
| `-f` / `--file <path>` | — | **required**; path to text file used as the email body |
| `--hours <n>` | 24 | look-back window in hours |
| `--dry-run` | false | print planned recipients only, no emails sent |
| `--verbose` | false | per-recipient delivery status |
| `--username` / `--password` | env | `SECMAN_ADMIN_NAME` / `SECMAN_ADMIN_PASS` |
| `--backend-url` | env | `SECMAN_HOST` / `SECMAN_BACKEND_URL` |

**Exit codes:** `0` success/dry-run, `1` partial failure or error, `2` invalid arguments.

**Notification file format:** Plain text. Paragraphs are preserved. Example:

```
Dear SecMan user,

You have been granted access to one or more AWS accounts in our security
platform. Please log in to SecMan to review your assets and open
vulnerabilities.

If you have questions, contact your security team.
```

The rendered email appends the account list below this text (both in HTML and
plain-text parts).

### `send-exception-expiry-reminders` — vulnerability exception expiry reminders

Notifies vulnerability exception owners when their exception is expiring soon
(default: **exactly 7 days from today**). Finds `VulnerabilityException` rows whose
`expiration_date` falls on the target day, resolves each exception's owner (the
exception's `createdBy` username, mapped to that user's email), and sends each owner
one consolidated email listing all of their expiring exceptions (id, subject/scope,
expiration date, reason).

A reminder is sent **at most once per (exception, expiration date) pair**, so running
this command daily (e.g. via cron) never re-notifies an owner for the same expiration
date. If an exception's expiration date is later edited/extended, a fresh reminder is
sent for the new date once it falls inside the window again.

Requires `ADMIN`. Backend endpoint: `POST /api/cli/vulnerability-exception-expiry-notifications/send`.
Mirrored by MCP tool `send_exception_expiry_reminders`.

```bash
# Preview who would be reminded about exceptions expiring in exactly 7 days:
./scripts/secman send-exception-expiry-reminders --dry-run

# Send the actual reminders (default 7-day window):
./scripts/secman send-exception-expiry-reminders

# 14-day window with per-recipient detail:
./scripts/secman send-exception-expiry-reminders --days 14 --verbose

# Via the AWS Secrets Manager wrapper (e.g. from a cron job):
./scripts/secmancliaws.sh send-exception-expiry-reminders
```

| Option | Default | Notes |
|---|---|---|
| `--days <n>` | 7 | remind about exceptions expiring exactly this many days from today |
| `--dry-run` | false | print planned recipients only, no emails sent |
| `--verbose` | false | per-recipient delivery status |
| `--username` / `--password` | env | `SECMAN_ADMIN_NAME` / `SECMAN_ADMIN_PASS` |
| `--backend-url` | env | `SECMAN_HOST` / `SECMAN_BACKEND_URL` |

**Exit codes:** `0` success/dry-run, `1` partial failure or error, `2` invalid arguments (e.g. `--days < 1`).

### `manage-user-mappings`

Subcommands: `list`, `add-aws`, `add-domain`, `import`, `import-s3`, `download-s3`,
`download-parse`, `print-s3`, `list-bucket`, `link-workgroups`, `remove`.

```bash
# list (default table; supports --format json|csv, --output FILE, --type AWS|DOMAIN|ALL)
./scripts/secman manage-user-mappings list --type AWS --format csv --output aws-mappings.csv
./scripts/secman manage-user-mappings list --send-email --dry-run     # preview ADMIN/REPORT recipients
./scripts/secman manage-user-mappings list --send-email --verbose     # dispatch with per-recipient status

# add
./scripts/secman manage-user-mappings add-aws    --email u@x --aws-account-id 123456789012
./scripts/secman manage-user-mappings add-domain --email u@x --domain CORP.X.COM

# import (CSV/JSON, --dry-run validates without persisting)
./scripts/secman manage-user-mappings import --file mappings.csv  --format csv  --dry-run
./scripts/secman manage-user-mappings import --file mappings.json --format json

# inspect S3 input without importing it
./scripts/secman manage-user-mappings list-bucket --bucket mappings --prefix accounts/
./scripts/secman manage-user-mappings download-parse --bucket mappings --key accounts.json

# link AWS accounts to the workgroup named after their display name
./scripts/secman manage-user-mappings link-workgroups --dry-run
./scripts/secman manage-user-mappings link-workgroups

# remove
./scripts/secman manage-user-mappings remove --id 42
```

#### `display_name` → workgroup linking

An account whose display name is `DevOps-x` belongs to the workgroup `aws-DevOps-x`.
`import` links every account the file names; `link-workgroups` links from what is
already stored, for everything an import did not cover.

| Source | Field |
|---|---|
| Cloud Custodian JSON | `display_name` on each `accounts[]` entry |
| CLI CSV | optional 4th column `display_name` (AWS_ACCOUNT rows only) |

Matching is exact on `"aws-" + display_name`, case-insensitive. A missing workgroup is
**created**; a display name that cannot be a workgroup name (`_`, `.`, `/`, or over 100
characters with the prefix) is reported as an error and nothing is created. Accounts
already linked are reported as such and never affect the exit status. Full rules,
including what happens to renamed accounts: `docs/AWS_ACCOUNT_WORKGROUP_LINKING.md`.

```bash
# preview both halves without changing anything
./scripts/secman manage-user-mappings import -f accounts.json --dry-run
./scripts/secman manage-user-mappings link-workgroups --dry-run
```

**`link-workgroups` exit codes:** `0` success (accounts already linked are **not**
failures), `1` one or more accounts could not be linked, `4` nothing failed but
workgroups remain disabled/incomplete (no owner, no members, owner conflict). `import`
and `import-s3` use the same `4`; see `docs/AWS_ACCOUNT_WORKGROUP_LINKING.md` §Reading the result.

#### `list --send-email` (Feature 085)

Recipients: every `ADMIN`+`REPORT` user with a non-empty email (matches `send-admin-summary`). Always writes a row to `user_mapping_statistics_log`. Exit codes:

| Code | Meaning |
|---|---|
| 0 | OK / dry-run / `list` without `--send-email` |
| 1 | generic error, or `--dry-run` used without `--send-email` |
| 2 | not authorized (invoker not ADMIN) |
| 3 | no eligible recipients |
| 4 | partial failure (≥1 sent, ≥1 failed) |
| 5 | full failure (0 sent, ≥1 attempted) |

#### Import file formats

CSV (header required, case-insensitive):
```csv
email,awsAccountId,domain
user1@example.com,123456789012,
user2@example.com,,corp.example.com
```

JSON:
```json
[ {"email":"user1@example.com","awsAccountId":"123456789012"},
  {"email":"user2@example.com","domain":"corp.example.com"} ]
```

Validation: email `user@domain.tld` 3–255 chars; AWS account exactly 12 digits; domain alphanumeric `.`/`-`. At least one of `awsAccountId`/`domain` per entry. Output summarizes `Created (active|pending)`, `Skipped`, `Errors`.

#### import / import-s3 --createnotify (saved onboarding policy)

Opt-in notification when the import introduces AWS account IDs not previously present in any mapping. Requires `ADMIN`.

```bash
./scripts/secman manage-user-mappings import \
  --file mappings.csv \
  --createnotify \
  --notify-address ops@corp.com
```

| Option | Default | Notes |
|---|---|---|
| `--createnotify` / `--notify-new-accounts` | false | For new accounts, run the policy saved in AWS Account Onboarding: welcome email (default) or direct risk assessment. |
| `--notify-address <email>` | — | Optional operator recipient for an additional import-summary email. |

**Behavior:**

- `--createnotify` contacts the owners mapped to each brand-new account using the saved backend policy. An account is new only when its ID was absent from all existing mappings before the import. No flag means no automatic owner notification.
- If supplied, `--notify-address` receives an additional summary only when new accounts were imported. Explicit `--onboarding-mode` or legacy `--start-risk-assessment` overrides the saved policy for that invocation.
- The optional summary subject is `New AWS accounts imported into SecMan`. Owner welcome subject/body are configured in the web UI.
- `--dry-run --createnotify` reports which accounts would trigger notification (if any) but sends no email.
- Notification requires the bulk endpoint (`POST /api/user-mappings/bulk`); the CLI fails when it is unavailable rather than silently importing without the requested notification.
- The import runs as a backend job: the CLI calls `POST /api/user-mappings/bulk/jobs` (202 + `jobId`) and polls `GET /api/user-mappings/bulk/jobs/{jobId}/status` every 3 s (up to 60 min) until `COMPLETED` (whose `result` is exactly what the synchronous `POST /api/user-mappings/bulk` returns) or `FAILED`. No load balancer or proxy idle timeout applies to a long import. Up to 5 consecutive failed polls (e.g. a proxy 502/504) are tolerated. A backend without the job endpoint (404) is called synchronously as before. A second import while one runs gets 409. Job state is in memory: after a backend restart mid-job the poll returns 404 and the CLI asks you to re-run, which is safe because the import is idempotent.

**Exit codes:**

| Code | Meaning |
|---|---|
| 0 | OK (import succeeded, email sent if notification triggered, or dry-run) |
| 1 | Partial failure (mappings saved, but email send failed) |
| 2 | Invalid arguments, such as an explicitly blank summary address. |

#### import --start-risk-assessment (auto risk assessment for new AWS accounts)

Opt-in: for the owner of **every brand-new AWS account** introduced by the
import (an account ID present in no existing mapping), a risk assessment is
started automatically. Also available on `import-s3` with identical options.
Requires `ADMIN`.

```bash
./scripts/secman manage-user-mappings import \
  --file mappings.csv \
  --start-risk-assessment \
  --risk-usecase "Cloud Onboarding" \
  --risk-deadline-days 7
```

| Option | Default | Notes |
|---|---|---|
| `--start-risk-assessment` | false | opt-in; one assessment per (new account, mapped owner email) pair |
| `--risk-usecase <name>` | — | **required when `--start-risk-assessment` is set**; name of an existing use case the assessment is scoped to (case-insensitive match) |
| `--risk-deadline-days <n>` | 7 | days from today until the assessment deadline (`endDate`); must be between 1 and 3650 |

Without `--start-risk-assessment` the mappings import exactly as before and
**nothing** is started — no assessment, no `AWS_ACCOUNT` asset, no owner mail.
Passing `--risk-usecase` on its own does nothing and the CLI says so.

**The standard the assessment is measured against** is the current version of the
security requirements — the single **ACTIVE release**. Each assessment is pinned to
it (`lockedRelease`), and its questionnaire is that release's frozen requirement
snapshots tagged with `--risk-usecase`. Importing more requirements while the
assessment is open therefore cannot change the questions already asked. No flag
selects the version: it is always the ACTIVE release, resolved once per import so
every account in one run is measured against the same version. Full semantics:
`docs/AWS_ACCOUNT_RISK_ASSESSMENT.md`.

**Behavior:**

- Validation is fail-fast (HTTP 400 → exit 2 before anything is imported): the
  use case must exist, the deadline must be between 1 and 3650 days
  (10 years — beyond that the `endDate` leaves the SQL `DATE` range and the
  failure would land per account *after* the mappings had committed), at least one user with
  the **SECCHAMPION** role must exist — the assessor is picked from the
  SECCHAMPION users (round-robin, so any SECCHAMPION can be the assessor and
  load spreads evenly) — **and an ACTIVE release must exist that contains at
  least one requirement tagged with the use case**, so no owner is ever sent an
  empty questionnaire.
- The assessment basis is an asset representing the AWS account (name
  `AWS Account <id>`, type `AWS_ACCOUNT`, `cloudAccountId` = account ID, owner =
  the mapped email); it is reused when it already exists, created otherwise.
- The owner is set as respondent (when a user account with that email exists)
  and is notified by email that the assessment was started, naming use case,
  requirements version, assessor and deadline.
- Per-account output lines name the pinned version, e.g.
  `✅ 111111111111  alice@corp.com  ->  assessment #1000, assessor champ@corp.com, due 2026-08-09, requirements 2.3.0 (12 requirement(s))`.
- **Reminders:** the owner automatically receives reminder emails **2 days and
  1 day before the deadline** (daily backend job at 08:15; each reminder is
  sent exactly once, tracked in `aws_account_risk_assessment`; only open
  assessments with status `STARTED` are reminded).
- `--dry-run` reports how many assessments would be started but creates nothing.
- Assessments are started **after** the mapping import commits — a failure
  while starting an assessment never rolls back imported mappings; per-account
  failures are listed in the output and exit code 1 is returned.
- A pair that already has an **open** assessment is reported as a skip, not a
  failure: `⏭️  111111111111  alice@corp.com: skipped — an open risk assessment
  (id=1000) already exists for this account/owner`. It does not affect the exit
  code and does not re-send the owner mail. (Reachable when the mapping row was
  deleted and the account is re-imported while its assessment is still open; a
  plain re-import never gets that far, because the account is no longer new.)

**Exit codes:** `0` OK / dry-run / assessments skipped as already open · `1` mappings saved but ≥ 1 assessment failed to start · `2` invalid arguments (missing/unknown `--risk-usecase`, deadline outside 1..3650, no SECCHAMPION user, no ACTIVE release, or the ACTIVE release has no requirements for the use case).

Inspect what an import produced with the MCP tool `list_aws_account_risk_assessments`.

#### import --onboarding-mode (welcome mail, direct or guided assessment)

`--start-risk-assessment` above asks the *operator* which use case applies.
`--onboarding-mode` adds two alternatives, including one that asks the person who
actually knows — the account owner. Full reference and worked examples for every
combination: `docs/ACCOUNT_ONBOARDING.md`.

```bash
# Welcome mail only
./scripts/secman manage-user-mappings import -f mappings.csv \
    --onboarding-mode WELCOME_ONLY

# Welcome mail + an assessment you scope yourself
./scripts/secman manage-user-mappings import -f mappings.csv \
    --onboarding-mode DIRECT --risk-usecase "Cloud Onboarding" --risk-deadline-days 14

# Welcome mail + a one-time link; the owner's answers decide the scope
./scripts/secman manage-user-mappings import -f mappings.csv \
    --onboarding-mode GUIDED --questionnaire-expiry-days 21
```

| Flag | Default | Notes |
|---|---|---|
| `--onboarding-mode <WELCOME_ONLY\|DIRECT\|GUIDED>` | none | Nothing is sent when omitted. |
| `--welcome-email` / `--no-welcome-email` | on with a mode, off without | Forces the welcome mail either way. |
| `--questionnaire-expiry-days <n>` | 14 | How long the GUIDED link stays valid. 1..90. Ignored (with a warning) in the other modes. |

**`--start-risk-assessment` on its own is unchanged.** It resolves to `DIRECT` and
sends **no** welcome mail — byte-identical to the behaviour before onboarding modes
existed, which is what the `extensions/` clients and the existing E2E drivers rely
on. Naming a mode explicitly is what opts into the welcome mail.

Combining `--start-risk-assessment` with `--onboarding-mode WELCOME_ONLY` or
`GUIDED` is **rejected** (exit 2) rather than guessed: honouring either half would
silently do something you did not ask for.

A GUIDED import mints a one-time link and sends it. It does **not** create an
assessment — that happens when the owner submits, scoped to the union of the use
cases every matching rule contributes. The link is never printed by the CLI, never
returned by an API, and never minted by a dry run; it exists only in the mail.

Sample output:

```
Onboarding: GUIDED (welcome mail + guided assessment)
  Link expiry: 21 day(s)
  Deadline:    7 day(s) after the owner submits
  Welcome:     yes

Onboarding (3):
  ✉️  111111111111  alice@corp.com  ->  welcome mail sent
  🔗  222222222222  bob@corp.com    ->  questionnaire invite #12, expires 2026-09-01 09:14
  ⏭️   333333333333  dave@corp.com   ->  skipped — a pending questionnaire invite (id=9) already exists
```

`--dry-run` prints `DRY-RUN — nothing persisted, nothing sent, no invite token
minted.` followed by the would-do lines and, for GUIDED, the full rule matrix:

```
Rule matrix that would apply:
  [1] "Production workload"  environment=production AND customer-data=yes  ->  Cloud Baseline, Data Protection
  [*] default fallback       (no rule matched)                             ->  Cloud Baseline
Reachable use cases: 3  ->  9 requirement(s) in ACTIVE release 2.1.0
```

**Exit codes:** `0` OK / dry-run / pairs skipped as already onboarded · `1` mappings saved but ≥ 1 pair failed to onboard · `2` invalid arguments (an incompatible flag combination, `--risk-usecase` on a non-DIRECT mode, `--questionnaire-expiry-days` outside 1..90, or any of the `--start-risk-assessment` rejections above).

#### `simulate-onboarding` — rehearse against an account that does not exist

Runs the whole onboarding path against an AWS account id and email address you
supply, calling *exactly* what a real import calls. Use it to see the welcome mail,
or to walk the guided questionnaire yourself, without waiting for a real account to
turn up. Requires ADMIN or SECCHAMPION.

```bash
# Preview without sending
./scripts/secman manage-user-mappings simulate-onboarding \
    --aws-account-id 999999999999 --owner-email you@example.com \
    --mode GUIDED --dry-run

# Actually mail yourself a questionnaire link and click it
./scripts/secman manage-user-mappings simulate-onboarding \
    --aws-account-id 999999999999 --owner-email you@example.com --mode GUIDED
```

| Flag | Default | Notes |
|---|---|---|
| `--aws-account-id <12 digits>` | — | Required. May be fictitious. |
| `--owner-email <address>` | — | Required. Without `--dry-run` this address really receives mail. |
| `--mode <WELCOME_ONLY\|DIRECT\|GUIDED>` | — | Supply this or `--use-default-settings`. |
| `--use-default-settings` | off | Use the mode, use case, deadline and welcome content saved in the UI. Cannot be combined with `--mode` or onboarding overrides. |
| `--risk-usecase <name>` | — | Required for `DIRECT`, rejected otherwise. |
| `--risk-deadline-days <n>` | 7 | 1..3650. |
| `--questionnaire-expiry-days <n>` | 14 | 1..90. |
| `--welcome-email` / `--no-welcome-email` | on | |
| `--dry-run` | off | Persists nothing, sends nothing, mints no token. |

Without `--dry-run` the command opens with a warning naming the recipient. Every
simulated mail carries a line saying it is a test and naming the actor who sent it,
and the invite is stamped `simulated` so the rows are identifiable. Rate limited to
20 live simulations per actor per hour.

**Exit codes:** `0` OK (a skip is not a failure) · `1` onboarding failed · `2` invalid arguments.

For a manual rehearsal requiring only an email address, run
`./scripts/test-account-onboarding.sh you@example.com`. It builds the CLI, generates a
simulated account ID, and sends using the saved backend policy. See
[assessment and onboarding setup](RISK_ASSESSMENT_SETUP.md) for expected outcomes.

#### S3 subcommands

All three `*-s3` commands share AWS options: `--aws-region`, `--aws-profile`, `--aws-access-key-id`, `--aws-secret-access-key`, `--aws-session-token`, `--endpoint-url` (also `AWS_ENDPOINT_URL`, used for S3Mock/MinIO/LocalStack). 10 MB hard size limit. Default credential chain: env → `~/.aws/credentials` → IAM role → SSO.

- **`import-s3`** — download AND POST to backend. Bucket/key from `--bucket`/`--key` or, when omitted, the `AWS_ACCOUNT_BUCKET_NAME` / `AWS_ACCOUNT_BUCKET_KEY_NAME` env vars (flags take priority). Needs `s3:GetObject` (also used for the HeadObject pre-download size check). Supports `--createnotify` / `--notify-new-accounts` / `--notify-address`, `--start-risk-assessment` / `--risk-usecase` / `--risk-deadline-days` and the `--onboarding-mode` / `--welcome-email` / `--questionnaire-expiry-days` set exactly like `import` (see above). Exit codes: `0` ok / `1` partial / `2` fatal S3/config / `3` unexpected. Detailed flags: `docs/S3_USER_MAPPING_IMPORT.md`.
- **`download-s3`** — download only, no backend contact. `--bucket -b`, `--key -k`, `--output -o` required; `--force -f` to overwrite; `--quiet -q` (success/error stays on stderr). Parent dir must exist; verbatim copy.
- **`print-s3`** — download + parse + print to stdout (temp file deleted). `--type AWS|DOMAIN|ALL` (default `AWS`); `--format TABLE|JSON|CSV`; `--file-format CSV|JSON|AUTO`; `--show-errors` to print parse errors to stderr; `--quiet` suppresses banner+summary (still on stderr). **stdout = mappings only**, safe to pipe through `diff`/`jq`/`awk`.

### `add-vulnerability`

Manual upsert. Auto-creates asset if hostname missing (`type=SERVER`, `owner=CLI-IMPORT`). Same `(asset, cve)` updates instead of duplicating.

```bash
./scripts/secman add-vulnerability --hostname web-01 --cve CVE-2024-1234 \
  --criticality HIGH --days-open 30 --username admin --password ***
```

| Option | Default | Notes |
|---|---|---|
| `--hostname`, `--cve`, `--criticality` (`CRITICAL|HIGH|MEDIUM|LOW`), `--username`, `--password` | required | |
| `--days-open` | 0 | |
| `--backend-url` | `http://localhost:8080` | |
| `--verbose` | false | |

Exit codes: `0` ok, `1` validation/auth error, `2` connection error.

### `manage-workgroups`

Subcommands: `list`, `assign-assets`, `remove-assets`.

For assignments derived from member-email AWS ownership, use
[`./scripts/sync-workgroup-assets.sh [--dry-run]`](WORKGROUP_ASSET_SYNC.md).
For account display-name matching to `aws-<display name>`, use
[`manage-user-mappings link-workgroups`](AWS_ACCOUNT_WORKGROUP_LINKING.md).

```bash
./scripts/secman manage-workgroups list                          # list workgroups
./scripts/secman manage-workgroups list --workgroup Production   # assets in WG
./scripts/secman manage-workgroups list --search-assets "ip-10-*"

./scripts/secman manage-workgroups assign-assets --workgroup Production \
  --pattern "*prod*" --type SERVER --admin-user admin@x

./scripts/secman manage-workgroups assign-assets --workgroup Production --ids 1,2,3 \
  --admin-user admin@x

./scripts/secman manage-workgroups assign-assets --workgroup Production --pattern "*" --dry-run
./scripts/secman manage-workgroups remove-assets --workgroup Test --pattern "*test*" --admin-user admin@x
./scripts/secman manage-workgroups remove-assets --workgroup Test --all              --admin-user admin@x
./scripts/secman manage-workgroups list --format JSON
```

Wildcards: `*` (any), `?` (single char), `*foo*` (contains).

### `send-admin-summary` — system statistics email

Sends a summary email to all users with the `ADMIN` or `REPORT` role. The email includes total user, asset, and vulnerability counts, the top-10 most-affected servers, and the top-10 most-affected products. Statistics are fetched from `GET /api/cli/admin-summary/statistics` and the email is dispatched via `POST /api/cli/admin-summary/send`. Requires `ADMIN`.

```bash
./scripts/secman send-admin-summary --dry-run          # preview recipients, no emails sent
./scripts/secman send-admin-summary --verbose          # show per-recipient delivery status
```

| Option | Default | Notes |
|---|---|---|
| `--dry-run` | false | preview planned recipients and statistics without sending |
| `--verbose` / `-v` | false | show per-recipient SUCCESS / FAILED status |
| `--username` / `--password` | env | `SECMAN_ADMIN_NAME` / `SECMAN_ADMIN_PASS` |
| `--backend-url` | env | `SECMAN_HOST` / `SECMAN_BACKEND_URL`, then `http://localhost:8080` |

Exit codes: `0` success or dry-run, `1` partial or total failure.

### `send-account-finding-age-report` — longest-open findings by AWS account email

Emails the top AWS accounts ranked by the age of their oldest still-open, non-excepted vulnerability. Statistics are fetched and the email dispatched via `POST /api/cli/account-finding-age-report/send`. Requires `ADMIN`. Recipients are all users with the `ADMIN` role only — deliberately **not** `REPORT` users, unlike `send-admin-summary`.

```bash
./scripts/secman send-account-finding-age-report --dry-run          # preview recipients, no emails sent
./scripts/secman send-account-finding-age-report --limit 20         # report on the top 20 accounts
./scripts/secman send-account-finding-age-report --verbose          # show per-recipient delivery status
```

| Option | Default | Notes |
|---|---|---|
| `--limit` | `10` | number of accounts to include in the report (1-50) |
| `--dry-run` | false | preview planned recipients without sending |
| `--verbose` / `-v` | false | show per-recipient SUCCESS / FAILED status |
| `--username` / `--password` | env | `SECMAN_ADMIN_NAME` / `SECMAN_ADMIN_PASS` |
| `--backend-url` | env | `SECMAN_HOST` / `SECMAN_BACKEND_URL`, then `http://localhost:8080` |

Prints an explicit "No accounts with open findings - nothing to send" line when the report is empty. Exit codes: `0` success or dry-run, `2` on failure (auth, no ADMIN recipients, or partial/total send failure).

### `crowdstrike-last-import` — last CrowdStrike import metadata

Displays the timestamp and counters of the most recent CrowdStrike vulnerability import. Reads `GET /api/crowdstrike/servers/import/latest`. Useful in cron health-checks and post-import audits.

```bash
./scripts/secman crowdstrike-last-import
./scripts/secman crowdstrike-last-import --format json
./scripts/secman crowdstrike-last-import --verbose
```

| Option | Default | Notes |
|---|---|---|
| `--format` | `text` | `text` (human-readable table) or `json` (raw API response) |
| `--insecure` | false | accept self-signed TLS; equivalent to `SECMAN_INSECURE=true` |
| `--verbose` / `-v` | false | print backend URL and username to stderr before the request |
| `--username` / `--password` | env | `SECMAN_ADMIN_NAME` / `SECMAN_ADMIN_PASS` |
| `--backend-url` | env | `SECMAN_HOST` / `SECMAN_BACKEND_URL`, then `http://localhost:8080` |

When no import has ever run, outputs `Last CrowdStrike import: never`. Exit code `1` on auth or connection error.

### `add-requirement` — create a security requirement

Creates a single security requirement via `POST /api/requirements`. Requires `ADMIN`.

```bash
./scripts/secman add-requirement --shortreq "All passwords must be ≥ 12 characters"
./scripts/secman add-requirement \
  --shortreq "MFA required for admin access" \
  --chapter "Authentication" \
  --norm "ISO 27001" \
  --details "Use TOTP or hardware tokens" \
  --motivation "Reduces risk of credential compromise" \
  --example "Google Authenticator, YubiKey"
```

| Option | Default | Notes |
|---|---|---|
| `--shortreq` / `-s` | **required** | brief requirement text |
| `--chapter` / `-c` | — | grouping category (e.g. `Authentication`) |
| `--details` / `-d` | — | extended description |
| `--motivation` / `-m` | — | rationale for the requirement |
| `--example` / `-e` | — | sample implementation |
| `--norm` / `-n` | — | regulatory reference (e.g. `ISO 27001`, `GDPR`) |
| `--usecase` | — | use-case description |
| `--verbose` / `-v` | false | print field values before sending |
| `--username` / `--password` | env | `SECMAN_ADMIN_NAME` / `SECMAN_ADMIN_PASS` |
| `--backend-url` | `http://localhost:8080` | backend API URL |

On success, prints the new requirement's ID. Exit codes: `0` created, `1` validation / auth error.

### `export-requirements` — export requirements to file

Downloads all requirements from the backend and writes them to a local Excel (`.xlsx`) or Word (`.docx`) file. Requires `ADMIN`.

```bash
./scripts/secman export-requirements --format xlsx
./scripts/secman export-requirements --format docx --output /reports/reqs.docx
./scripts/secman export-requirements --format xlsx --output export.xlsx --verbose
```

| Option | Default | Notes |
|---|---|---|
| `--format` / `-f` | **required** | `xlsx` (Excel) or `docx` (Word) |
| `--output` / `-o` | auto | output path; defaults to `requirements_export_YYYYMMDD_HHmmss.{format}` in the current directory |
| `--verbose` / `-v` | false | print format, resolved output path, and backend URL |
| `--username` / `--password` | env | `SECMAN_ADMIN_NAME` / `SECMAN_ADMIN_PASS` |
| `--backend-url` | `http://localhost:8080` | backend API URL |

Exit codes: `0` written, `1` auth / export error, `1` if the output directory does not exist.

### `delete-all-requirements` — permanently delete all requirements

**Destructive.** Deletes every requirement in the database. Cannot be undone. Always pass `--confirm` explicitly — this is a safety guard against accidental invocation. Requires `ADMIN`.

```bash
./scripts/secman delete-all-requirements --confirm
./scripts/secman delete-all-requirements --confirm --verbose
```

| Option | Default | Notes |
|---|---|---|
| `--confirm` | **required** | explicit confirmation flag; the command refuses to run without it |
| `--verbose` / `-v` | false | print backend URL before the request |
| `--username` / `--password` | env | `SECMAN_ADMIN_NAME` / `SECMAN_ADMIN_PASS` |
| `--backend-url` | `http://localhost:8080` | backend API URL |

Exit codes: `0` deleted, `1` auth or backend error.

### `deduplicate-vulnerabilities` — remove duplicate vulnerability rows

Scans all assets and removes vulnerability records where the same `(CVE ID, product)` pair appears more than once on the same asset. The oldest row (lowest primary key) is kept. Idempotent; safe to run multiple times. Requires `ADMIN`.

```bash
./scripts/secman deduplicate-vulnerabilities
./scripts/secman deduplicate-vulnerabilities --verbose    # show per-asset CVE details
./scripts/secman deduplicate-vulnerabilities --backend-url https://prod:8080
```

| Option | Default | Notes |
|---|---|---|
| `--verbose` / `-v` | false | print per-asset details: asset ID, name, removed count, affected CVEs |
| `--username` / `--password` | env | `SECMAN_ADMIN_NAME` / `SECMAN_ADMIN_PASS` |
| `--backend-url` | `http://localhost:8080` | backend API URL |

Exit codes: `0` success (prints `No duplicate vulnerabilities found` when clean), `1` backend / auth error, `2` connection error.

### `port-scan` — nmap scan of internet-facing assets

Fetches assets whose `networkZone` is `EXTERNAL` or `DMZ` and that have an IP address, runs `nmap` against each, then uploads the XML results to `POST /api/scan/upload-nmap`. Requires `nmap` on `PATH` (or `--nmap-path`). Requires `ADMIN` role on the backend.

```bash
./scripts/secman port-scan --dry-run                        # list targets only, no nmap
./scripts/secman port-scan --targets "web-*" --ports 80,443
./scripts/secman port-scan --nmap-args "-sV -T3" --output-dir /var/log/secman/scans
```

| Option | Default | Notes |
|---|---|---|
| `--nmap-path` | `nmap` | path to the nmap binary |
| `--nmap-args` | `-sV -T4` | additional nmap flags passed verbatim |
| `--ports` / `-p` | nmap default top 1000 | port range, e.g. `80,443` or `1-1024` |
| `--targets` | all EXTERNAL/DMZ assets | filter asset names by pattern (supports `*`) |
| `--dry-run` | false | print the nmap commands that would be run without executing them |
| `--output-dir` | temp dir | directory to save XML result files; created if absent |
| `--verbose` / `-v` | false | print nmap stderr and per-upload status |
| `--username` / `--password` | env | `SECMAN_ADMIN_NAME` / `SECMAN_ADMIN_PASS` |
| `--backend-url` | env | `SECMAN_HOST` / `SECMAN_BACKEND_URL`, then `http://localhost:8080` |

Exit codes: `0` all scans uploaded, `1` ≥1 scan failed or upload failed.

Install nmap if missing:
```bash
sudo apt install nmap      # Debian/Ubuntu
brew install nmap          # macOS
sudo yum install nmap      # RHEL/CentOS
```

### `send-application-register-reminders` — application register overdue reminders

Emails each overdue application register entry's business owner and application manager when `Last quality check` is older than the threshold (or unset). Default threshold: 365 days. Calls `POST /api/cli/application-register/reminders/send`. Requires `ADMIN`.

```bash
./scripts/secman send-application-register-reminders --dry-run
./scripts/secman send-application-register-reminders --days 180 --verbose
```

| Option | Default | Notes |
|---|---|---|
| `--days` | 365 | entries not reviewed within this many days are overdue |
| `--dry-run` | false | preview overdue entries and recipients without sending |
| `--verbose` / `-v` | false | detailed per-recipient output |
| `--username` / `--password` | env | `SECMAN_ADMIN_NAME` / `SECMAN_ADMIN_PASS` |
| `--backend-url` | env | `SECMAN_HOST` / `SECMAN_BACKEND_URL`, then `http://localhost:8080` |

### `asset-match-clear` — reconcile AWS assets against S3 snapshot

See `docs/CLI_ASSET_MATCH_CLEAR.md` for the full reference. Quick summary:

Compares `Asset.cloudInstanceId` (case-insensitive) in SecMan against a JSON resource snapshot stored in S3. Deletes SecMan assets whose `cloudInstanceId` is absent from the snapshot, scoped strictly to the `accountId`s present in the snapshot (partial-snapshot safe). A 25% safety brake prevents mass deletion.

```bash
./scripts/secman asset-match-clear --dry-run                        # preview, no deletions
./scripts/secman asset-match-clear --bucket my-bucket --key snap.json
./scripts/secman asset-match-clear --max-delete-percent 0           # disable safety brake
```

Key options: `--bucket`, `--key`, `--dry-run`, `--strict`, `--check`, `--check-fix`, `--max-delete-percent` (default 25), `--save` (dump snapshot to `/tmp/asset.json`), standard AWS credential flags. Full option table: `docs/CLI_ASSET_MATCH_CLEAR.md`.

## Cron

Wrapper template at `/opt/secman/bin/cron-query-servers.sh`:

```bash
#!/usr/bin/env bash
set -Eeuo pipefail
JAR=/opt/secman/bin/secman-cli.jar
LOG=/opt/secman/logs/cronjob.log
LOCK=/var/lock/secman-cli.lock

[ -e "$LOCK" ] && { echo "[$(date -Is)] another run in progress"; exit 0; }
trap "rm -f $LOCK" EXIT
touch "$LOCK"

source /opt/secman/config/credentials.conf
java -jar "$JAR" query servers --severity HIGH,CRITICAL --min-days-open 1 --save \
  --username "$SECMAN_ADMIN_NAME" --password "$SECMAN_ADMIN_PASS" 2>&1 | tee -a "$LOG"
```

`crontab -e` examples:
```cron
PATH=/usr/bin:/bin:/usr/local/bin:/usr/lib/jvm/java-25-amazon-corretto/bin
JAVA_HOME=/usr/lib/jvm/java-25-amazon-corretto

0 2 * * *          /opt/secman/bin/cron-query-servers.sh >> /opt/secman/logs/cronjob.log 2>&1
0 9-17 * * 1-5     /opt/secman/bin/cron-query-servers.sh
0 4 * * 0          /opt/secman/bin/secman delete-asset-not-seen 90 --dry-run >> /opt/secman/logs/stale-assets.log 2>&1
*/10 * * * *       TELEGRAM_BOT_TOKEN=… TELEGRAM_CHAT_ID=… \
                   /opt/secman/src/clinotify/check_crowdstrike_checkin.py \
                   --url https://secman.example.com --max-age-minutes 120
```

Log rotation `/etc/logrotate.d/secman-cli`:
```
/opt/secman/logs/*.log { daily rotate 30 compress delaycompress missingok notifempty create 0644 secman secman }
```

## AWS integration

### Secrets Manager

```bash
SECRETS=$(aws secretsmanager get-secret-value --secret-id secman/crowdstrike --query SecretString --output text)
export FALCON_CLIENT_ID=$(jq -r .client_id     <<<"$SECRETS")
export FALCON_CLIENT_SECRET=$(jq -r .client_secret <<<"$SECRETS")
export SECMAN_ADMIN_NAME=$(jq -r .username        <<<"$SECRETS")
export SECMAN_ADMIN_PASS=$(jq -r .password        <<<"$SECRETS")
java -jar /opt/secman/bin/secman-cli.jar "$@"
```
IAM: `secretsmanager:GetSecretValue` on `arn:aws:secretsmanager:…:secret:secman/*`.

### CloudWatch Logs

`/opt/aws/amazon-cloudwatch-agent/etc/config.json`:
```json
{ "logs": { "logs_collected": { "files": { "collect_list": [
  { "file_path":"/opt/secman/logs/cronjob.log",
    "log_group_name":"/secman/cli/cronjob",
    "log_stream_name":"{instance_id}",
    "retention_in_days":30 }
]}}}}
```
Activate: `amazon-cloudwatch-agent-ctl -a fetch-config -m ec2 -s -c file:/opt/aws/amazon-cloudwatch-agent/etc/config.json`.

## Troubleshooting

| Symptom | Fix |
|---|---|
| `Command not found` in cron | add `PATH`, `JAVA_HOME` to crontab |
| `Credentials not found` | check format (no spaces around `=`); `chmod 600` the file |
| CrowdStrike `401 Unauthorized` | verify client/secret + region (`api.us-2.crowdstrike.com`, `api.eu-1…`, `api.laggar.gcw…`) and required scopes |
| Out of memory | `java -Xmx1g -jar secman-cli.jar …` |

Health-monitor sketch:
```bash
LAST=$(grep "Completed Successfully" /opt/secman/logs/cronjob.log | tail -1 | awk '{print $1, $2}')
EPOCH=$(date -d "$LAST" +%s 2>/dev/null || echo 0)
[ $(( ($(date +%s) - EPOCH) / 3600 )) -gt 24 ] && exit 1 || exit 0
```

CLI command-specific reference docs: `src/cli/src/main/resources/cli-docs/{USER_MAPPING,WORKGROUP,ADD_VULNERABILITY}_COMMANDS.md`.

### AWS owner welcome-mail outcomes

Mapping imports preserve `--onboarding-mode`, `--welcome-email`,
`--start-risk-assessment`, and their existing defaults. Explicit onboarding modes
request welcome mail by default; `--welcome-email=false` suppresses it in
all modes, including WELCOME_ONLY. Legacy assessment-start alone sends no
additional welcome message. Dry run shows `WOULD_SEND` without contacting SMTP.

JSON output adds `onboarding[].welcomeEmail` with `requested`, `status`,
`notificationId`, `retryable`, and sanitized `errorCode`. Text output names the
status and notification id for each owner. `SENT` indicates SMTP acceptance;
`FAILED` does not undo a successful mapping import. `PENDING` may mean delivery
is uncertain and is deliberately not automatically retried. Created assessments
and welcome delivery are separate outcomes.

For a retained FAILED record, an ADMIN can retry in Account onboarding or with
MCP `retry_owner_mail_notification`. There is no new CLI retry switch. Records
older than 90 days lose recipient metadata and are no longer retryable.

## Current asset visibility

See [Current asset inventory](CURRENT_ASSETS.md) for observation sources, cache expiry, and the boundary between current and stored records.


## Welcome every owner of a newly discovered AWS account

```bash
./scripts/secman manage-user-mappings import --file mappings.csv \
  --onboarding-mode WELCOME_ONLY --dry-run
./scripts/secman manage-user-mappings import --file mappings.csv \
  --onboarding-mode WELCOME_ONLY
# Same options for an S3 mapping upload (bucket/key from AWS_ACCOUNT_* env vars):
./scripts/secman manage-user-mappings import-s3 \
  --onboarding-mode WELCOME_ONLY --dry-run
```

ADMIN access and an active email provider are required for live delivery. The
existing welcome template is configured in Account Onboarding. Each distinct
mapped owner of a newly discovered AWS account is eligible; adding an owner to a
known account does not trigger this event. Dry run saves nothing and contacts no
mail provider. FAILED or uncertain PENDING welcome delivery exits with code 1,
even if mappings were saved. Inspect the notification before retrying.

See [recipient rules, template setup, delivery statuses, and retries](ACCOUNT_ONBOARDING.md#welcome-every-owner-of-a-newly-discovered-aws-account).
Both `import --help` and `import-s3 --help` include welcome-only preview examples.

### One welcome email per owner per import

Welcome mail is grouped by trimmed, case-insensitive owner email within each
import. One message lists all that owner's newly discovered accounts; a later
import with additional new accounts may send another welcome. Dry runs print
one `MAIL` line per recipient and the complete account list. Retries use the same
grouped notification. Assessment and questionnaire messages stay account-specific.
See [the complete welcome-mail contract](ACCOUNT_ONBOARDING.md#one-welcome-email-per-owner-per-import)
for template placeholders, delivery status, and retry rules.

### Send one test welcome email

Use `--test-email ADDRESS` with `--onboarding-mode WELCOME_ONLY` to send one
sample of the configured welcome email without importing any mappings:

```bash
./scripts/secman manage-user-mappings import-s3 \
  --bucket example-accounts --key accounts.json \
  --onboarding-mode WELCOME_ONLY --test-email person@example.com
# Local CSV and JSON files support the same option:
./scripts/secman manage-user-mappings import --file mappings.csv \
  --onboarding-mode WELCOME_ONLY --test-email person@example.com
```

The first normalized owner alphabetically in the validated file supplies the
sample; its distinct account IDs are sorted and grouped in one message. Only
the supplied test recipient receives it, with `[TEST]` in the subject and an
administrator notice in both bodies. Known accounts can be sampled too.
No mappings, assessments, questionnaire tokens, or production welcome-delivery
records are created or changed. No valid AWS group means no email is sent.
Files must be nonempty and at most 10MB; the sampled group is limited to 200
accounts. Validation errors refuse the send instead of sampling a partial file.

Remove `--dry-run` when using `--test-email`: the combination is rejected so a
dry run continues to guarantee no email. Assessment modes, `--start-risk-assessment`,
`--no-welcome-email`, `--createnotify`, `--notify-address`, and `--risk-usecase`
cannot be combined with the test option. The S3 statistics flag `--send-email`
is also incompatible. ADMIN access is required; test sends
share the existing simulation rate limit. `SENT` confirms SMTP acceptance, not
inbox delivery. Failed or uncertain delivery returns a nonzero exit code and
is never automatically retried.

The CLI calls `POST /api/account-onboarding/welcome-test` with `recipient` and
`accountIds`. This dedicated route returns 404 on an older backend rather than
silently sending a single-account simulation. Deploy/restart the updated backend
before using the option. Existing simulation commands and import behavior are
unchanged when the option is absent.
## Repair legacy CrowdStrike identity bindings

Discover all eligible assets without knowing their IDs or AIDs:

```bash
./scripts/secman reconcile-crowdstrike-identities --all-candidates \
  --reason 'Reconcile legacy Falcon identity bindings'
```

Add `--apply` to commit independently verified repairs. Automatic mode emits JSON
lines with each result and final totals; any unresolved candidate or incomplete
discovery exits 1. `--batch-size 1..100` bounds discovery pages, and `--after-id`
accepts the reported `resumeAfterId` checkpoint after interruption. Default mode
is read-only preview. Manual `--asset-id` / `--expected-aids` cannot be combined
with `--all-candidates`.

`./scripts/secman reconcile-crowdstrike-identities --asset-id <id> --expected-aids <aid1>,<aid2> --reason '<audit reason>'`
previews an ADMIN-only split of independent EC2 devices incorrectly bound to one
unverified legacy asset. Add `--apply` to commit after reviewing the preview.
The backend refetches all devices and applies the complete repair atomically.
Preview checks metadata without downloading Spotlight findings; `findings: null`
with `findingsFetched: false` means the count is unknown. Apply fetches and validates
complete findings. Rejections include a specific `errorCode`, explanation and
affected `aid` when available.

Each repair prints a UUID `requestId` before submission (automatic mode: stdout
JSON line; manual mode: stderr). After a gateway/transport error, the CLI checks
durable status once and reports `UNKNOWN` if no terminal outcome can be confirmed.
It never automatically resubmits a write. Check a saved request ID separately:

```bash
./scripts/secman reconcile-crowdstrike-identities --request-status <request-uuid>
```

This ADMIN-only lookup needs no reason and cannot be combined with repair options.
`RUNNING` may indicate active or interrupted work; inspect backend/audit evidence
before retrying an unconfirmed request. A committed repair has an atomic
`REPAIRED` status. Confirmed `PREVIEWED`/`REPAIRED` or `ALREADY_RESOLVED` lookups exit 0;
other outcomes exit 1.
See [CrowdStrike identity recovery](CROWDSTRIKE_IMPORT.md#repair-independent-ec2-devices-bound-to-one-legacy-asset)
for prerequisites, preservation rules, audit evidence and failure handling.

### Product exceptions across AWS accounts

Build the CLI with `./gradlew :cli:shadowJar`. The batch command uses the backend identity supplied by the credential wrapper. Preview impact before submitting, and keep the same request key if the network drops during submission.

```sh
./scripts/secman exception batch preview --file exception.json --output json
./scripts/secman exception batch submit --preview-id "$preview_id" --request-key "$request_key"
./scripts/secman exception batch show --id "$preview_id" --output json
```

Use a UUID for the request key (for example, save the output of `uuidgen`). Alternatively, use repeated `--account`, `--exact` and `--glob` arguments together with `--through` and `--reason`. Quote wildcard arguments such as `--glob 'SQL Server 202*'`. See the [manifest, matching rules and review walkthrough](PRODUCT_EXCEPTION_BATCHES.md).
