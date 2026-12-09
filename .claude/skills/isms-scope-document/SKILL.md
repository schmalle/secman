---
name: isms-scope-document
description: >
  Verify the generated ISMS scope document (ISO/IEC 27001:2022 clause 4.3) end
  to end on the isolated stack: seed synthetic registers over MCP, read the
  completeness findings, approve as a second user, download the DOCX and assert
  its structure, then clean up. Use when the user says "scope document check",
  "isms scope e2e", "verify the scope document", "does ISMS approval work over
  MCP", or after a change to the scope registers, the DOCX renderer, the
  completeness rules or the approval path.
---

> **Sync policy (two-way, mandatory)**: This file and
> `.agents/skills/isms-scope-document/SKILL.md` are one skill
> kept in two harness trees. Port every change to the counterpart in the same
> commit, translating harness-specific mechanics. Verify with
> `./scripts/check-skill-sync.sh`.

# ISMS scope document check

The scope document is built from registers (`docs/ISMS.md`, "Scope document"). This skill proves the
chain: registers -> completeness check -> approval (UI and MCP share one call) -> filed DOCX.

> **Database-safety rule:** every step that writes runs only against the stack started by
> `./scripts/test/run-isolated-e2e.sh`, never against the regular 8080/4321 stack. Use synthetic data only
> ("Example Corp", invented people). Never copy names from a real draft.

> **Status:** there is no scripted driver for the whole flow yet. The DB-backed integration tests below
> cover registers and approval; the MCP and UI walk-through is done by hand against the runner's
> loopback URLs. Say so in the report instead of claiming an E2E pass.

## 1. Backend tests

Start scripts and the runner need Bash tool `dangerouslyDisableSandbox: true` (Proton Pass).

```bash
./scripts/runbackendtests.sh --tests "*Isms*"
```

This includes `IsmsScopeRegistersIntegrationTest` and `IsmsScopeDocumentIntegrationTest` (approval files
`ISMS-REC-01`, two-person rule, retired document refusal) plus the unit tests for the assembler,
completeness rules, DOCX round trip, AI helpers and MCP tools. A runner that cannot start (no `pass-cli`)
means these did not run: report that, do not substitute a plain-JVM run as a pass.

## 2. Walk-through on the isolated stack

Start `./scripts/test/run-isolated-e2e.sh` with a driver that keeps the stack up, or use its exported
loopback URLs. Create two ISMS users (`ISMS_MANAGER`), A and B, and one API key per user with
`ISMS_READ`, `ISMS_WRITE` and `ISMS_APPROVE`.

1. As A over MCP: `update_isms_scope` (statement, version, cover `meta` with Example Corp), then
   `upsert_isms_scope_item` for a process with an owner, an entity, a system category, an obligation and a
   review trigger, plus `upsert_isms_context_issue`; set the `PURPOSE` and `PHYSICAL_SECURITY` sections.
2. `preview_isms_scope_document`: expect `approvable: true`. Add an exclusion with no justification and
   expect a BLOCKER; `approve_isms_scope_document` with `confirm: true` must answer `VALIDATION_ERROR`.
   Without `confirm`, expect `CONFIRMATION_REQUIRED`.
3. Fix the exclusion. As A approve: the call succeeds but `ISMS-REC-01` stays `IN_REVIEW` (same person edited
   and approved).
4. As B approve in the UI (`/isms/scope-document`, "Check and preview", then "Approve"): `ISMS-REC-01`
   becomes `APPROVED`, the revision history gets an `APPROVAL` row with the document version.
5. Download the filed version and the draft (`GET /api/isms/scope/document.docx`). Open them with python-docx
   or unzip: numbered Heading 1 chapters 1-9, a cover table with code, version and status, a picture on the
   cover, `w:highlight` only where an open item remains, no control characters, the draft cover says
   "DRAFT - not approved".
6. Negative checks: a user without an ISMS role gets 403 on `/api/isms/scope/*`; an MCP key without
   `ISMS_APPROVE` does not list `approve_isms_scope_document`.

## 3. Clean up

The runner drops its disposable database; nothing else needs deleting. Never delete rows in the regular
database.

## When it fails

Decide whether the product or the test is wrong. Fix a real defect in its own commit with a regression test.
Use the five-iteration budget shared with the other E2E skills. Never commit or push on the user's behalf
unless asked.
