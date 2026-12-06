# Ticket and account use-case scripts

One script and one page per use case, all talking to SecMan over **MCP** with credentials from
**Proton Pass**. They are thin entry points over the shared client in
[`scripts/cyberdef/`](../../scripts/cyberdef/README.md); the tool contract is in
[CYBERDEF_TICKETS.md](../CYBERDEF_TICKETS.md).

| Use case | Script | Page | MCP tool |
|---|---|---|---|
| Create a ticket | `scripts/cyberdef/ticket-create.sh` | [create.md](create.md) | `create_cyberdef_ticket` |
| List open tickets | `scripts/cyberdef/ticket-list-open.sh` | [list-open.md](list-open.md) | `list_cyberdef_tickets` (`list_my_security_tickets` with `--owner`) |
| Close a ticket | `scripts/cyberdef/ticket-close.sh` | [close.md](close.md) | `set_cyberdef_ticket_status` (`update_my_security_ticket_status` with `--owner`) |
| Delete a ticket | `scripts/cyberdef/ticket-delete.sh` | [delete.md](delete.md) | same as close. **SecMan has no delete**, see the page. |
| Create a user | `scripts/cyberdef/user-create.sh` | [user-create.md](user-create.md) | `add_user` (ADMIN) |
| Create an AWS account for an email | `scripts/cyberdef/account-create.sh` | [account-create.md](account-create.md) | `import_user_mappings` (ADMIN) |

## Credentials from Proton Pass

Nothing to export by hand. When `SECMAN_BACKEND_URL` or `SECMAN_MCP_KEY` is missing, the script
re-runs itself under `pass-cli run --env-file secmanpp.env` (repository root), so the values come
from your vault. Requirements:

- `pass-cli` installed and logged in, `secmanpp.env` present (it holds Proton Pass references, no secrets).
- The vault entries behind `SECMAN_BACKEND_URL` and `SECMAN_MCP_KEY`, and one of
  `SECMAN_CYBERDEF_EMAIL` / `SECMAN_ADMIN_EMAIL` (or pass `--as EMAIL`).
- The MCP key has **User Delegation** enabled and `TICKETS_SUBMIT` (create) or `TICKETS_RESPOND`
  (owner side). The delegated user holds `CYBERDEF` or `ADMIN` for the Cyber Defence side.
- `bash`, `curl`, `jq`.

`--secrets aws` switches to AWS Secrets Manager ([MCP_TEST_SCRIPTS.md](../MCP_TEST_SCRIPTS.md)).
Run these from a normal shell, not a sandbox: a sandboxed shell cannot reach `pass-cli`.

## Common options and exit codes

`--as EMAIL`, `--secrets pass|aws`, `--print-request` (shows the request with the key masked; no
network, no credentials), `-h`. Exit codes: 0 ok, 1 runtime or MCP error (message starts with the
stable code, e.g. `VERSION_CONFLICT:`), 2 usage, 3 ticket rejected (create only).

## Suggested manual run

Use a dedicated test account id and your own mailbox so nobody else is mailed.

```bash
A=123456789012   # a test AWS account
scripts/cyberdef/ticket-create.sh --account $A --severity LOW --ref manual-1 --title "Manual MCP test" \
  --description "Created by hand." --to you@yourcompany.example
scripts/cyberdef/ticket-list-open.sh --account $A
scripts/cyberdef/ticket-close.sh --key CD-2026-000042 --comment "Manual test done"
scripts/cyberdef/ticket-delete.sh --key CD-2026-000043 --reason "Manual test fixture" --dry-run
```

These scripts were written without being run; the first manual run is their first test. If a call
fails, `--print-request` shows exactly what is sent.
