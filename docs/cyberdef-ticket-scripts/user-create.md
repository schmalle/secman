# Create a user

`scripts/cyberdef/user-create.sh` creates a local SecMan user through MCP `add_user`. The delegated
caller must hold **ADMIN**; the MCP key needs User Delegation. Credentials come from Proton Pass as
described in [README.md](README.md).

```bash
scripts/cyberdef/user-create.sh --email new.user@yourcompany.example --print-request   # local preview
scripts/cyberdef/user-create.sh --email new.user@yourcompany.example
scripts/cyberdef/user-create.sh --email analyst@yourcompany.example --username analyst \
  --role USER --role CYBERDEF --mfa
```

| Option | Meaning |
|---|---|
| `--email` | required; checked locally, SecMan re-checks and rejects a duplicate (`DUPLICATE_ERROR`) |
| `--username` | unique; defaults to the email address |
| `--role` | repeatable. Without it SecMan assigns `USER`, `VULN`, `REQ`. An unknown role fails locally. |
| `--mfa` | enable MFA |
| `--dry-run` | print the request (password masked), create nothing. SecMan has no server-side dry run for `add_user`. |

## Password

The password is never a flag. Set `SECMAN_NEW_USER_PASSWORD` (8 to 200 characters), or leave it
unset and the script generates a random one with `openssl rand` and prints it **once on stderr**.
Store it then; SecMan keeps only the BCrypt hash. `--print-request` and `--dry-run` mask it.

## Result

The user as JSON: `id`, `username`, `email`, `roles`, `authSource`, `mfaEnabled`. Creating the user
also applies any pending AWS account mappings saved for that email, see
[account-create.md](account-create.md). Errors start with the stable code: `ADMIN_REQUIRED`,
`DUPLICATE_ERROR`, `INVALID_ROLE`, `VALIDATION_ERROR`. There is no delete tool for users in these
scripts; remove a test user with the MCP tool `delete_user` or the admin UI.
