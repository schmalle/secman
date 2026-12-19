#!/usr/bin/env bash
# Sends the owner notifications for one policy: preview, confirmation, send, then retry of failed mails.
#
# Usage:
#   notify-send.sh --policy digest|non-decrease|new-critical --allowed-domains corp.example[,...]
#                  [--min-severity high] [--repo owner/name] [--yes]
#
# 1. a dry run shows the owner and oversight mails
# 2. you confirm by typing "send" (or pass --yes for an unattended run, e.g. a reviewed cron job)
# 3. the real send; an identical second send mails nobody (alreadySent)
# 4. --retry-failed resends the failed mails of the current period, at most 5 attempts each
#
# Without --yes and without a terminal nothing is sent. Needs an ADMIN or SECCHAMPION login.
# Credentials and SECMAN_HOST come from the environment (see import.sh). Needs the CLI jar.
set -euo pipefail

SECMAN="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)/scripts/secman"
POLICY="" DOMAINS="" SEVERITY="high" REPO="" ASSUME_YES=false
while (( $# > 0 )); do
    case "$1" in
        --help|-h) sed -n '2,14p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 0 ;;
        --policy) POLICY="${2:?--policy needs a value}"; shift ;;
        --allowed-domains) DOMAINS="${2:?--allowed-domains needs a value}"; shift ;;
        --min-severity) SEVERITY="${2:?--min-severity needs a value}"; shift ;;
        --repo) REPO="${2:?--repo needs owner/name}"; shift ;;
        --yes) ASSUME_YES=true ;;
        *) echo "Unknown option: $1" >&2; exit 2 ;;
    esac
    shift
done
[[ "$POLICY" =~ ^(digest|non-decrease|new-critical)$ ]] || { echo "--policy must be digest, non-decrease or new-critical" >&2; exit 2; }
[[ "$DOMAINS" =~ ^[A-Za-z0-9.,-]+$ ]] || { echo "--allowed-domains is required: a comma-separated list of domains" >&2; exit 2; }
[[ "$SEVERITY" =~ ^(critical|high|medium)$ ]] || { echo "--min-severity must be critical, high or medium" >&2; exit 2; }
COMMON=(--policy "$POLICY" --allowed-domains "$DOMAINS" --min-severity "$SEVERITY")
[[ -z "$REPO" ]] || COMMON+=(--repo "$REPO")

echo "=== preview"
"$SECMAN" notify-github-repo-owners "${COMMON[@]}" --dry-run

if [[ "$ASSUME_YES" != true ]]; then
    [[ -t 0 ]] || { echo "No terminal to confirm on; nothing was sent. Re-run with --yes to send unattended." >&2; exit 1; }
    read -r -p 'Type "send" to mail the owners and the oversight recipients above: ' answer
    [[ "$answer" == "send" ]] || { echo "Cancelled; nothing was sent."; exit 0; }
fi

echo "=== send"
"$SECMAN" notify-github-repo-owners "${COMMON[@]}"

echo "=== retry failed mails of this period"
"$SECMAN" notify-github-repo-owners "${COMMON[@]}" --retry-failed
