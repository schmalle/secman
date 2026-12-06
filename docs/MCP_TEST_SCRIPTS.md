# MCP test scripts and credential backends

Shell clients and tests that call SecMan's MCP endpoint (`POST /mcp`, JSON-RPC 2.0) can take
their credentials from **Proton Pass** (`pass-cli`, the default) or **AWS Secrets Manager**.
One library does the resolution: [`scripts/lib/mcp-credentials.sh`](../scripts/lib/mcp-credentials.sh).

## Choosing a backend

| How | Effect |
|---|---|
| `--secrets pass` / `--secrets aws` | per run |
| `SECMAN_SECRET_BACKEND=pass` / `aws` | per shell |
| neither | `pass` |

The flag wins over the variable. Anything other than `pass` or `aws`, and `--secrets` without a
value, exits 2. If every variable a script needs is already set, nothing is fetched, which is how
the isolated runner and CI call these scripts.

**pass.** A script with missing credentials re-runs itself once under
`pass-cli run --env-file secmanpp.env`. If the variables are still missing it exits 1 and says
so; it never loops.

**aws.** The script reads one JSON secret through `scripts/lib/aws-secrets.sh` (the same loader the
`*aws.sh` launchers use). Requires `aws` CLI v2 and `jq`.

| Variable | Default | Meaning |
|---|---|---|
| `SECMAN_AWS_SECRET_ID` | `secman/dev` | secret name or ARN |
| `AWS_REGION` / `AWS_DEFAULT_REGION` | `eu-central-1` | region |
| `AWS_PROFILE` | none | named profile; any standard credential provider works |

Secret keys the MCP scripts use, and the variable each becomes. Authentication and IAM are in
[AWS.md](AWS.md). `secmanpp.env` maps `SECMAN_BACKEND_URL`, `SECMAN_MCP_KEY` and `SECMAN_ADMIN_EMAIL`
only. `SECMAN_HOST`, `SECMAN_CYBERDEF_EMAIL` and `SECMAN_MCP_USER_EMAIL` are not in the vault file, so
under `pass` the cyberdef scripts fall back to `SECMAN_ADMIN_EMAIL` and the sample scripts need
those variables set by hand.

| Secret key | Variable | Required by |
|---|---|---|
| `SECMAN_BACKEND_BASE_URL` | `SECMAN_BACKEND_URL` | cyberdef scripts, `mcp-create-aws-risk-assessment.sh` |
| `SECMAN_HOST` | `SECMAN_HOST` | `mcp-examples/*` |
| `SECMAN_MCP_KEY` | `SECMAN_MCP_KEY` | all |
| `SECMAN_ADMIN_EMAIL` | `SECMAN_ADMIN_EMAIL` | delegated user fallback; `mcp-create-aws-risk-assessment.sh` |
| `SECMAN_CYBERDEF_EMAIL` | `SECMAN_CYBERDEF_EMAIL` | optional: delegated user for the cyberdef scripts |
| `SECMAN_MCP_USER_EMAIL` | `SECMAN_MCP_USER_EMAIL` | `mcp-examples/*` |

A missing required key exits 1 with `Missing <VAR>: add the key '<key>' to secret '<id>'`. The
message names the key, never a value, and no request has been sent.

**Not covered.** The isolated runner (`run-isolated-e2e.sh`) and `startbackenddev.sh` stay on
`pass-cli`. So do the mutating E2E drivers, which run only under the runner.
`query-vulnerabilities-mcp.sh` is a standalone client with its own `-U/-k/-e` flags and takes no
vault.

## Script catalogue

