# Create an AWS account for an email address

`scripts/cyberdef/account-create.sh` maps a 12-digit AWS account to an email address through MCP
`import_user_mappings` with a single entry. This is the same path as the REST bulk import and the
`secman manage-user-mappings` CLI. Needs **ADMIN** and User Delegation. Credentials: [README.md](README.md).

```bash
scripts/cyberdef/account-create.sh --email owner@yourcompany.example --account 123456789012 --print-request
scripts/cyberdef/account-create.sh --email owner@yourcompany.example --account 123456789012 --dry-run
scripts/cyberdef/account-create.sh --email owner@yourcompany.example --account 123456789012 \
  --display-name DevOps-x
```

| Option | Meaning |
|---|---|
| `--email` | the account's user; the user need not exist yet |
| `--account` | 12 digits, checked locally |
| `--display-name` | account name. Also links the account to the workgroup `aws-<name>` and **creates that workgroup when missing**, see [AWS_ACCOUNT_WORKGROUP_LINKING.md](../AWS_ACCOUNT_WORKGROUP_LINKING.md). |
| `--owner-email` | explicit account owner, not the AWS root email |
| `--dry-run` | SecMan validates, nothing is stored |

## Result

The import summary as JSON: `totalProcessed`, `created`, `createdPending`, `skipped`, `errors`,
`newAccounts`. `created` means the user exists and the mapping is active; `createdPending` means the
user does not exist yet and the mapping applies when you run `user-create.sh` for that email.
`skipped` means the mapping already existed (safe to rerun). A non-empty `errors` makes the script
exit 3.

The script requests no welcome mail, onboarding or risk assessment, so nobody is mailed. It maps the
account only; it does not create anything in AWS.

## Create user and account together

```bash
scripts/cyberdef/user-create.sh --email owner@yourcompany.example
scripts/cyberdef/account-create.sh --email owner@yourcompany.example --account 123456789012
```
