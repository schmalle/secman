# Data protection: records of processing activities

The **Data Protection** header tab (`/data-protection`) holds the controller's records of processing
activities under GDPR Art. 30(1). Processor records (Art. 30(2)) are not covered.

## Access

`ADMIN` and `DPMANAGER` read and write everything; every other role gets no tab and a 403.
`ProcessingActivityController` carries `@Secured("ADMIN", "DPMANAGER")`; `dataProtectionNav.ts`
mirrors that list for the tab. `DPMANAGER` grants no asset, vulnerability or MCP access.

Users who already held `DPMANAGER` before this feature gain access when it is deployed.

## Rules

- An entry is `DRAFT`, `ACTIVE` or `RETIRED`. It cannot return to `DRAFT` once it has left it.
- `ACTIVE` requires purpose, data subjects, data categories and recipients, plus third countries and
  safeguards when data is transferred to a third country.
- Only drafts can be deleted, together with their history. Other entries are retired.
- Every changed field is recorded with author, time, old and new value. Controller details are not
  part of this history; changes to them are only logged.
- An active entry whose next review date has passed is marked overdue. No mail is sent.
- An application linked to an entry cannot be deleted from the Application Register (409) until it is unlinked.
- Concurrent edits are not detected: the last save wins, and the history shows both.

## API (`/api/processing-activities`)

| Method | Path | Purpose |
|---|---|---|
| GET | `?status&search&page&size` | Paged list by name; search covers name, department and purpose |
| POST | | Create; an omitted status means `DRAFT` |
| PUT | `/{id}` | Replace all fields |
| DELETE | `/{id}` | Delete a draft; 400 otherwise |
| GET | `/{id}/history?page&size` | Changed fields, newest first |
| GET, PUT | `/settings` | Controller, representative and data protection officer |
| GET | `/export` | Excel workbook with controller details and all entries |

Tables: `processing_activity`, `processing_activity_application`, `processing_activity_history` and
`processing_register_settings` (Flyway V321).
