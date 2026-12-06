# MCP example scripts

Small shell clients for SecMan's MCP endpoint (`POST /mcp`, JSON-RPC 2.0).
They need `curl` and `jq`.

| Script | Purpose |
|---|---|
| `get-assets.sh` | Calls `get_assets` and prints the JSON result |
| `get-vulnerabilities.sh` | Calls `get_vulnerabilities` and prints the JSON result |
| `demo.sh` | Runs `get-assets.sh` with host, user and key passed as arguments |
| `lib.sh` | Shared helpers; sourced by the scripts above, not run directly |

## Configuration

`get-assets.sh` and `get-vulnerabilities.sh` read the environment:

| Variable | Meaning |
|---|---|
| `SECMAN_HOST` | Host or URL; a bare host gets `https://`, a trailing `/mcp` is accepted |
| `SECMAN_MCP_KEY` | MCP API key (`ASSETS_READ` and/or `VULNERABILITIES_READ`) |
| `SECMAN_MCP_USER_EMAIL` | Email of the user the key delegates to; results follow that user's access |
| `SECMAN_INSECURE=1` | Optional: skip TLS verification (self-signed certificates only) |
| `SECMAN_SECRET_BACKEND=aws` | Optional: read the three values above from AWS Secrets Manager instead ([details](../../docs/MCP_TEST_SCRIPTS.md)) |

## Usage

```bash
export SECMAN_HOST=secman.example.com
export SECMAN_MCP_USER_EMAIL=you@example.com
read -rs SECMAN_MCP_KEY && export SECMAN_MCP_KEY

./get-assets.sh --name web --page-size 50
./get-vulnerabilities.sh --severity Critical --severity High
```

`get-assets.sh` options: `--name --type --ip --owner --group --page --page-size`.
`get-vulnerabilities.sh` options: `--severity` (repeatable), `--cve-id`, `--asset-id`, `--page`, `--page-size`.
Page size is capped at 500 by the server.

### demo.sh

```bash
./demo.sh HOST USER_EMAIL [MCP_KEY] [get-assets.sh options...]
./demo.sh https://secman.example.com you@example.com --page-size 10   # key from SECMAN_MCP_KEY
```

`demo.sh` always sets `SECMAN_INSECURE=1`. A key passed as an argument is visible
in shell history and the process list, so prefer exporting `SECMAN_MCP_KEY`.

## Notes

- Without filters, `get_assets` shows the current inventory (assets observed in
  the last 24 hours); name/type/ip/owner/group filters search all stored assets.
- An empty result can mean the delegated user has no visible assets, or the
  instance has none stored.
