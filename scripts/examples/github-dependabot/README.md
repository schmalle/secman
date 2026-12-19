# GitHub Dependabot examples

Runnable examples for the Dependabot owner-notification feature. The feature itself is described in
[`docs/GITHUB_REPOS.md`](../../../docs/GITHUB_REPOS.md); these scripts are the shortest way to try each step
and a starting point for your own automation. All values in them are fake. Secrets are never stored here:
they come from Proton Pass (`pass-cli`) or the environment at run time and are never echoed.

Every script has a usage header (`--help`), `set -euo pipefail`, and defaults to the safe side: previews and
dry runs first, writes only on request.

| File | What it does | Writes? |
|---|---|---|
| `import.sh` | Starts the GitHub import, waits, prints the run summary and the latest runs | updates repository and alert tables only |
| `notify-preview.sh` | Dry run of the three owner policies with a mandatory `--allowed-domains` | nothing |
| `notify-send.sh` | Preview, typed confirmation, send, then `--retry-failed` | sends mail |
| `owners.sh` | Owner discovery (dry run unless `--apply`), contact list, confirm a contact, add an identity link | only with `--apply` |
| `mcp.sh` | One JSON-RPC call per GitHub MCP tool, with `X-MCP-User-Email` and the API key from the environment | write tools only with `--apply`; they use throwaway rows |
| `webhook-test.sh` | Sends one signed sample webhook delivery to check URL, secret and the 202 answer | queues one delivery |
| `identity-links.example.csv` | Format for `manage-github-identities import --file` (`instance,login,email`) | - |
| `owner-mappings.example.csv` | Format for `manage-github-owner-mappings import --file` (`owner,email`) | - |

## Running

The CLI scripts go through `./scripts/secman`, which injects the credentials from Proton Pass. Build the jar once:

```bash
./gradlew :cli:shadowJar
scripts/examples/github-dependabot/import.sh --timeout 30m
scripts/examples/github-dependabot/notify-preview.sh --allowed-domains corp.example
scripts/examples/github-dependabot/notify-send.sh --policy digest --allowed-domains corp.example
scripts/examples/github-dependabot/owners.sh --repo acme/payments            # discovery dry run + contacts
scripts/examples/github-dependabot/owners.sh --repo acme/payments --link alice-fake=alice.fake@corp.example --apply
```

`mcp.sh` and `webhook-test.sh` call HTTP endpoints directly, so they need the host and secret in the environment:

```bash
pass-cli run --env-file secmanpp.env -- scripts/examples/github-dependabot/mcp.sh --as you@corp.example
pass-cli run --env-file secmanpp.env -- scripts/examples/github-dependabot/mcp.sh --as you@corp.example --apply
scripts/examples/github-dependabot/mcp.sh --print-request preview_github_repo_notifications   # no network
```

The MCP API key needs `User Delegation` and, for the full tour, the permissions `VULNERABILITIES_READ`,
`INTEGRATIONS_READ`, `INTEGRATIONS_WRITE` and `NOTIFICATIONS_SEND`. `mcp.sh` does not create a connection or set a
private key or webhook secret (secrets never travel over MCP; use Admin -> GitHub App) and it does not call
`submit_github_dependabot_snapshot` (the `secman_source collect --submit` collector does).

## Domain filter

`--allowed-domains` takes exact domains; subdomains are not implied. Omitted means no restriction, empty means
nothing is allowed. The server may add a ceiling with `SECMAN_GITHUB_NOTIFY_ALLOWED_DOMAINS`; the effective filter is
the intersection. `notify-preview.sh` and `notify-send.sh` insist on the option so the filter is always a conscious choice.

## Where the test suite uses them

`scripts/test/test-e2e-github-dependabot.sh` and `test-e2e-mcp-github-dependabot.sh` exercise the same flows against a
fake GitHub; see the skill `/github-dependabot-e2e` and `docs/TESTING.md`.
