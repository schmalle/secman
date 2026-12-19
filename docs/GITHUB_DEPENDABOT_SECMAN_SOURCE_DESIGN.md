# Technical design: Dependabot ingestion and owner notification in secman_source

Status: **implemented (2026-12-19) — see docs/GITHUB_REPOS.md; this document records the design rationale**. Revision 2 (2026-12-19). Kept in the SecMan
repository so both implementations are reviewed together; the user-facing parts now live in secman_source
`README.md`, `docs/dependabot.md` and `docs/dependabot-architecture.md`. Deviations of the SecMan side are in the
"Implementation notes" of `GITHUB_DEPENDABOT_OWNER_NOTIFICATION_DESIGN.md`.

- Plan and decisions: [`GITHUB_DEPENDABOT_OWNER_NOTIFICATION_PLAN.md`](GITHUB_DEPENDABOT_OWNER_NOTIFICATION_PLAN.md)
- Normative rules (classification, owner resolution, notification): [`GITHUB_DEPENDABOT_OWNER_NOTIFICATION_DESIGN.md`](GITHUB_DEPENDABOT_OWNER_NOTIFICATION_DESIGN.md) §4.2, §4.4, §5, §6
- Test vectors: `docs/contracts/github-owner-resolution-v1.json` (copied byte-for-byte to `secman_source/tests/fixtures/`)

---

## 1. Purpose and modes

secman_source must be able to do everything without SecMan (decision 7), and to feed SecMan when
SecMan cannot reach a tenant (decision 6).

| Mode | Selected by | Collect | Owners | Notify | Unowned / escalations |
|---|---|---|---|---|---|
| **Standalone** | no `SECMAN_URL`, or `--standalone` | GitHub → local state | local, same rules | `notify` sends via SMTP | `--unowned-recipient EMAIL` (required) |
| **Connected** | `SECMAN_URL` set and `collect --submit` | GitHub → SecMan collector endpoint | SecMan | SecMan (manual CLI/MCP there) | SecMan ADMIN + SECCHAMPION |

In connected mode `notify` refuses to run and says that SecMan sends the mails, unless `--standalone`
is given; this prevents owners from getting the same mail twice.

What secman_source does **not** have in standalone mode, because SecMan owns it: users, roles,
OAuth identity links, the application register database, the UI, webhooks. Replacements:
`--identities FILE` (manual identity links), `--app-register FILE` (CSV export), `--unowned-recipient`.

---

## 2. Package layout

No new runtime dependency (A06; AGENTS.md). GitHub access uses the existing `github` extra
(PyGithub 2.11.0); everything else is the standard library (`sqlite3`, `smtplib`, `email`, `ssl`,
`html`, `json`, `hashlib`).

```
src/secman/dependabot/
  __init__.py
  cli.py            # entry point `secman-dependabot` (pyproject [project.scripts])
  client.py         # REST calls through the PyGithub requester; classifier (§4.2 of the SecMan design); Link host pinning
  installations.py  # one installation (existing GITHUB_APP_INSTALLATION_ID) or all (--all-installations via App JWT)
  collector.py      # org stream + per-repo fallback, complete-listing detection
  codeowners.py     # parser: rules, catch-all, emails, @user, @org/team, comments, escaped spaces
  identities.py     # identity sources: manual file, SCIM (GHEC), signed commits
  owners.py         # resolver: custom property first, then the inference chain (spec v1)
  policies.py       # DIGEST, NON_DECREASE, NEW_CRITICAL selection
  notify.py         # recipients, domain filter, oversight list, outbox
  mailer.py         # smtplib with STARTTLS/TLS, message building
  state.py          # SQLite schema, migrations, queries
  submit.py         # connected mode: dependabot-snapshot-v1 payload, reuses integration.py client and integration_outbox
  templates/        # github-repo-digest.{txt,html}, github-repo-new-critical.*, github-repo-oversight.* (byte-identical to SecMan)
```

Reused unchanged: `github_endpoint.GitHubEndpoint` (host validation, API URL for github.com,
`<tenant>.ghe.com`, GHES), `github_repos.GithubAppClient`/`GithubPatClient`, `github_repos.validate_full_name`,
`integration.Client` (`SECMAN_URL`, `SECMAN_TOKEN` or `SECMAN_USERNAME`/`SECMAN_PASSWORD`),
`integration_outbox.Outbox`.

