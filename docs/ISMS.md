# ISMS workspace (ISO/IEC 27001:2022)

The ISMS workspace is a separate tab next to **Operations** in the header. Under `/isms/*`
the sidebar switches to the ISMS sidebar. It covers clauses 4–10 of ISO/IEC 27001:2022 and
the Statement of Applicability against the 93 Annex A controls.

## Access

| Role | Access |
|---|---|
| `ISMS_MANAGER` | Read and write the whole ISMS workspace |
| `ADMIN`, `SECCHAMPION` | Same, implicitly |
| everyone else | No access: every `/api/isms/**` endpoint answers 403, the tab is hidden |

Every controller carries `@Secured("ADMIN", "SECCHAMPION", "ISMS_MANAGER")`. Risk treatment
plans show the name and level of existing risks, so ISMS users see risk names even without
the `RISK` role. That is intended: risk treatment is part of the ISMS (clause 6.1.3).

### Segregation of duties

Two rules are enforced in the service, not only in the UI:

- A document cannot be approved by the user who submitted it for review.
- A corrective action cannot be verified as effective by the user who submitted it for
  verification.

Both answer 400 with a generic message when broken.

## Modules and clauses

| Sidebar entry | Route | Clause |
|---|---|---|
| Dashboard | `/isms` | — |
| Context & Scope | `/isms/context` | 4.1–4.3 |
| Roles & Responsibilities | `/isms/responsibilities` | 5.3 |
| Policies & Documents | `/isms/documents` | 5.2, 7.5 |
| Statement of Applicability | `/isms/soa` | 6.1.3, Annex A |
| Risk Treatment | `/isms/risk-treatment` | 6.1.3, 8.3 |
| Security Objectives | `/isms/objectives` | 6.2 |
| Competence & Awareness | `/isms/awareness` | 7.2, 7.3 |
| Internal Audits | `/isms/audits` | 9.2 |
| Management Review | `/isms/management-reviews` | 9.3 |
| Nonconformities & Improvement | `/isms/corrective-actions` | 10.1, 10.2 |

## API contract

All endpoints are under `/api/isms`. Dates are `YYYY-MM-DD`; timestamps are ISO-8601 instants.
Errors are `{"error": "<generic message>"}` with 400 (validation or illegal transition) or 404.

Paged lists accept `page` (0-based, default 0) and `size` (default 50, max 200) and answer:

```json
{ "items": [ ... ], "total": 123, "page": 0, "size": 50 }
```

### Dashboard

`GET /dashboard`

```json
{
  "scope": { "status": "DRAFT|APPROVED|MISSING", "approvedAt": "…|null" },
  "soa": { "total": 93, "applicable": 90, "notApplicable": 3, "implemented": 40,
           "partial": 20, "planned": 10, "notStarted": 20, "implementationPercent": 44.4 },
  "documents": { "total": 12, "draft": 2, "inReview": 1, "approved": 8, "retired": 1, "reviewOverdue": 1 },
  "correctiveActions": { "open": 5, "overdue": 1, "majorOpen": 1,
                         "byStatus": { "OPEN": 1, "ANALYSIS": 1, "IMPLEMENTATION": 2, "VERIFICATION": 1, "CLOSED": 7 } },
  "audits": { "planned": 2, "inProgress": 0, "reported": 1, "closed": 4,
              "nextPlanned": { "id": 3, "title": "…", "plannedStart": "2027-02-01" } },
  "objectives": { "total": 6, "onTrack": 4, "offTrack": 1, "noData": 1 },
  "awareness": { "total": 5, "completed": 3, "averageCompletionPercent": 87.5 },
  "riskTreatments": { "open": 4, "overdue": 1, "pendingAcceptance": 1 },
  "lastManagementReview": "2026-06-30|null",
  "overdueItems": 3
}
```

`nextPlanned` and `lastManagementReview` may be `null`.

### Owner picker

`GET /users` → `[username]` of enabled accounts that are not service accounts, for the owner list
boxes. ISMS roles get usernames only, no emails or roles. The stored owner stays a plain string.
Every field that names a person (owner, assignee, deputy, lead auditor, attendees) offers this
list or a typed email address; attendees hold several, comma separated.

### Context & Scope (clause 4)

- `GET /scope` → `{ id, scopeStatement, boundaries, exclusions, version, status, approvedBy, approvedAt, updatedBy, updatedAt }`;
  status `MISSING` with null fields when nothing has been saved yet.
