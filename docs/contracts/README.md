# Shared contract files

Versioned, synthetic fixtures that pin behaviour shared between SecMan and its independent
extension clients. A change here is a change to a contract: update every consumer in the same
change set.

| File | What it is | Consumers |
|---|---|---|
| `integration-run-v1.json` | Canonical `POST /api/integrations/v1/runs` body | SecMan integration tests; byte copy in `extensions/<client>/tests/fixtures/` for secman_web_check, secman_visual_check, secman_ai_github, secman_source |
| `integration-direct-run-v1.json` | Canonical `POST /api/integrations/v1/direct-runs` body | SecMan integration tests; byte copy in `extensions/secman_web_check/tests/fixtures/` |
| `github-owner-resolution-v1.json` | Executable specification for GitHub repository owner resolution (custom property, application register, CODEOWNERS, repo admins, verified commit activity, org mapping, identity linking, recipient selection, domain filters) plus Dependabot response classification (`classificationCases`), pagination link safety (`linkCases`) and owner/repo name validation (`nameCases`). Normative prose: `docs/GITHUB_DEPENDABOT_OWNER_NOTIFICATION_DESIGN.md` sections 4.2, 4.4 and 5. The `rules` array fixes the details the prose leaves open. | SecMan backend test `GithubOwnerResolutionVectorsTest` and sibling vector tests; byte copy `extensions/secman_source/tests/fixtures/github-owner-resolution-v1.json` run by secman_source's parity test |
| `dependabot-snapshot-v1.json` | Canonical payload of `POST /api/integrations/v1/dependabot-snapshots` (two repositories: one `OK` with alerts and owner evidence, one `DISABLED`). Design: `docs/GITHUB_DEPENDABOT_SECMAN_SOURCE_DESIGN.md` section 6 | SecMan snapshot endpoint tests; byte copy `extensions/secman_source/tests/fixtures/dependabot-snapshot-v1.json` |

All data is fake (`example.com`, `corp.example`, `partner.example`, invented logins, numeric ids).
Never add real hosts, addresses or tokens.

## Copies must be byte-identical

The two implementations (Kotlin in SecMan, Python in secman_source) must produce the same output
for every case. To make that checkable the secman_source repository carries a byte copy of each
file it consumes under `tests/fixtures/`. `scripts/check-integration-contract.sh` compares the
copies with `cmp`; a difference fails the check. Edit the file here, copy it unchanged, and commit
inside the extension repository path-scoped, as described in `CLAUDE.md` (Extension Clients).
Never reformat one copy only.

## Vector file structure (`github-owner-resolution-v1.json`)

- `defaults`: configuration defaults; a case's `config` overrides single keys.
- `rules`: short normative sentences (R1, R2, ...). When a rule and the design prose disagree, fix
  the design and the vectors together.
- `evidenceKeys`: stable machine keys with meaning; `custom_property:<name>` carries the property name.
- `cases`: each has `now` (fixed instant for age math), `config`, `repository`, `inputs`, `call`
  (`allowedDomains`, `serverCeilingDomains`) and `expected` (`contacts`, `recipients`, `unowned`,
  `propertyInvalid`, `rejectedByDomain`). `contacts` and `recipients` are compared as ordered lists.
- `inputs.customProperties`: object, `null` (endpoint 404) or `"FORBIDDEN"`. `inputs.codeowners` is
  the selected file, or `inputs.codeownersFiles` lists every present candidate to test the location
  precedence.
- `classificationCases`, `linkCases`, `nameCases`: small table-driven suites.

## Adding or changing a case

1. Add the case to `github-owner-resolution-v1.json` with a unique kebab-case `id` and hand-computed
   expected values. Use clearly separated ages when decayed scores matter.
2. Run both implementations (`./scripts/runbackendtests.sh --tests "*GithubOwnerResolutionVectors*"` and
   `extensions/secman_source/.venv/bin/python -m pytest tests -k owner_resolution`). A mismatch means
   one implementation or the case is wrong; decide against the design and fix the right side.
3. Copy the file byte for byte to `extensions/secman_source/tests/fixtures/`.
4. Additive cases do not change `schemaVersion`. A semantic change (a rule, a default, an existing
   expected value, a new required input field) bumps `schemaVersion` and needs a new
   `-v2` file name only if the old behaviour must stay testable; otherwise bump in place and update
   both implementations in the same change.