---

## 3. CLI reference: `secman-dependabot`

Global options: `--host HOST` (default `github.com`; `<tenant>.ghe.com`; GHES host), `--state PATH`
(default `~/.local/state/secman-source/dependabot.sqlite3`), `--format table|json`.
Authentication is the existing one: `GITHUB_AUTH_MODE=pat|app`, `GITHUB_TOKEN` or
`GITHUB_APP_ID`/`GITHUB_APP_INSTALLATION_ID`/`GITHUB_APP_PRIVATE_KEY[_FILE]`. Secrets are never accepted as arguments.

| Command | Options | Purpose |
|---|---|---|
| `collect` | `--org ORG` (repeatable), `--all-installations`, `--repo owner/name` (repeatable), `--include-archived`, `--submit`, `--dry-run` | read repos and open alerts into state, or submit to SecMan |
| `owners` | `--identities FILE`, `--app-register FILE`, `--org-mappings FILE`, `--property-names a,b`, `--trusted-domains a,b`, `--lookback-days 180`, `--repo …`, `--dry-run` | owner resolution |
| `notify` | `--policy digest\|non-decrease\|new-critical`, `--unowned-recipient EMAIL`, `--allowed-domains a,b`, `--min-severity high`, `--repo …`, `--retry-failed`, `--dry-run`, `--standalone` | manual notification |
| `repos` | `--unowned`, `--min-severity`, `--status` | list state |
| `alerts` | `--repo owner/name` | open alerts |
| `contacts` | `--repo owner/name`; `confirm --contact ID`; `reject --contact ID`; `set-owner --repo … --email …` | review candidates, manual override |
| `identities` | `list`, `add --login L --email E`, `remove --login L`, `import --file F` | manual identity links in state |
| `exceptions` | `list`, `add --repo … --reason … [--expires YYYY-MM-DD]`, `remove --id N` | alert exceptions |
| `runs` | `[--id N]` | collect/notify history |
| `outbox` | `[--status failed]` | sent and failed mails |
| `status` | | state summary, last run per host, mode |

Exit codes as elsewhere in secman_source: 0 success, 1 failure or partial failure (including an
undeliverable `--unowned-recipient`), 2 usage error.

### 3.1 Parity with SecMan functions

| SecMan function | secman_source standalone |
|---|---|
| import job, runs | `collect`, `runs` |
| repositories, alerts, summary | `repos`, `alerts`, `status` |
| owner override, contacts confirm/reject | `contacts set-owner/confirm/reject` |
| owner discovery | `owners` |
| identity links (+CSV) | `identities` (+`import`) |
| org owner mappings (+CSV) | `identities`-style file `--org-mappings FILE` read by `owners` |
| exceptions | `exceptions` |
| notification preview / send / log / retry | `notify --dry-run`, `notify`, `outbox`, `notify --retry-failed` |
| oversight to ADMIN + SECCHAMPION | oversight to `--unowned-recipient` |
| connections, webhooks, collectors, OAuth links | not applicable (no server); multiple tenants = one `collect` per `--host` into the same state file |

---

## 4. Local state (SQLite)

Same logical model as SecMan §3, keyed by `instance` so several tenants share one file:
`repository`, `alert`, `snapshot`, `contact`, `identity_link`, `exception`, `run`, `notification`,
`schema_version`. Migrations are numbered SQL statements applied in one transaction at start.

- File created with mode `0600`, directory `0700`; it holds email addresses (personal data).
- `PRAGMA foreign_keys=ON`, `journal_mode=WAL`; one writer at a time (file lock), so cron and a
  manual `notify` cannot interleave.
- Contacts not seen for 180 days and not `MANUAL`/`CONFIRMED` are deleted on `owners`.
- The state file is never committed; `.gitignore` gains `*.sqlite3`.

---

## 5. Mail (standalone)

