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

## Check servers again and again

The import above is a one-time check. `scripts/scan-recurring.sh` in `extensions/secman_web_check`
repeats it: it asks SecMan for **every asset with a web address**, checks each one and sends the
results back. You keep no server list of your own. SecMan itself starts nothing; your computer's
scheduler does.

**Only scan hosts you are authorized to scan.** "All assets with a web address" can include servers of
suppliers or partners. Read the list first (`/integrations`, tab **Scan health**) and exclude what is
not yours.

Log in with a SecMan user that has the role `ADMIN` or `VULN`. A `VULN` user only gets its own assets.
The backend must be updated first; the script stops with a message against an older SecMan.

### Give the script its login

The password is never typed into the script or the scheduler. Use one of two stores.

**Proton Pass.** Create a file outside any repository, for example `~/.config/secman/pass.env`, with
references (not the values):

```bash
SECMAN_URL=pass://YourVault/SECMAN/URL
SECMAN_USERNAME=pass://YourVault/SECMAN/USERNAME
SECMAN_PASSWORD=pass://YourVault/SECMAN/PASSWORD
```

**AWS Secrets Manager.** Store one JSON secret with the keys `SECMAN_URL`, `SECMAN_USERNAME` and
`SECMAN_PASSWORD`.

### Try it, then run it

```bash
cd extensions/secman_web_check
# Show the command without running anything
./scripts/scan-recurring.sh --env-file ~/.config/secman/pass.env --dry-run
# Proton Pass
./scripts/scan-recurring.sh --env-file ~/.config/secman/pass.env
# AWS Secrets Manager
./scripts/scan-recurring.sh --secret-id prod/secman/web-check --region eu-central-1
```

By default only the post-quantum TLS check runs. `--security` runs the passive baseline scan instead.
No attack-like ("active") checks are added.

### Leave hosts out

Write one host per line into a file. `*.example.net` covers every subdomain, but not `example.net`
itself. An unreadable line stops the run, so that no excluded host is scanned by mistake.

```text
legacy.example.com
*.partner.example.net
```

```bash
./scripts/scan-recurring.sh --env-file ~/.config/secman/pass.env --exclude-hosts-file exclude-hosts.txt
```

### Private addresses

Servers whose name points to a private or local network address are not contacted. SecMan shows them as
**Skipped**. If they are your own and you want them checked, add the option after `--`:

```bash
./scripts/scan-recurring.sh --env-file ~/.config/secman/pass.env -- --allow-private-targets
```

An `http://` address without a port (or with port 80) is checked at `https://<host>:443`. An `http://`
address with another port is skipped, because there is no TLS to judge.

### Schedule it

Ready examples are in `extensions/secman_web_check/examples/schedule/`. Replace the paths before use.

| System | Files |
|---|---|
| cron | `crontab.example` |
| Linux systemd | `secman-web-check.service`, `secman-web-check.timer` |
| macOS launchd | `com.example.secman-web-check.plist` |

cron, daily at 02:00 (`crontab -e`):

```text
0 2 * * * /opt/secman_web_check/scripts/scan-recurring.sh --env-file /etc/secman-web-check/pass.env >>/var/log/secman-web-check.log 2>&1
```

systemd:

```bash
sudo cp examples/schedule/secman-web-check.service examples/schedule/secman-web-check.timer /etc/systemd/system/
sudo systemctl daemon-reload && sudo systemctl enable --now secman-web-check.timer
```

launchd:

```bash
cp examples/schedule/com.example.secman-web-check.plist ~/Library/LaunchAgents/
launchctl load ~/Library/LaunchAgents/com.example.secman-web-check.plist
```

### Exit codes

| Code | Meaning |
|---|---|
| 0 | Done |
| 2 | Something went wrong in operation, or another run is still active |
| 3 | Everything was delivered, but some targets were only partly checked or failed |

Skipped targets are counted and do not change the code. The systemd example treats 3 as success;
SecMan shows which targets need attention.

## Do the checks run on time?

Open **Integration Results** (`/integrations`), tab **Scan health** (`ADMIN`, `VULN`, `SECCHAMPION`).
Every asset with a web address is in exactly one state:

| State | Meaning |
|---|---|
| **Never scanned** | Never checked |
| **Up to date** | The last successful check is recent enough |
| **Failing** | The last check failed or was incomplete |
| **Overdue** | No successful check within the allowed time |
| **Skipped on purpose** | Left out on purpose recently; not a failure and not overdue |

The allowed time is 192 hours (8 days) by default, so a weekly schedule is enough. An `ADMIN` can change
it per scanner. The same list is available as `GET /api/integrations/v1/scan-targets?mode=pqc` and as
the MCP tool `list_scan_targets`.

Imported [AWS public IPs](AWS_PUBLIC_IPS.md) are part of this probe by default, except NAT gateways
and retired addresses. A bare address sends no host name, so the result can differ from the one for
the name behind it.

## How you are told

- **Owner mail** about servers that are not ready: see [Mail to owners](#mail-to-owners).
- **Chat** (Slack, Telegram): subscribe to **Post-quantum readiness got worse**, **Integration scan
  failed or partial** and **Integration coverage stale** in your notification settings.
- **Overdue alert:** SecMan looks every five minutes and sends **one** message for all targets that
  became overdue since the last look. A new successful check clears the mark.

## Trend over time

The **Trend** tab of the PQC page shows how many servers had which verdict at the end of each week
(1 to 104 weeks). It is also available as `GET /api/pqc/trend?weeks=12` and the MCP tool
`get_pqc_trend`. Read it with these limits in mind:

- Only scanned servers count. The chart says nothing about servers nobody checks.
- A server not checked for 30 days before the end of a week does not count for that week.
- A pause in scanning inside an unchanged status is not visible, if scanning resumed before the week
  ended. Use **Scan health** to see whether checks ran on time.
- A probe without a usable answer never replaces a known result.
- Old periods are removed after 730 days (`SECMAN_PQC_HISTORY_DAYS`).

## Reading the page

Visible to `ADMIN`, `VULN` and `SECCHAMPION`. `VULN` users see only their own assets.

- **Assets** shows one row per server. Click a tile to filter by verdict.
- **Endpoints** shows every checked host and port with technical details.
- **Export to Excel** saves all rows that match the current filter.
- **Notify owners** (`ADMIN`) shows who would get mail. Nothing is sent until you press **Send mail**.

AI clients read the same data through the MCP tools `list_pqc_assets`, `get_pqc_summary`,
`list_pqc_observations` and `get_pqc_trend`. `send_pqc_owner_notifications` (`ADMIN`) only shows who
would get mail unless it is called with `confirm: true`.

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
