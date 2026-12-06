# Delete a ticket

**SecMan has no ticket deletion, on purpose.** A ticket, its recipients and its activity log are the audit trail of a
finding ([CYBERDEF_TICKETS.md](../CYBERDEF_TICKETS.md), "Retiring a ticket"). There is no MCP delete
tool and no `@Delete` endpoint, and `McpToolPermissionsTest` and `CyberdefTicketControllerContractTest`
fail if one appears.

`scripts/cyberdef/ticket-delete.sh` is therefore the retire path: it prints a notice on stderr and runs
[`ticket-close.sh`](close.md) with the comment `Retired: <reason>`.

```bash
scripts/cyberdef/ticket-delete.sh --id 42 --reason "Duplicate of CD-2026-000040" --dry-run
scripts/cyberdef/ticket-delete.sh --key CD-2026-000042 --reason "Created by mistake"
```

`--reason` is required. Everything else (`--id`/`--key`, `--dry-run`, `--expected-version`, `--owner`, `--as`,
`--print-request`, `--secrets`) works as in `ticket-close.sh`.

## What "deleted" means afterwards

- The ticket is `CLOSED`, drops out of `ticket-list-open.sh`, and shows under
  `ticket-status.sh list --status CLOSED`.
- It stays readable by id and key and keeps every event. Recipients are mailed the closure.
- Undo with `ticket-status.sh reopen --id N --comment TEXT`.
- Test fixtures are retired the same way; the isolated test runner drops its whole database afterwards.

## If you need a real delete

That is a product decision, not a script change: it needs an ADMIN-only MCP tool with entries in both
`McpToolPermissions.LISTING` and `.CALLING`, a `McpToolGuards` check, an audit log entry, and a
deliberate rewrite of the two guard tests and CYBERDEF_TICKETS.md in one change.