| Env | Default | Meaning |
|---|---|---|
| `SECMAN_DEPENDABOT_SMTP_HOST` | — (required for `notify`) | |
| `SECMAN_DEPENDABOT_SMTP_PORT` | `587` | |
| `SECMAN_DEPENDABOT_SMTP_TLS` | `starttls` | `starttls` or `tls`; plain only for `127.0.0.1` with `--smtp-insecure-localhost` (tests) |
| `SECMAN_DEPENDABOT_SMTP_USER` | empty | |
| `SECMAN_DEPENDABOT_SMTP_PASSWORD` | empty | **secret**, from Proton Pass or AWS Secrets Manager only |
| `SECMAN_DEPENDABOT_MAIL_FROM` | — (required) | sender address |

TLS uses `ssl.create_default_context()` (certificate and hostname verified). AWS SES works through
its SMTP endpoint, so no SDK is needed. Messages are multipart text + HTML from the shared templates,
every value escaped; recipients at most 3 per repo plus the oversight address; CR/LF stripped from
headers.

---

## 6. Connected mode: snapshot submission

`collect --submit` posts to `POST /api/integrations/v1/dependabot-snapshots` with the existing
integration client. The scanner (kind `DEPENDABOT_COLLECTOR`) must be registered in SecMan and its
service user assigned. Delivery goes through `integration_outbox` (retry, quarantine, status).

```json
{
  "schemaVersion": 1,
  "scannerId": 12,
  "instance": "ghe.corp.example.com",
  "collectedAt": "2026-12-19T05:40:00Z",
  "complete": true,
  "repositories": [
    {
      "githubRepoId": 4711, "fullName": "platform/payments", "archived": false,
      "visibility": "internal", "defaultBranch": "main", "pushedAt": "2026-12-18T16:02:11Z",
      "alertsStatus": "OK",
      "counts": {"critical": 1, "high": 4, "medium": 9, "low": 2},
      "alerts": [{"number": 31, "severity": "critical", "package": "lodash", "ecosystem": "npm",
                  "ghsaId": "GHSA-xxxx-xxxx-xxxx", "cveId": "CVE-2026-0001", "manifestPath": "package-lock.json",
                  "vulnerableVersionRange": "< 4.17.22", "firstPatchedVersion": "4.17.22",
                  "htmlUrl": "https://ghe.corp.example.com/platform/payments/security/dependabot/31",
                  "createdAt": "2026-11-02T10:00:00Z"}],
      "ownerEvidence": {
        "customProperties": {"owner-email": "payments-team@corp.example"},
        "codeowners": {"path": ".github/CODEOWNERS", "text": "* @platform/payments-maintainers\n"},
        "teamMaintainers": {"platform/payments-maintainers": [{"login": "alice", "id": 1001}]},
        "admins": [{"login": "bob", "id": 1002}],
        "signedCommitters": [{"login": "alice", "id": 1001, "email": "alice@corp.example", "commits": 30, "lastAt": "2026-12-17T09:00:00Z"}]
      }
    }
  ]
}
```

Limits: 500 repositories and 5 MiB per request; `collect` pages. `complete=false` (filtered by `--repo`
or a partial run) never triggers removals in SecMan. Raw evidence is sent so SecMan applies its own
rules, identity links and register; SecMan does not trust a resolved recipient from the client.
`ownerEvidence.signedCommitters` contains only signature-verified committers (§5.4 of the SecMan design).

The fixture `docs/contracts/dependabot-snapshot-v1.json` is the canonical example in both repositories.

---

## 7. Secrets: Proton Pass and AWS Secrets Manager (both, same change)

New launchers follow `startrepos.sh`, `startrepos-pass.sh`, `startrepos-aws.sh`:

| Launcher | Resolves |
|---|---|
| `startdependabot.sh` | runs `python -I -m secman.dependabot.cli "$@"` |
| `startdependabot-pass.sh` | `pass://$PROTON_PASS_VAULT/$PROTON_PASS_ITEM/…` fields `GITHUB_APPID`, `GITHUB_INSTALLID`, `GITHUB_PRIVATEKEY` (or `GITHUB_TOKEN` in PAT mode), `SMTP_PASSWORD`, optionally `SECMAN_TOKEN` |
| `startdependabot-aws.sh` | the same keys from one JSON `SecretString` (`AWS_SECRET_ID`, `AWS_REGION`) |

