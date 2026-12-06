# Close a ticket

`scripts/cyberdef/ticket-close.sh` moves a ticket to `CLOSED` through MCP
`set_cyberdef_ticket_status` (`update_my_security_ticket_status` with `--owner`). The comment is
required here, and recorded in the ticket's activity history. SecMan mails the ticket's recipients.

```bash
scripts/cyberdef/ticket-close.sh --id 42 --comment "Public share removed" --dry-run   # preview
scripts/cyberdef/ticket-close.sh --id 42 --comment "Public share removed"
scripts/cyberdef/ticket-close.sh --key CD-2026-000042 --comment "Fixed" --expected-version 3
scripts/cyberdef/ticket-close.sh --id 42 --comment "Fixed" --owner --as owner@yourcompany.example
```

- `--key` costs one extra read call to find the id. `--print-request` with `--key` prints that lookup request.
- `--expected-version N` fails with `VERSION_CONFLICT` if the ticket changed since you read it (the
  `VERSION` column of `ticket-list-open.sh`).
- `--dry-run` returns the change and `wouldNotify`, and changes nothing.
- Closing an already closed ticket, or a transition the server forbids, fails with the server's error code.

Bring it back: `scripts/cyberdef/ticket-status.sh reopen --id 42 --comment "Still exposed"`.
Verify: `ticket-status.sh get --id 42` shows `status`, `closedAt` and the events.
