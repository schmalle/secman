# Azure AD workgroup import

From `src/adread`, preview the import with:

```bash
./run-import-workgroups.sh --dry-run
```

The launcher uses `uv` to install the locked Python dependencies (`requests`,
`truststore`, `azure-identity`, and their dependencies) into the local `.venv`
before starting `import-workgroups.sh`. No manual activation is needed. From
the repository root, use `./src/adread/run-import-workgroups.sh --dry-run`.

You need `uv`, Python 3.11 or newer (which `uv` can provision), and an
authenticated `pass-cli` with access to the Proton Pass entries used by the
importer. The Azure application needs Microsoft Graph application permissions
`Group.Read.All`, `GroupMember.Read.All`, and `User.Read.All`. SecMan writes
require an administrator account.

The preview reads Azure AD groups with the `AWS-` prefix and reports the plan
without writing to SecMan. To create or update the matching SecMan workgroups
and add their members, run:

```bash
./run-import-workgroups.sh
```

The existing Proton Pass importer skips TLS certificate verification for the
SecMan connection. See the [full AD import guide](../../docs/ADREAD.md) for
configuration and troubleshooting.