- `PUT /scope` body `{ scopeStatement, boundaries, exclusions, version }` → saved scope; any change resets status to `DRAFT`.
- `POST /scope/approve` (optional body `{ decision, comment }`) → approved scope; 400 listing the open completeness blockers (see "Scope document"). Approval also files the
  scope as the controlled document `ISMS-REC-01`: it is created when missing and gets one DOCX version per
  approval. Whoever last saved the scope counts as the submitter, so the document is `APPROVED` when a
  different user approves and stays `IN_REVIEW` when the same user does both. A `RETIRED` `ISMS-REC-01`
  blocks the approval (400). Editing the scope later leaves the document unchanged until the next approval.
- `GET|POST /context-issues`, `PUT|DELETE /context-issues/{id}`
  body `{ kind: INTERNAL|EXTERNAL, title, description, impact: LOW|MEDIUM|HIGH, treatment }`;
  list filter `kind`.
- `GET|POST /interested-parties`, `PUT|DELETE /interested-parties/{id}`
  body `{ name, category: CUSTOMER|REGULATOR|EMPLOYEE|SUPPLIER|SHAREHOLDER|PARTNER|OTHER, requirements, addressedBy, inScope }`.

### Roles & Responsibilities (5.3)

`GET|POST /responsibilities`, `PUT|DELETE /responsibilities/{id}`
body `{ roleName, responsibilities, assignee, deputy }`.

### Policies & Documents (5.2, 7.5)

Document: `{ id, docCode, title, docType, classification, owner, description, status, currentVersion,
reviewIntervalMonths, lastReviewedOn, nextReviewOn, reviewOverdue, submittedBy, approvedBy, approvedAt,
versionCount, createdAt, updatedAt }`.

- `docType`: `POLICY|PROCEDURE|STANDARD|GUIDELINE|RECORD|OTHER`
- `classification`: `PUBLIC|INTERNAL|CONFIDENTIAL|RESTRICTED`
- `status`: `DRAFT → IN_REVIEW → APPROVED → RETIRED`

Endpoints:

- `GET /documents?status&docType&search&page&size` (paged), `GET /documents/{id}`
- `POST /documents`, `PUT /documents/{id}` body `{ docCode, title, docType, classification, owner, description, reviewIntervalMonths }`
  (`docCode` unique, 1–40 chars of `A-Z a-z 0-9 . _ -`; interval 1–60 months)
- `DELETE /documents/{id}`: only `DRAFT` or `RETIRED`
- `POST /documents/{id}/transition` body `{ "action": "SUBMIT|APPROVE|REJECT|REVISE|RETIRE" }`

| action | from → to | rule |
|---|---|---|
| `SUBMIT` | DRAFT → IN_REVIEW | needs at least one uploaded version |
| `APPROVE` | IN_REVIEW → APPROVED | approver ≠ submitter; sets `lastReviewedOn` = today and `nextReviewOn` = today + interval |
| `REJECT` | IN_REVIEW → DRAFT | |
| `REVISE` | APPROVED → DRAFT | starts a new revision |
| `RETIRE` | DRAFT/APPROVED → RETIRED | |

- `POST /documents/{id}/confirm-review`: APPROVED only; a periodic review without changes moves the review dates forward.
- `GET /documents/{id}/versions` → `[ { id, versionLabel, filename, contentType, sizeBytes, sha256, changeNote, uploadedBy, uploadedAt } ]`
- `POST /documents/{id}/versions` multipart `file`, `versionLabel`, `changeNote`: DRAFT only.
  Allowed: `.pdf .docx .xlsx .pptx .txt`, max `secman.isms.max-document-bytes` (default 20 MB), not empty,
  content checked by magic bytes. The stored content type comes from the extension, never from the client.
  The new version becomes `currentVersion`.
- `GET /documents/{id}/versions/{versionId}/download` → file as an attachment
- `GET /documents/export` → `.xlsx`

### Statement of Applicability (6.1.3)

Control: `{ id, controlRef, title, theme, applicable, justification, implementationStatus, owner, evidence,
lastReviewedOn, requirementIds, riskIds, documentIds, updatedBy, updatedAt }`.

- `theme`: `ORGANIZATIONAL|PEOPLE|PHYSICAL|TECHNOLOGICAL`
- `implementationStatus`: `NOT_STARTED|PLANNED|PARTIAL|IMPLEMENTED`

Endpoints:

