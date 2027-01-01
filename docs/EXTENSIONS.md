# Secman extensions

Secman supports independent scanner extensions that retain their own runtime,
dependencies and release cadence while publishing normalized scan results into
Secman's central integration-results API.

## Current extensions

| Extension | Repository | Scanner source | Purpose |
|---|---|---|---|
| Web checker | `schmalle/secman_web_check` | `WEB_SECURITY`, `VISUAL` | Checks external web exposure and software components, captures screenshots in visual mode, and optionally submits retained findings and inventory to Secman. |
| Source checker | `schmalle/secman_source` | `SOURCE_CODE` | Reviews local source trees and GitHub repositories and optionally submits retained findings to Secman without resolving findings by absence. |

The extensions are deliberately separate repositories. They are clients of the
Secman integration contract, not source-code modules that are compiled into the
Secman backend.

The contract is at version 2. For recurring web checks (`secman_web_check/scripts/scan-recurring.sh`) see
[PQC_READINESS.md](PQC_READINESS.md#check-servers-again-and-again); for source uploads
(`secman_source --secman-direct`) see
[INTEGRATION_RESULTS.md](INTEGRATION_RESULTS.md#contract-version-2). Scan results and host
lists stay outside every repository. `scripts/test/test-extension-suite.sh` tests the chain on
request only.

## Integration contract

The canonical API is versioned under:

```text
/api/integrations/v1
```

Important endpoints are:

```text
/scanners
/scanners/{id}/subjects
/runs
/findings
/summary
```

Scanner configuration is administrative. A scanner is registered with a source,
a dedicated existing Secman service user and one or more bound subjects. The
assigned service user submits runs and must also have access to the bound asset.
Normal readers continue to use Secman's existing asset-scoped authorization.

A run is an atomic snapshot with an explicit lifecycle (`SUCCESS`, `PARTIAL`,
`FAILED`, `SKIPPED`). Submissions are idempotent. Missing findings are only closed
when a newer successful snapshot explicitly declares complete coverage; scanners
that intentionally inspect only a subset of a subject must not claim complete
coverage.

For the full API, evidence limits, lifecycle rules, authorization model and
migration/rollout notes, see [INTEGRATION_RESULTS.md](INTEGRATION_RESULTS.md).

## Extension configuration

Neither checker uploads unless asked to. Both use private delivery queues, described
in `INTEGRATION_RESULTS.md`. Supply `SECMAN_URL`, `SECMAN_USERNAME` and
`SECMAN_PASSWORD` from a secret manager.

### Source checker

Repository: <https://github.com/schmalle/secman_source>

```bash
# Direct upload of one GitHub repository; no scanner registration
secman --github-repo my-org/service --secman-direct

# Registered SOURCE_CODE scanner with a bound subject
secman --secman-target --secman-scanner-id 51 --secman-subject-id 901 --push-to-secman
```

GitHub inventory bindings are distinct from Secman's native Dependabot findings. See
`docs/secman-integration.md` in that repository.

### Web checker

Repository: <https://github.com/schmalle/secman_web_check>

```bash
# Visual check, direct upload; no scanner registration
secman-web-check scan https://example.com --scan-mode visual --visual-no-ai \
  --push-to-secman --secman-direct
```

`--scan-mode both` runs the security and visual checks. Without `--secman-direct`,
register a `VISUAL` scanner and set `SECMAN_VISUAL_SCANNER_ID` (security results use
`SECMAN_SECURITY_SCANNER_ID`). Visual results never resolve findings by absence,
because checking one URL is not proof of complete coverage for the bound asset. See
`docs/SECMAN.md` in that repository.

## Retired extensions

| Retired | Replaced by |
|---|---|
| `secman_ai_github` (source `GITHUB_AI`) | `secman_source` (source `SOURCE_CODE`) |
| `secman_visual_check` | `secman_web_check --scan-mode visual` or `both` (source `VISUAL`) |

`GITHUB_AI` scanners can no longer be registered. Existing ones can still be edited or
disabled, and their findings stay readable and filterable.

## Adding another extension

New extensions should follow the same boundary:

1. Keep scanner-specific collection and analysis in its own repository/runtime.
2. Register a stable scanner source and dedicated Secman service user.
3. Bind scanner subjects to existing Secman inventory rather than creating a
   parallel authorization model.
4. Submit versioned `/api/integrations/v1/runs` snapshots with stable external
   finding identities, explicit coverage semantics and bounded evidence.
5. Treat Secman as the system of record for normalized findings, lifecycle,
   ownership, exceptions, ageing and central visibility.
6. Preserve idempotency: retries of the same snapshot must not duplicate state.
7. Never fetch remote evidence from Secman; send validated evidence or safe
   references according to the integration contract.
8. Keep credentials out of finding payloads, logs and replay identifiers.

## Release status

The central extension-results implementation was merged into `schmalle/secman`
through PR #491 (`feat/central-extension-results`). Deployment and production
enablement remain separate operational steps.