Rules (AGENTS.md): secrets only through the environment of the launched process, never on argv,
never printed; `--help` resolves nothing; `notify --dry-run` and `collect` without `--submit` do not
resolve `SMTP_PASSWORD`/`SECMAN_TOKEN`. `docs/secret-providers.md` lists the new fields for both providers.

---

## 8. Security

- The SecMan design's normative rules apply unchanged: classification, `Link` host pinning, name
  validation, no LOW inference, verified identities only, domain filter, recipient cap, escaping.
- GitHub host comes only from `--host` (validated by `GitHubEndpoint`); repository metadata cannot
  select an origin (existing secman_source rule).
- No raw API response is stored or printed; errors are classified messages (existing `github_errors`).
- Python is started with `-I` by every launcher; the state path is resolved and must not be a symlink.
- `--unowned-recipient` and `--allowed-domains` are validated like SecMan (`EmailAddressValidator`
  rules ported, exact domain match).

---

## 9. Tests, scripts and examples

| Path | Content |
|---|---|
| `tests/fixtures/github-owner-resolution-v1.json` | byte copy of the SecMan vectors (compared by `scripts/check-integration-contract.sh`) |
| `tests/fixtures/dependabot-snapshot-v1.json` | byte copy of the payload fixture |
| `tests/test_owner_resolution_vectors.py` | runs every vector case through `owners.py` |
| `tests/test_dependabot_client.py` | classifier table, Link pinning, org stream vs per-repo fallback, rate-limit stop |
| `tests/test_dependabot_collector.py` | complete-listing removal, `first_seen_at`, snapshots only on OK |
| `tests/test_codeowners.py` | parser cases |
| `tests/test_dependabot_notify.py` | policies, recipients, domain filter, oversight, outbox dedupe, retry |
| `tests/test_dependabot_mailer.py` | message building, header CR/LF, TLS modes, escaping, template parity |
| `tests/test_dependabot_state.py` | migrations, permissions, locking |
| `tests/test_dependabot_cli.py` | arguments, exit codes, connected-mode refusal of `notify` |
| `tests/test_dependabot_submit.py` | payload shape vs fixture, paging, `complete` flag |
| `tests/test_dependabot_launchers.py` | Proton Pass and AWS launchers with fake `pass-cli`/`aws` (pattern of `test_proton_pass_wrapper.py`, `test_aws_wrapper.py`) |
| `tests/helpers/github_stub.py`, `tests/helpers/smtp_sink.py` | stdlib HTTPS GitHub stub (same scenarios as SecMan's) and SMTP sink |
| `scripts/e2e-dependabot-standalone.sh` | stub + sink: collect → owners → notify (dry run, send, resend no-op, retry), asserts mails incl. `--unowned-recipient` |
| `scripts/e2e-dependabot-connected.sh` | submit to an isolated SecMan stack (invoked from SecMan's runner) |
| `examples/dependabot/standalone-pass.sh`, `standalone-aws.sh` | full flow with each secret provider, `--dry-run` by default |
| `examples/dependabot/connected.sh` | `collect --submit` |
| `examples/dependabot/secman-dependabot.service`, `.timer`, `crontab.example` | daily `collect` + `owners` |
| `examples/dependabot/identities.example.csv`, `app-register.example.csv`, `org-mappings.example.csv` | file formats with fake values |

Run with `.venv/bin/python -m pytest`. No test talks to real GitHub or sends real mail.

---

## 10. Documentation to write in secman_source (Phase 6)

- `README.md`: install (`.[github]`), quick start for both modes, both secret providers.
- `docs/dependabot.md`: user guide (commands, files, policies, owner rules in plain words, troubleshooting).
- `docs/dependabot-architecture.md`: modules, state schema, parity with SecMan, how to add a test vector.
- `docs/secret-providers.md`, `docs/github-apps.md` (permissions table from the SecMan design §2),
  `docs/github-enterprise.md` (GHES and GHE.com hosts), `docs/secman-integration.md` (connected mode).
- AGENTS.md and CLAUDE.md stay in sync if any agent rule changes.