- `GET /soa?theme&status&applicable&search` → all matching controls (bounded: 93 seeded rows), ordered by control number
- `GET /soa/{id}` → control plus `links: { requirements: [{id, label}], risks: [{id, label}], documents: [{id, label}] }`
- `PUT /soa/{id}` body `{ applicable, justification, implementationStatus, owner, evidence, lastReviewedOn, requirementIds, riskIds, documentIds }`.
  A non-applicable control needs a justification; at most 200 links per kind, and every id must exist.
- `GET /soa/export` → auditor-ready `.xlsx`
- `GET /requirements?search&page&size` → paged `{ id, label }` picker of current requirements for
  linking. It exists because an `ISMS_MANAGER` without the `REQ` role cannot call `/api/requirements`.

The control IDs and titles are seeded by Flyway `V315`. The ISO control text is copyrighted and is not shipped.

### Risk treatment (6.1.3, 8.3)

Treatment: `{ id, riskId, riskName, riskLevel, option, description, owner, dueDate, status, residualRiskLevel,
acceptedBy, acceptedAt, controlIds, overdue, createdAt, updatedAt }`.

- `option`: `MITIGATE|ACCEPT|TRANSFER|AVOID`
- `status`: `PLANNED|IN_PROGRESS|COMPLETED|CANCELLED`
- `residualRiskLevel`: `LOW|MEDIUM|HIGH|CRITICAL|null`

Endpoints:

- `GET /risk-treatments?status&page&size`, `POST`, `PUT /{id}`, `DELETE /{id}`;
  body `{ riskId, option, description, owner, dueDate, status, residualRiskLevel, controlIds }`.
  `COMPLETED` with option `ACCEPT` requires a recorded acceptance.
- `POST /risk-treatments/{id}/accept`: records the risk-owner acceptance (actor and time)
- `GET /risks?search&page&size` → paged `{ id, name, riskLevel, status }` picker for linking

### Security objectives (6.2)

Objective: `{ id, title, description, metric, targetValue, currentValue, unit, direction, kpiSource, owner,
dueDate, measuredValue, trackStatus, createdAt, updatedAt }`.

- `direction`: `AT_LEAST|AT_MOST`
- `kpiSource`: `MANUAL|EDR_COVERAGE|AWS_CLEAN_SERVER`. With a KPI source, `measuredValue` is read
  from the precomputed KPI cache (never a live query); with `MANUAL` it equals `currentValue`.
- `trackStatus`: `ON_TRACK|OFF_TRACK|NO_DATA`

Endpoints: `GET /objectives?page&size`, `POST`, `PUT /{id}`, `DELETE /{id}`;
body `{ title, description, metric, targetValue, currentValue, unit, direction, kpiSource, owner, dueDate }`.

### Competence & Awareness (7.2, 7.3)

Activity: `{ id, title, kind, audience, mandatory, plannedOn, completedOn, participantsTarget, participantsCompleted,
completionPercent, notes }`, where `kind` is `TRAINING|CAMPAIGN|PHISHING_SIMULATION|BRIEFING`.

Endpoints: `GET /awareness?page&size`, `POST`, `PUT /{id}`, `DELETE /{id}`.
`participantsCompleted` must be ≤ `participantsTarget`.

### Internal audits (9.2)

Audit: `{ id, title, scope, criteria, leadAuditor, plannedStart, plannedEnd, actualEnd, status, conclusion,
findingCount, openNonconformities, createdAt, updatedAt }`.

`status` runs `PLANNED → IN_PROGRESS → REPORTED → CLOSED`.

Endpoints:

- `GET /audits?status&page&size`, `GET /audits/{id}`, `POST`, `PUT /{id}`;
  body `{ title, scope, criteria, leadAuditor, plannedStart, plannedEnd }`
- `DELETE /audits/{id}`: only `PLANNED`
- `POST /audits/{id}/transition` body `{ "action": "START|REPORT|CLOSE", "conclusion": "…" }`.
  `REPORT` needs a conclusion and sets `actualEnd`. `CLOSE` requires every major or minor
  nonconformity finding to have a corrective action.
- `GET /audits/{id}/findings`
- `POST /audits/{id}/findings`, `PUT|DELETE /audits/{id}/findings/{findingId}`: audit `IN_PROGRESS` only.
  Body `{ findingType: MAJOR_NC|MINOR_NC|OBSERVATION|OPPORTUNITY, clause, controlId, description }`.
  Finding: `{ id, auditId, findingType, clause, controlId, controlRef, description, correctiveActionId, correctiveActionRef }`.
