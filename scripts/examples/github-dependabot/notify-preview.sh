#!/usr/bin/env bash
# Previews every owner-notification policy; nothing is sent and nothing is written.
#
# Usage:
#   notify-preview.sh --allowed-domains corp.example[,other.example] [--min-severity high] [--repo owner/name]
#
#   --allowed-domains LIST  required: exact domains that may receive mail (subdomains are not implied)
#   --min-severity LEVEL    critical, high (default) or medium; low is never notified
#   --repo owner/name       preview one repository only
#
# Runs `notify-github-repo-owners --dry-run` for digest, non-decrease and new-critical. The preview plans
# exactly what a send would mail, including the oversight mail to the ADMIN and SECCHAMPION users.
# Credentials and SECMAN_HOST come from the environment (see import.sh). Needs the CLI jar.
set -euo pipefail

SECMAN="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)/scripts/secman"
DOMAINS="" SEVERITY="high" REPO=""
while (( $# > 0 )); do
    case "$1" in
        --help|-h) sed -n '2,13p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 0 ;;
        --allowed-domains) DOMAINS="${2:?--allowed-domains needs a value}"; shift ;;
        --min-severity) SEVERITY="${2:?--min-severity needs a value}"; shift ;;
        --repo) REPO="${2:?--repo needs owner/name}"; shift ;;
        *) echo "Unknown option: $1" >&2; exit 2 ;;
    esac
    shift
done
[[ -n "$DOMAINS" ]] || { echo "--allowed-domains is required (a preview must show what the filter does)" >&2; exit 2; }
[[ "$DOMAINS" =~ ^[A-Za-z0-9.,-]+$ ]] || { echo "--allowed-domains takes a comma-separated list of domains" >&2; exit 2; }
[[ "$SEVERITY" =~ ^(critical|high|medium)$ ]] || { echo "--min-severity must be critical, high or medium" >&2; exit 2; }
EXTRA=()
[[ -z "$REPO" ]] || EXTRA=(--repo "$REPO")

for policy in digest non-decrease new-critical; do
    echo "=== policy: $policy (dry run)"
    "$SECMAN" notify-github-repo-owners --policy "$policy" --dry-run \
        --allowed-domains "$DOMAINS" --min-severity "$SEVERITY" ${EXTRA[@]+"${EXTRA[@]}"}
    echo
done
