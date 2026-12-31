# Post-quantum readiness

SecMan shows which of your servers already protect their connections against future quantum
computers, and can mail the owners of those that do not.

## Why it matters

Someone can record encrypted traffic today and decrypt it once a large enough quantum computer
exists. A server avoids this by agreeing on keys with a *hybrid post-quantum key exchange*, usually
`X25519MLKEM768`. Many web servers and load balancers support it after an update.

## What the verdicts mean

| Verdict | Meaning | What to do |
|---|---|---|
| **Ready** | All checked endpoints use a post-quantum key exchange | Nothing |
| **Partly ready** | An endpoint can do it, but picks the classical method when offered both | Put `X25519MLKEM768` first in the server's group list |
| **Not ready** | An endpoint offers only classical key exchange, or no TLS 1.3 | Enable TLS 1.3 and `X25519MLKEM768` |
| **Unknown** | An endpoint could not be judged, for example because of a timeout | Scan again |

If endpoints of one server differ, the worst one decides, in the order Not ready, Partly ready,
Unknown, Ready.

The verdict covers the **TLS key exchange only**. It says nothing about certificates, SSH, stored data
or the application. A server that was never scanned is not listed and is not counted as ready.

## First import in five minutes

You need the `extensions/secman_web_check` repository, [`uv`](https://docs.astral.sh/uv/) and a SecMan
user with the role `ADMIN` or `VULN`. Only `ADMIN` can create servers that SecMan does not know yet.

1. List your servers in a CSV file. Scan only systems you are authorized to scan.

   ```csv
   awsAccountNumber,target,owner
   111122223333,https://www.example.com/,platform-team@example.org
   ,https://www.example.org/,web-team@example.org
   ```

   `owner` is a SecMan user name or the email address of a SecMan user. The account number may be
   blank when an owner is given.

2. Try it without uploading anything:

   ```bash
   cd extensions/secman_web_check
   ./examples/pqc-import.sh --dry-run my-servers.csv
   ```

3. Import:

   ```bash
   export SECMAN_URL=https://secman.example.org SECMAN_USERNAME=scanner-user
   read -rs -p "SecMan password: " SECMAN_PASSWORD; export SECMAN_PASSWORD; echo
   ./examples/pqc-import.sh my-servers.csv
   ```

4. Open **PQC readiness** in SecMan (`/vulnerabilities/pqc`).

A server is matched by host name, and by AWS account if you gave one. The imported owner is used for
new servers and for servers that still have the placeholder owner `CLI-IMPORT`, and only when an `ADMIN`
user imports. It never replaces an owner that someone set.

## Reading the page

Visible to `ADMIN`, `VULN` and `SECCHAMPION`. `VULN` users see only their own assets.

- **Assets** shows one row per server. Click a tile to filter by verdict.
- **Endpoints** shows every checked host and port with technical details.
- **Export to Excel** saves all rows that match the current filter.
- **Notify owners** (`ADMIN`) shows who would get mail. Nothing is sent until you press **Send mail**.

AI clients can read the same list through the MCP tool `list_pqc_assets`. It cannot send mail.

## Mail to owners

Each owner gets one mail listing all their affected servers. A server is included when it is Not ready
or Partly ready, was checked in the last 30 days, and the owner has not been mailed about it since its
status changed or within the last 30 days. If nothing qualifies, no mail is sent.

**Who gets it:** for a server in an AWS account, the account's owners, members of workgroups granted the
account, and users it is shared with. If there are none, or the server has no account, the asset owner,
provided it is the user name or email address of an existing SecMan user.

**Send by hand.** `--dry-run` shows the recipients without sending:

```bash
./scripts/secman send-pqc-notifications --dry-run
./scripts/secman send-pqc-notifications --only-email platform-team@example.org
./scripts/secman send-pqc-notifications
```

`--force` also mails owners who were informed recently.

**Send automatically.** Automatic mail is off by default. Set this in the backend environment and
restart. SecMan then checks once a day at 06:50, backend server time:

```bash
SECMAN_PQC_OWNER_MAIL_ENABLED=true
```

Do a `--dry-run` first: the first real run mails every owner with an affected server. Every attempt is
listed in the notification log as **PQC Status**.

## Slack and Telegram

Subscribe to **Post-quantum readiness got worse** in your chat notification settings. A message is sent
when a single endpoint that supported post-quantum key exchange no longer does. First imports are silent.
The message contains only a link, because any user can subscribe.

## Common questions

**My server is not in the general asset list.** That list shows only servers seen in the last 24 hours.
Scan daily to keep a server there. It stays on the PQC page either way.

**Nobody received mail.** Run with `--dry-run`. Servers without a recipient are listed. Set an owner who
is a SecMan user, or map the AWS account to its owner.

**I fixed a server and it still shows Not ready.** Scan it again; the new result also closes the related
finding. A port that was switched off keeps its last result, because a missing answer proves nothing.
It stops causing mail after 30 days.

**The scan reports "inconclusive".** The probe got no usable answer. An earlier known result is kept.

**The import returns 404 or 409.** 404: the server is unknown or not visible to your user; use an `ADMIN`
user to create it. 409: several assets match, so add the AWS account number, or a newer result is
already stored.

## For developers

The request format, storage and API are described in
[INTEGRATION_RESULTS.md](INTEGRATION_RESULTS.md#post-quantum-tls-readiness). Deploy the backend before
the scanner. The full test runs on a disposable stack:

```bash
caffeinate -i ./scripts/test/run-isolated-e2e.sh -- ./scripts/test/test-e2e-pqc-readiness.sh
```
