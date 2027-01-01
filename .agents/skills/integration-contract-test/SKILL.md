---
name: integration-contract-test
description: >
  Verify that secman_web_check, secman_visual_check, secman_ai_github, and
  secman_source use SecMan's shared integration-result contract (version 2, version 1
  requests still accepted). Compares the canonical fixtures and runs the focused backend
  and extension client tests without a running stack. Use when changing integration DTOs, scanner
  subject discovery, run submission, or any of the four checker clients.
context: fork
---

> **Sync policy (two-way, mandatory)**: This file and
> `.claude/skills/integration-contract-test/SKILL.md` are one skill kept in two
> harness trees — Codex reads this copy, Claude Code reads the other. Change
> both in the same commit, translating harness-specific mechanics. Verify with
> `./scripts/check-skill-sync.sh` before calling the change done.

# Integration contract test

This is a read-only contract gate for the GitHub, visual, web-security, and
source checkers. It does not start SecMan, scan targets, or submit data. The
backend tests use the disposable database of `./scripts/runbackendtests.sh`, which
needs `pass-cli` and a local MariaDB.

## Run

1. Confirm the root repository and all four extension repositories are on
   `dev` unless the user explicitly selected another branch.
2. Ensure each extension has its project-local virtual environment. Set these
   only when the defaults are unsuitable:

   ```bash
   export SECMAN_GITHUB_TEST_PYTHON=/path/to/python
   export SECMAN_VISUAL_TEST_PYTHON=/path/to/python
   export SECMAN_WEB_TEST_PYTHON=/path/to/python
   export SECMAN_SOURCE_TEST_PYTHON=/path/to/python
   ```

3. Run:

   ```bash
   ./scripts/check-integration-contract.sh --run
   ```

   Without `pass-cli` or MariaDB, `--run-no-backend` runs only the fixture
   comparison and the client tests. The manual GitHub workflow uses it. It does
   not check the backend, so report the backend tests as not run.

The script must prove all four version-1 run fixtures exactly match
`docs/contracts/integration-run-v1.json`, the web checker's direct fixture
matches `docs/contracts/integration-direct-run-v1.json`, and the version-2 run and
direct fixtures of the web and source checkers match
`docs/contracts/integration-run-v2.json` and `integration-direct-run-v2.json`, then
pass the focused backend and Python client tests. The web checker's conformance tests
(`tests/test_contract_conformance.py`) check the bodies its production upload
path builds, not a separate builder. A fixture-only pass is insufficient.

## Failure loop

Fix only the mismatched contract implementation or fixture, then rerun. Stop
after five unsuccessful iterations and report the exact failing command and
error. Never weaken validation or delete assertions to make the gate green.

## Completion

Report the canonical fixture comparison and the backend, GitHub, visual, web,
and source checker test results separately. Also report `./scripts/check-skill-sync.sh`.
