# Create a ticket

`scripts/cyberdef/ticket-create.sh` forwards every argument to
[`send-ticket.sh`](../../scripts/cyberdef/send-ticket.sh), so all its flags apply
(`send-ticket.sh --help` lists them). It calls MCP `create_cyberdef_ticket` with `{ticket, delivery}`.

## Required

`--account` (12 digits), `--title`, `--severity` (CRITICAL|HIGH|MEDIUM|LOW|INFO), and a description
(`--description` or `--description-file`). Fields can also come from `--file` (see
[`examples/ticket.json`](../../scripts/cyberdef/examples/ticket.json)); flags override the file.

## Safe order

```bash
# 1. Local preview, no network, no credentials
scripts/cyberdef/ticket-create.sh --file scripts/cyberdef/examples/ticket.json --print-request
# 2. Server-side validation: resolves recipients, stores and mails nothing
scripts/cyberdef/ticket-create.sh --file scripts/cyberdef/examples/ticket.json --dry-run
# 3. Real create, mailed to you instead of the account owners
scripts/cyberdef/ticket-create.sh --file scripts/cyberdef/examples/ticket.json --to you@yourcompany.example
```

## Result

The ticket result as JSON. `outcome` is one of:

| outcome | meaning |
|---|---|
| `CREATED` | stored; `ticketId`, `ticketKey` (`CD-YYYY-NNNNNN`), `recipients` are set. Note the id for close. |
| `DUPLICATE` | the `--ref` already exists; the existing ticket is returned, nothing is mailed again |
| `WOULD_CREATE` | `--dry-run` only |
| `REJECTED` | field-keyed `errors`; exit code 3 |

`--ref` makes the call safe to repeat. Without `--to`, the people allocated to the account are
mailed; `--allow-unrouted` creates the ticket even if nobody is.
