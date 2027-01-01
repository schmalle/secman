---
name: extension-testsuite
description: >
  Test the extension result chain from secman_web_check and secman_source into
  SecMan. User-invoked only: run it when the user asks for "extension tests",
  "extension testsuite" or "/extension-testsuite", never on your own and never as
  part of another gate.
---

> **Sync policy (two-way, mandatory)**: This file and
> `.agents/skills/extension-testsuite/SKILL.md` are one skill
> kept in two harness trees. Port every change to the counterpart in the same
> commit, translating harness-specific mechanics. Verify with
> `./scripts/check-skill-sync.sh`.

# Extension test suite

One command, `./scripts/test/test-extension-suite.sh`. Run it only when the user asks.

> **Database-safety rule:** the live part mutates data. The suite runs it through
> `./scripts/runbackendtests.sh` and `./scripts/test/run-isolated-e2e.sh` with disposable
> databases. Never run a driver against the regular 8080/4321 stack.

> **Confidential data:** real host lists, repository lists, scan results and reports stay outside
> all repositories. Do not copy them into fixtures, docs, commits, logs you quote or chat summaries.
> Report counts, not host names.

## Steps

1. Quick run (no stack, no secrets):
   ```bash
   ./scripts/test/test-extension-suite.sh --quick
   ```
2. Live run, if the user wants it. It needs `pass-cli`, a local MariaDB and Java 25, so run it outside
   any sandbox (Bash tool `dangerouslyDisableSandbox: true`):
   ```bash
   caffeinate -i ./scripts/test/test-extension-suite.sh --live
   ```
   The web checker refuses loopback addresses by design, so this run proves its upload, not a
   conclusive probe; the live check below covers that. Do not add certificates to the keychain and do
   not switch certificate checks off.
3. Fix failures at their cause and rerun the affected part. At most 5 iterations.
4. Report every line of the summary as printed. `NOT RUN` is not a pass.

## Optional live check against a list file

Only when the user names a list file and confirms they are authorized to scan every host in it.

1. The file must be outside all repositories. Check with `git -C "$(dirname FILE)" rev-parse`; if that
   succeeds, stop and ask for a file elsewhere.
2. Write reports outside all repositories and probe without uploading:
   ```bash
   cd extensions/secman_web_check
   uv run --locked secman-web-check scan --targets-file /path/outside/repos/hosts.txt \
       --pqc-only --fail-on none --summary --format json --output-dir "$HOME/.local/state/secman-web-check/check"
   ```
3. Upload only if the user asks for it and names the SecMan server to use.
4. Summarise as counts per verdict and the path of the report directory.