- `POST /audits/{id}/findings/{findingId}/raise-action` → creates a corrective action
  (NONCONFORMITY for NC findings, IMPROVEMENT otherwise, source AUDIT) and links it
- `GET /audits/findings/export` → `.xlsx` of all findings

### Management review (9.3)

Review: `{ id, title, reviewDate, attendees, inputsSnapshot, discussion, decisions, status, finalizedBy, finalizedAt,
createdAt, updatedAt }`. `inputsSnapshot` is the dashboard JSON (string), frozen when the review is created.
`status` is `DRAFT → FINAL`, and a FINAL review is read-only.

Endpoints:

- `GET /management-reviews?page&size`, `GET /{id}`, `POST`, `PUT /{id}` (DRAFT only),
  `DELETE /{id}` (DRAFT only); body `{ title, reviewDate, attendees, discussion, decisions }`
- `POST /{id}/refresh-inputs` (DRAFT only)
- `POST /{id}/finalize`: needs decisions
- `POST /{id}/actions` body `{ title, description, owner, dueDate }` → creates an IMPROVEMENT
  corrective action with source `MANAGEMENT_REVIEW`

### Nonconformities & improvement (10.1, 10.2)

Corrective action: `{ id, refCode, kind, source, severity, title, description, rootCause, correction, correctiveAction,
owner, dueDate, status, overdue, implementedBy, verifiedBy, verifiedAt, effectivenessNote, auditFindingId,
managementReviewId, controlId, createdAt, updatedAt }`, with `refCode` = `CAPA-<id, 4 digits>`.

- `kind`: `NONCONFORMITY|IMPROVEMENT`
- `source`: `AUDIT|MANAGEMENT_REVIEW|INCIDENT|MONITORING|COMPLAINT|OTHER`
- `severity`: `MAJOR|MINOR|null`

Endpoints:

- `GET /corrective-actions?status&kind&search&page&size`, `GET /{id}`, `POST`, `PUT /{id}` (not CLOSED);
  body `{ kind, source, severity, title, description, rootCause, correction, correctiveAction, owner, dueDate, controlId }`
- `DELETE /{id}`: only `OPEN` and not linked to an audit finding
- `POST /{id}/transition` body `{ "to": "…", "note": "…" }`:

| to | from | rule |
|---|---|---|
| `ANALYSIS` | OPEN | |
| `IMPLEMENTATION` | ANALYSIS | a NONCONFORMITY needs `rootCause` |
| `VERIFICATION` | IMPLEMENTATION | needs `correctiveAction`; records `implementedBy` |
| `CLOSED` | VERIFICATION | `note` (effectiveness) required; actor ≠ `implementedBy` |
| `IMPLEMENTATION` | VERIFICATION | not effective, rework |

- `GET /corrective-actions/export` → `.xlsx`

## Scope document

The clause 4.3 scope document is generated from registers, not typed into a file. The page
**ISMS → Scope Document** (`/isms/scope-document`) has one tab per chapter; the download and the filed
version of `ISMS-REC-01` are one secman-styled Word document (cover with the secman logo and a
document-control table, running header, footer with page numbers, open items highlighted in yellow).
It is not the requirement-export company template, and no customer name or logo is embedded: the
organisation name is text from the cover details.

### Registers and chapters

| Chapter | Source |
|---|---|
| Cover | `scope/meta` (authors, owner unit, approving body, review cycle, classification, organisation and ISMS unit names), scope version, status |
| 1 Introduction | section `PURPOSE` |
| 2 References | `scope/references` plus an automatic Statement of Applicability row |
| 3 Context | context issues (3.1) and interested parties (3.2) |
| 4 Scope | scope statement and boundaries, `scope/entities`, `scope/processes`, `scope/system-categories`, section `PHYSICAL_SECURITY`, `scope/exclusions`, `scope/interfaces` |
| 5 Roles | section `ORG_INTRO`, responsibilities, process owners generated from the process register |
| 6 Objectives | objectives; an empty target prints `[target pending]` |
| 7 Compliance | section `COMPLIANCE_INTRO`, `scope/compliance` |
| 8 Applicability | section `SOA_NOTE`, counts and the not-applicable controls from the SoA |
| 9 Review | section `REVIEW_INTRO`, `scope/review-triggers`, version history (`scope/revisions`) |

