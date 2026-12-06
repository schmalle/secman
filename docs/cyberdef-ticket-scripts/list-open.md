# List open tickets

`scripts/cyberdef/ticket-list-open.sh` calls MCP `list_cyberdef_tickets` with `status: ["OPEN"]` and
prints a table. Cyber Defence and admins see every ticket; with `--owner` it calls
`list_my_security_tickets`, which only returns tickets for the delegated user's AWS accounts
(use `--as owner@yourcompany.example`).

```bash
scripts/cyberdef/ticket-list-open.sh                       # first 50 open tickets
scripts/cyberdef/ticket-list-open.sh --account 123456789012 --overdue
scripts/cyberdef/ticket-list-open.sh --page 1 --size 20
scripts/cyberdef/ticket-list-open.sh --json | jq '.content[].ticketKey'
scripts/cyberdef/ticket-list-open.sh --owner --as owner@yourcompany.example
```

Columns: `ID KEY SEVERITY ACCOUNT DUE OVERDUE VERSION TITLE`. A footer on stderr gives the shown count and
the total of open tickets. Use `ID` or `KEY` with `ticket-close.sh`, and `VERSION` for
`--expected-version`. `--json` prints the raw page (`content`, `totalElements`, `totalPages`, `page`, `size`).

Read-only: nothing is changed or mailed.
