# AWS public IPs

Import a list of the public IP addresses of your AWS accounts, see them in one place, and let
[`secman_web_check`](EXTENSIONS.md) check them.

The page **Internet-facing addresses** (`/aws-public-ips`) is a register of what the imported files
said. It is not proof that an address answered.

## File format

UTF-8 CSV (a BOM is allowed), delimiter `;` or `,`, with a header. Column names are
case-insensitive, may be in any order, and extra columns are ignored. All four are required. A
made-up example:

```csv
Timestamp;Account ID;Elastic IP;Account Owner
2027-01-01-06:00:00;111122223333;5.6.7.8|5.6.7.9 (NAT Gateway);owner@example.com
2027-01-01-06:00:00;444455556666;;Not found
```

Limits: 5 MB, 50,000 rows, 20,000 distinct addresses. A file with no data rows is refused. Over MCP
and the shell script the limit is 1,000,000 characters.

## Rules

| Subject | Rule |
|---|---|
| Timestamp | `yyyy-MM-dd-HH:mm:ss` or ISO `yyyy-MM-ddTHH:mm:ss[Z]`, read as UTC. Invalid, or more than 24 hours ahead: the row is rejected |
| Account ID | 1 to 12 digits, padded with zeros to 12 (one warning per account). Anything else, such as `1.23E+11` from a spreadsheet, is rejected |
| Addresses | Separated by `\|`, each `IP` or `IP (label)`. An empty cell means the account has no addresses now |
| Allowed addresses | Public IPv4 and IPv6 literals. No host names. Private, loopback, link-local, CGNAT, multicast, documentation, benchmarking, reserved, ULA and IPv4-mapped addresses are rejected one by one |
| Label | Up to 100 characters. A label containing `NAT Gateway` marks the address as not scanned |
| Owner | Stored in lower case. Blank, `Not found`, `N/A`, `unknown`, `-` or an invalid address become the placeholder `CLI-IMPORT`, with a warning |
| Several rows for one account | Merged; the newest timestamp wins per address and for the owner |
| Older file | An account whose newest row is older than the register's data for it is skipped. A single address is skipped when its own register entry is newer than the row that lists it. Both give a warning |
| Same address in two accounts | The newer timestamp wins and the address moves. Equal timestamps are a conflict: nothing changes for that address |

Each address is a normal asset (type `Public IP`, network zone external, URL `https://<ip>/`) plus a
register entry. If exactly one asset is already named like the address, is not managed by CrowdStrike,
is not registered and belongs to no other account, it is used instead of creating one. Its network
zone becomes external unless it is DMZ. The preview warns about this, because the asset's earlier findings then become visible to users of that AWS account. Other assets
with the same address are not changed; the page shows them as the matching server. Importing the
same file twice changes only the "last imported" time.

An import is not an observation. These assets do not appear in the
[current asset inventory](CURRENT_ASSETS.md) until something verifies them, so the register links to
an asset page only when that page would open.

## Owners and access

The owner column is metadata: it is shown, used as the asset owner and can receive owner mail. It
grants **no access**. Who sees an address follows the usual asset rules, for example AWS account
mappings, sharing and workgroups (`docs/AUTHORIZATION_REWORK.md`). An owner that somebody changed by
hand is not overwritten, and a placeholder never replaces a real owner.

## Import

Importing needs the `ADMIN` role. Every way previews first.

**Web page.** Open **Import**, tab **AWS public IPs** (`/import?type=aws-public-ips`). Choose the
file, press **Preview**, read the counts, errors, warnings and changes, then press **Import**.

**Shell.** Over MCP, with a key that has `ASSETS_WRITE` and user delegation:

```bash
./scripts/import-aws-public-ips.sh addresses.csv                  # preview
./scripts/import-aws-public-ips.sh --apply addresses.csv          # write
./scripts/import-aws-public-ips.sh --secrets aws addresses.csv    # credentials from AWS Secrets Manager
```

It reads `SECMAN_BACKEND_URL`, `SECMAN_MCP_KEY` and `SECMAN_ADMIN_EMAIL` (or `--as EMAIL`) from the
environment, Proton Pass (default) or AWS Secrets Manager. `--print-request` prints the MCP request,
which contains the file, with the key masked. Exit codes: 0 ok, 1 setup or server error, 2 usage,
3 blocked, conflicts or rejected rows. With `--apply`, exit 3 still means the other rows were written
unless the output says `BLOCKED`.

**MCP.** `import_aws_public_ips` with `{"csv": "..."}` previews; add `"confirm": true` to write.
`list_aws_public_ips` reads the register.

### Scheduled import

Keep the list outside this repository and any other Git checkout: it holds account IDs, addresses
and e-mail addresses. Whatever produces the file should replace it in place.

```cron
# Daily 01:00, before the 02:00 web check. Exit 3 means: read the log.
0 1 * * * /opt/secman/scripts/import-aws-public-ips.sh --apply --secrets aws /var/lib/secman-import/aws-public-ips.csv >>/var/log/secman-aws-ips.log 2>&1
```