`${org}` and `${unit}` in chapter texts are replaced by the cover names with literal string substitution;
there is no template engine. Control characters are stripped. Legacy free-text exclusions stay and are printed as
"Further exclusions, recorded as free text"; `POST /scope/exclusions/convert-legacy` ("Convert to rows" in the UI) turns
each line into an exclusion row with the placeholder justification `[to be completed]`. Nothing is converted unasked.
Context issues, interested parties, responsibilities and objectives keep their own endpoints and lifecycle.

### API (`/api/isms/scope`, ADMIN/SECCHAMPION/ISMS_MANAGER)

- `GET|PUT /meta`, `GET /sections`, `PUT /sections/{key}` (keys `PURPOSE`, `PHYSICAL_SECURITY`, `PROCESS_NOTE`, `SOA_NOTE`, `COMPLIANCE_INTRO`, `REVIEW_INTRO`, `ORG_INTRO`; unknown key 404).
- `GET|POST /{register}`, `PUT|DELETE /{register}/{id}` for `processes`, `exclusions`, `interfaces`, `compliance`, `references`, `system-categories`, `entities`, `review-triggers`, `revisions` (at most 200 rows each; only manually entered revisions can be edited or deleted).
- `PUT /order/{register}` body `{ ids }`: puts the named rows first. The plan said `/{register}/order`; the register comes second so the route cannot be confused with `/{register}/{id}`. Also accepts `context-issues`, `interested-parties`, `responsibilities`.
- `GET /completeness` (findings), `GET /preview` (escaped HTML, findings, `approvable`), `GET /document.docx` (draft download marked "DRAFT - not approved", fixed file name, `nosniff`, logged with the actor), `GET /suggestions/assets`.
- `POST /scope/approve` with optional `{ decision, comment }`.

Every edit to the scope, the cover details, a chapter text, a register row or the order resets the scope to `DRAFT`, clears the
approval and names the editor as the document's submitter. Existing context, party, responsibility and objective endpoints do
not reset the draft (documented decision: they have their own lifecycle); reordering them through `/scope/order/...` does.

### Completeness check and approval

Deterministic, no AI. A **BLOCKER** refuses the approval (400 with the findings): empty scope statement, empty scope version,
an exclusion without a justification (or with only the placeholder), and any open item `[to be completed]` in a chapter or on the cover.
A **WARNING** does not: in-scope process without an owner, objective without a target, obligation still `TO_CONFIRM`, referenced document
not `APPROVED`, not-applicable control without an exclusion (and the reverse), no process in scope, empty approving body, and mixed "Council"/"Committee" wording.

Approval is one service call (`IsmsScopeDocumentService.approve`) used by the UI and the MCP tool. It checks the blockers, renders the
approved document (including its own history row), files it as a new `ISMS-REC-01` version, writes an `APPROVAL` row in the revision
history with the document version id, and logs actor, channel (`UI` or `MCP`) and outcome. The segregation of duties is unchanged:
approving your own last edit leaves the document `IN_REVIEW`.

### AI helpers

Off unless `SECMAN_ISMS_AI_ENABLED`; they propose, never store. AI off gives 400; a CONFIDENTIAL or RESTRICTED cover classification
is refused unless `SECMAN_ISMS_AI_ALLOW_CONFIDENTIAL`; an unusable answer gives a generic 502. The answer is untrusted JSON: parsed into explicit shapes,
every string clamped and stripped of control characters, lists capped at 25, names already in the register dropped, and only known ids and enum
values kept. Obligation applicability is never taken from the model (always `TO_CONFIRM`).

- `POST /api/isms/ai/scope/sections/{key}/suggestions` (chapter draft from notes), `.../processes/suggestions`, `.../exclusions/suggestions`
  (control references matched against the register), `.../compliance/suggestions`, `.../kpis/suggestions` (KPI wording for existing objectives); body `{ description }` where needed.
- `POST /api/isms/ai/scope/review` reviews the newest filed version of `ISMS-REC-01` with the document review job (gap findings can become corrective actions).
- Chapter 4.4 also has a **non-AI** suggestion: `GET /scope/suggestions/assets` aggregates the assets the caller may see (through `AssetFilterService`) by type and returns counts
  and category proposals only, never an asset name, address or account number.
- Importing an existing document is not implemented.

## Overdue notifications

A daily job (`secman.isms.overdue-cron`, default `0 40 6 * * *`) counts overdue document reviews,
corrective actions and risk treatments. When any exist it publishes the chat event
`ISMS_ITEMS_OVERDUE`. Any user can subscribe to chat events, so the message carries no titles
or counts, only a link to the ISMS dashboard.