| Script | Side | Writes? | `--secrets` |
|---|---|---|---|
| `scripts/cyberdef/send-ticket.sh`, `send-tickets.sh` | Cyber Defence | yes (`--dry-run` previews) | flag or variable |
| `scripts/cyberdef/ticket-status.sh` | Cyber Defence | `close`/`reopen`/`comment` | flag or variable |
| `scripts/cyberdef/my-tickets.sh` | account owner | `close`/`reopen`/`comment` | flag or variable |
| `scripts/cyberdef/ticket-updates.sh` | Cyber Defence | no (reads the feed, keeps a local cursor) | flag or variable |
| `scripts/cyberdef/ticket-smoke.sh` | Cyber Defence | **no**; every write is a dry run | flag or variable |
| `scripts/mcp-create-aws-risk-assessment.sh` | admin | yes (user, use case, assessment) | flag or variable |
| `scripts/mcp-examples/get-assets.sh`, `get-vulnerabilities.sh` | any | no | `SECMAN_SECRET_BACKEND=aws` |

```bash
# Proton Pass (default)
./scripts/cyberdef/ticket-smoke.sh --account 123456789012

# AWS Secrets Manager, default secret secman/dev
./scripts/cyberdef/ticket-smoke.sh --account 123456789012 --secrets aws

# another secret, region and profile
SECMAN_AWS_SECRET_ID=secman/prod AWS_REGION=eu-west-1 AWS_PROFILE=ops \
  ./scripts/cyberdef/ticket-status.sh list --status OPEN --secrets aws

# the sample scripts take the variable form
SECMAN_SECRET_BACKEND=aws ./scripts/mcp-examples/get-assets.sh --name web
```

`ticket-smoke.sh` is safe against any host: it lists the tools (and fails with exit 3 if a ticket
delete tool exists), lists one page of tickets, sends a dry-run create for `--account`, and, if a
ticket exists, reads it and previews a status change. It posts no comment and no batch.

## Self-tests

| Command | Needs | Covers |
|---|---|---|
| `./scripts/test/mcp-credentials-test.sh` | bash, jq | the resolver with stub `pass-cli` and `aws`: precedence, both backends, loop guard, missing key, no secret in argv or messages, the sample scripts |
| `./scripts/test/cyberdef-scripts-test.sh` | bash, curl, jq, python3 | every cyberdef script against a loopback stub, including `--secrets aws` and the smoke check |
| `./scripts/test/test-mcp-create-aws-risk-assessment-script.sh` | bash, jq | the provisioning script's contract |

None of them needs a stack, a vault or AWS. The ticket lifecycle against a real backend is the
[isolated E2E](CYBERDEF_TICKETS.md#tests-and-samples).

## Troubleshooting

| Symptom | Cause and fix |
|---|---|
| `Still unset after pass-cli: …` | the variable is not in `secmanpp.env`, or the vault item is missing |
| `Missing SECMAN_MCP_KEY: add the key …` | the secret lacks the key; add it with `put-secret-value` ([AWS.md](AWS.md)) |
| `failed to read secret '…'` | wrong `SECMAN_AWS_SECRET_ID`/region, or no `secretsmanager:GetSecretValue` on that secret |
| `No delegated user: pass --as EMAIL …` | no `--as`, `SECMAN_CYBERDEF_EMAIL` or `SECMAN_ADMIN_EMAIL` |
| `This key is not bound to the requested user` | the key lists the users it may delegate to; add this user to it |
| `FORBIDDEN` or `No permission for tool` | the delegated user lacks `CYBERDEF`/`ADMIN`, or the key lacks `TICKETS_SUBMIT`/`TICKETS_RESPOND` |
| `NOT_FOUND` for a ticket you know exists | the ticket's account is outside the delegated user's scope; `NOT_FOUND` is deliberate |
| HTTP errors against a bare host | `SECMAN_HOST` may be a bare hostname; `curl` needs `https://` in front of it |

## Security

- The API key reaches `curl` through a header file or process substitution, never on a command line.
- The secret JSON is held in the shell's memory only. Nothing prints it, and `set -x` must not be used.
- Mutating scripts run against a disposable stack (`run-isolated-e2e.sh`) or deliberately, with a
  named delegated user. Use `ticket-smoke.sh` and `--dry-run` for production.