Do not put `--allow-mass-retire` into a schedule; it removes the protection against a truncated file.
The log names addresses and account IDs, so restrict who can read it.

## Retire and the brake

An active address of an account that **is in the file** and has no rejected row or address, but no
longer lists the address, is retired. Accounts missing from the file are left alone. Retiring:

- renames the asset to `<ip> (retired <account>)` if it is still named like the address, and takes
  it out of the external zone;
- deletes its current post-quantum results; trend history, runs and findings stay;
- removes it from all scan targets and port-scan targets, stops overdue alerts, and refuses new
  results for it (409), from direct runs and registered scanners alike.

A later file that lists the address again reactivates it.

An address on a row whose account ID cannot be read (such as `1.23E+11`) counts as listed: it is not
retired, although it is not imported either.

**Brake.** If a file would retire more than 10 addresses and more than 20 % of the active addresses
of the accounts in it, nothing at all is written. Check that the file is complete. If it is, tick the
confirmation on the page, pass `--allow-mass-retire`, or send `allowMassRetire`.

## Port scan results

nmap and masscan results name only an address. They go to a known server with that address if it belongs to
the same AWS account or to none, otherwise to the registered address. They never go to a retired one, so
results do not reach the previous account after a move.

## NAT gateways

An AWS NAT gateway only makes outgoing connections, so a check from outside would always fail.
Addresses labelled `NAT Gateway` are registered and shown, but are not scan targets unless you ask
for them.

## Scanning with secman_web_check

The post-quantum probe includes the addresses by default. Other modes include them on request:

```bash
./scripts/scan-recurring.sh --env-file FILE                          # web assets and addresses, PQC
./scripts/scan-recurring.sh --env-file FILE --aws-ips-only           # only the addresses
./scripts/scan-recurring.sh --env-file FILE --security --include-aws-ips
```

`--include-nat` adds the NAT gateways. `--aws-ips-only` stops before any contact if the server is too
old to filter. Only scan addresses you are allowed to test. Released addresses can be reassigned by
AWS to somebody else, so import often enough.

## Limits

- Only port 443 is checked. Nothing listening there shows as failed or skipped, not as safe.
- A bare address sends no host name. Load balancers, CloudFront-like front ends and virtual hosts can
  answer with a different certificate or page than for their name, or refuse the handshake.
- An Elastic IP can be released and reassigned between two imports. A result then describes whoever
  holds the address at scan time.
- The register shows what was imported, not what AWS has now.

## Troubleshooting

| Problem | Reason and fix |
|---|---|
| `400` on import | Not a `.csv`, empty, not UTF-8, a column is missing, no data rows, or too many rows or addresses |
| `413` on import | The file is larger than 5 MB |
| Account rejected | A spreadsheet turned the ID into a number such as `1.23E+11`. Export the column as text |
| "Older" accounts skipped | The register holds newer data. Import the current file |
| Nothing retired | The account is not in the file, is older, or has a rejected row or address; or the address is listed on a row with an unreadable account ID. Fix the errors and import again |
| `BLOCKED` | See the brake above |
| `409` | Another import is running, or the register changed meanwhile. Preview again |
| "The address is retired" | The address was retired after a checker fetched its targets, or a registered scanner is still bound to it |
| Address missing from the asset list | Expected: an import is not an observation. Use Internet-facing addresses |
| MCP tool not permitted | The user needs `ADMIN`; the key needs `ASSETS_WRITE` (list: `ASSETS_READ`) and delegation |

## API reference

| Request | Roles | Notes |
|---|---|---|
| `POST /api/aws-public-ips/import` | `ADMIN` | multipart `csvFile`; `dryRun` (default `true`), `allowMassRetire` (default `false`). Returns `dryRun`, `applied`, `blocked`, `blockReason`, `rows`, `accounts`, `addresses`, `counts`, `changes`, `changesTotal`, `issues`, `issuesTotal`; both lists hold at most 200 entries |
| `GET /api/aws-public-ips` | `ADMIN`, `VULN`, `SECCHAMPION`; asset scope | `page`, `size` (1 to 100, default 50), `state` (`ACTIVE` default, `RETIRED`, `ALL`), `accountId`, `scannable`, `search`. Returns `content`, paging fields and `counts` (`active`, `scannable`, `notScannable`, `retired`) |
| `GET /api/aws-public-ips/export` | same | Same filters, xlsx, up to 50,000 rows; a last row says so if more exist |
| MCP `import_aws_public_ips` | `ADMIN`, `ASSETS_WRITE` | `csv`, `confirm` (default `false`), `allowMassRetire` |
| MCP `list_aws_public_ips` | reader roles, `ASSETS_READ` | Same parameters as the `GET` |

Scan targets: see [Integration results](INTEGRATION_RESULTS.md#scan-targets-and-states) (`awsIps`,
`includeUnscannable`, `kind`).