## MCP tools

Each tool requires delegation and an `ADMIN`, `SECCHAMPION` or `ISMS_MANAGER` delegated user. Three permissions, all granted to delegated
`ISMS_MANAGER`, `SECCHAMPION` and `ADMIN` users and all of which must also be selected on the API key.

`ISMS_READ`:

| Tool | Returns |
|---|---|
| `get_isms_dashboard` | the dashboard JSON |
| `get_isms_statement_of_applicability` | SoA rows, filters `theme`, `status`, `applicable` |
| `list_isms_documents` | document register, filters `status`, paged |
| `list_isms_corrective_actions` | CAPA register, filters `status`, `kind`, paged |
| `list_isms_audits` | audit programme, filter `status`, paged |
| `get_isms_scope_document` | the scope, cover details, chapter texts, every register and the completeness findings |
| `preview_isms_scope_document` | escaped HTML preview, findings, `approvable` |

`ISMS_WRITE` (same services, limits and draft reset as the UI):

| Tool | Does |
|---|---|
| `update_isms_scope` | partial update of scope fields, `meta` and chapter `sections` |
| `upsert_isms_scope_item` / `delete_isms_scope_item` | one row of `process`, `exclusion`, `interface`, `compliance`, `reference`, `system_category`, `entity`, `review_trigger`, `revision` |
| `upsert_isms_context_issue`, `upsert_isms_interested_party`, `upsert_isms_responsibility`, `upsert_isms_objective` | one row each |
| `suggest_isms_scope_items` | AI proposals for `processes`, `exclusions` or `compliance`; stores nothing |

`ISMS_APPROVE`: `approve_isms_scope_document` (`confirm: true` required, optional `decision` and `comment`). It calls the same approval
service as the UI, so open blockers refuse it and the approver must differ from the last editor for the document to become `APPROVED`.
Every write and approval logs actor, tool, target and outcome.

## Auditor export package

`GET /api/isms/audit-package?documents=approved|all` (default `approved`) returns one ZIP for an
external auditor, `Content-Disposition: attachment; filename="isms_audit_package_<yyyyMMdd_HHmm>.zip"`.
The ZIP is written to a temporary file and streamed, so no package is ever held in memory. The temporary file is
deleted when the response closes. A package whose files would exceed
`secman.isms.audit-package-max-bytes` (`SECMAN_ISMS_AUDIT_PACKAGE_MAX_BYTES`, 1 GiB) is refused
with 400 before anything is streamed. Every request is logged with actor, option and outcome.

| Path in the ZIP | Content |
|---|---|
| `README.txt` | generation time (UTC), requesting user, scope statement and status, document option, list of sections, integrity note |
| `registers/isms_registers.xlsx` | one workbook, one sheet per register: Scope, Context issues, Interested parties, Responsibilities, Documents, Statement of Applicability, Risk treatments, Objectives, Awareness, Audits, Audit findings, Management reviews, Corrective actions, Document AI reviews. Every user-controlled cell goes through `ExcelSanitizer` |
| `documents/<docCode>/<versionLabel>/<filename>` | `approved`: the version named by `currentVersion` of every `APPROVED` document. `all`: every stored version of every document. Path segments use the sanitised file-name alphabet |
| `management-reviews/<id>_<reviewDate>.txt` | minutes of every `FINAL` review: header, attendees, input summary, discussion, decisions, participant responses |
| `MANIFEST.csv` | `path,bytes,sha256` for every other file in the ZIP |

Documents are read one version at a time, so at most one blob is held in memory.

## AI assistance (OpenRouter)

Off by default. It needs `SECMAN_ISMS_AI_ENABLED=true` **and** the existing
`OPENROUTER_API_KEY` (`secman.openrouter.api-key`; base URL `secman.openrouter.base-url`, which
must be `https`). Content leaves secman for OpenRouter, so:

- Documents classified `CONFIDENTIAL` or `RESTRICTED` are never sent unless
  `SECMAN_ISMS_AI_ALLOW_CONFIDENTIAL=true`. Otherwise the review is refused with 400.
- Output is always English and always lands as a **DRAFT** version. A generated draft goes
  through the normal submit → approve lifecycle, and the approver must be someone other than
  the submitter. AI text is never auto-approved.
- The model is `SECMAN_ISMS_AI_MODEL` (default `anthropic/claude-sonnet-4.6`). The request
  timeout is `SECMAN_ISMS_AI_TIMEOUT_SECONDS` (180). Text sent for review is truncated to
  `SECMAN_ISMS_AI_MAX_INPUT_CHARS` (150000) characters.
- Model output is untrusted. A review must parse as the JSON schema below, and every string is
  length-clamped. Generated text is written into DOCX as plain runs, never as markup.

All endpoints are restricted to `ADMIN`, `SECCHAMPION` and `ISMS_MANAGER`. Generation and review
run as asynchronous jobs on the `ai` executor, at most two ISMS jobs at once. A job still
`QUEUED` or `RUNNING` when the backend restarts is marked `FAILED` ("Interrupted by a restart")
at startup.

| Method | Path | Notes |
|---|---|---|
| GET | `/api/isms/ai/status` | `{enabled, configured, model, allowConfidential}`. `configured` means an API key is present |
| GET | `/api/isms/ai/catalogue` | standard document set: `[{code, docCode, title, docType, clause, mandatory, purpose, documentId, documentStatus}]`. `documentId` and `documentStatus` are null when no document with that `docCode` exists |
| POST | `/api/isms/ai/generations` | `{catalogueCode? , documentId?, title?, docType?, guidance?}` → 202 job. Exactly one of `catalogueCode`, `documentId` or (`title` + `docType`) is required. `guidance` is limited to 4000 characters |
| POST | `/api/isms/ai/generations/all` | `{guidance?}` → 202 job of kind `GENERATE_ALL`. It covers every catalogue entry that has no document yet, or whose document is a DRAFT with no versions. 409 while another `GENERATE_ALL` is queued or running |
| POST | `/api/isms/documents/{id}/versions/{versionId}/ai-review` | `{focus?}` (≤ 2000 characters) → 202 job of kind `REVIEW` |
| GET | `/api/isms/ai/jobs?page&size` | newest first, paged |
| GET | `/api/isms/ai/jobs/{id}` | one job |
| GET | `/api/isms/documents/{id}/ai-reviews` | reviews of every version of the document, newest first |
| POST | `/api/isms/ai/reviews/{reviewId}/gaps/{index}/corrective-action` | raises an `IMPROVEMENT` corrective action from one gap (source `MONITORING`), returns the CAPA DTO. Raising the same gap again is 400 |
| POST | `/api/isms/ai/interested-parties/suggestions` | `{description}` (≤ 4000 characters) → `{review, parties: [{name, category, requirements, addressedBy, reason}], model}`. Synchronous and stores nothing. Sends the description, the scope statement and the recorded parties to the model; parties already recorded are removed from the answer. 400 while AI is off, 502 when the AI call fails |
| GET | `/api/isms/ai/analysis` | cross-document analysis, computed locally with no AI call |

Job DTO: `{id, kind: GENERATE|GENERATE_ALL|REVIEW, status: QUEUED|RUNNING|SUCCEEDED|FAILED,
documentId, versionId, catalogueCode, model, requestedBy, progressTotal, progressDone,
resultVersionId, resultReviewId, error, createdAt, startedAt, finishedAt}`. `error` is a generic
message; the detail stays in the server log.

**Generation.**

- **Target document.**
  - For `catalogueCode`: the document with the catalogue `docCode` is used if it exists, and
    created otherwise (DRAFT, `classification INTERNAL`, owner = requesting user).
  - For `documentId`: the document must be DRAFT.
  - For `title` + `docType`: a new DRAFT is created with a `docCode` of `AI-<n>`.
- **Context sent to the model.** The scope statement, up to 50 context issues, up to 50
  interested parties, the responsibilities, and the applicable Annex A controls (ref + title).
- **Output.** The model replies in a small Markdown subset: `#`/`##`/`###` headings, `-`
  bullets, `1.` numbered items and paragraphs. It is rendered with POI into a DOCX that opens
  with a document-control table (code, title, version, classification, owner, "Generated by AI
  (model), requires review").
- **Stored version.** The DOCX is stored through the normal upload path with label
  `ai-<yyyyMMddHHmmss>` and change note `Draft generated by AI (<model>); requires human review
  and approval`.
- **Generate all.** `GENERATE_ALL` generates the documents one after another and records
  per-item progress. One failed item does not stop the rest.

**Review.**

- **Input.**
  - PDF goes to OpenRouter as a `file` content part (base64, at most 10 MB) and is parsed
    there, so secman needs no PDF library.
  - DOCX, XLSX and PPTX are reduced to text with POI.
  - TXT is decoded as UTF-8.
- **Assessment.** The model assesses the document against ISO/IEC 27001:2022 for its document
  type and `clause`, plus the caller's `focus`.
- **Stored result.**
  `{id, documentId, versionId, versionLabel, model, score (0–100), verdict: ADEQUATE|NEEDS_IMPROVEMENT|INADEQUATE,
  summary, strengths: [string], gaps: [{severity: HIGH|MEDIUM|LOW, clause, finding, recommendation,
  correctiveActionId}], controlRefs: [string], requestedBy, createdAt}`.

**Analysis** (`GET /api/isms/ai/analysis`):

- **Catalogue coverage:** `{catalogueTotal, mandatoryTotal, mandatoryPresent, mandatoryApproved,
  missingMandatory: [{code, title, clause}]}`.
- **Review coverage:** `{documentsTotal, documentsReviewed, documentsNeverReviewed: [{id, docCode, title}]}`.
- **Scores:** `{averageScore, verdictCounts: {ADEQUATE, NEEDS_IMPROVEMENT, INADEQUATE}}`, taken
  from the latest review per document.
- **Lowest scored:** `[{documentId, docCode, title, score, verdict, reviewId}]`, the ten lowest.
- **Gaps:** `gapsBySeverity: {HIGH, MEDIUM, LOW}` and `gapsByClause: [{clause, count}]`, both
  over open gaps (no CAPA raised) of each document's latest review.

## Management review by email

Recipients must be enabled users with an email address who hold the `ISMS_MANAGER` role. The
server rejects any other user id with 400. ADMIN or SECCHAMPION alone is not enough. Sending, like every ISMS write, is restricted to
`ADMIN`, `SECCHAMPION` and `ISMS_MANAGER`.

| Method | Path | Notes |
|---|---|---|
| GET | `/api/isms/management-reviews/recipients` | enabled users holding `ISMS_MANAGER` with an email address: `[{userId, username, email}]` |
| POST | `/api/isms/management-reviews/{id}/email` | `{kind: INVITATION|MINUTES, recipientUserIds?: [id], message?, responseDueDate?}` |
| GET | `/api/isms/management-reviews/{id}/participants` | `[{userId, username, email, invitedAt, lastMailKind, lastSentAt, delivered, decision, comment, respondedAt}]` |
| POST | `/api/isms/management-reviews/{id}/response` | `{decision: ACKNOWLEDGED|CHANGES_REQUESTED, comment?}`. Returns 204. Allowed only for a participant who still holds `ISMS_MANAGER`, and only while the review is `DRAFT`. 403 for anyone else |
| GET | `/api/isms/management-reviews/my-invitations` | reviews the caller was invited to that are still `DRAFT`: `[{reviewId, title, reviewDate, responseDueDate, decision}]` |

**Sending** (`POST /api/isms/management-reviews/{id}/email`):

- **Recipients.** `recipientUserIds` omitted means all enabled ISMS managers with an email address. At
  most 200 recipients; `message` is limited to 4000 characters.
- **Allowed kinds.** `INVITATION` only while the review is `DRAFT`; `MINUTES` only once it is
  `FINAL`.
- **Response.** `{sent, failed, recipients: [{userId, username, delivered}]}`.

**Storage.** V317 adds `isms_review_participant` (one row per review and user, unique), which
also keeps the `response_due_date` given with the latest invitation.

**Delivery.** One mail goes to each recipient. It is sent after the participant rows are
committed and outside any transaction. Each participant row stores `lastMailKind`,
`lastSentAt` and `delivered`.

**Mail content.**

- **Template.** `isms-management-review`, with HTML and text parts; values are HTML-escaped in
  the HTML part.
- **Body.** The mail carries:
  - the review title, date and attendees;
  - the personal message and the response due date;
  - the clause 9.3.2 agenda, filled from the stored input snapshot (or the live dashboard when
    no snapshot exists): (a) status of actions from previous reviews, (b) changes in issues,
    (c) changes in interested-party needs, (d) performance feedback (nonconformities and
    corrective actions, monitoring results, audit results, objectives), (e) interested-party
    feedback, (f) risk assessment and treatment status, (g) improvement opportunities;
  - for `MINUTES`, the discussion and decisions;
  - a link to `<frontend>/isms/management-reviews?review=<id>`.

**Responses and deletion.**

- Participants answer in the app; secman does not read inbound mail.
- Deleting a review deletes its participants.

Logging records the actor, the review id and recipient user ids, never addresses.
