#!/usr/bin/env bash
# Sends one signed sample GitHub webhook delivery (dependabot_alert / created) to a SecMan endpoint, the
# way GitHub would, to check the URL, the secret and the 202 answer before the GitHub App is switched over.
#
# Usage:
#   webhook-test.sh [--dry-run] [--event NAME] [--delivery-id ID] [--repo-id N] [--installation-id N] [URL]
#
#   URL  the full webhook URL of the connection, e.g. https://secman.example.com/api/public/github/webhooks/3
#        (default: $SECMAN_HOST/api/public/github/webhooks/$SECMAN_GITHUB_CONNECTION_ID for a dev stack)
#
# The secret is read from the environment variable GITHUB_WEBHOOK_SECRET and is never printed or put on a
# command line. To keep it in Proton Pass, put `GITHUB_WEBHOOK_SECRET=pass://<vault>/<item>/<field>` in an
# env file and run: pass-cli run --env-file webhook.env -- ./webhook-test.sh <URL>
#
# --dry-run prints the curl command with the signature and secret redacted and sends nothing.
# The delivery id is random unless given; replaying the same id answers 200 "duplicate".
# Expected answers: 202 queued, 200 duplicate/ignored, 401 wrong secret or unknown connection,
# 404 webhooks switched off (SECMAN_GITHUB_WEBHOOKS_ENABLED), 413 body over the limit.
# The sample refers to a fake repository (id 424242) and installation; the worker finds neither on GitHub
# and records that, so nothing real is changed. Needs: curl, openssl.
set -euo pipefail

DRY_RUN=false EVENT=dependabot_alert DELIVERY="" REPO_ID=424242 INSTALLATION_ID=777001 URL=""
while (( $# > 0 )); do
    case "$1" in
        --help|-h) sed -n '2,22p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 0 ;;
        --dry-run) DRY_RUN=true ;;
        --event) EVENT="${2:?--event needs a value}"; shift ;;
        --delivery-id) DELIVERY="${2:?--delivery-id needs a value}"; shift ;;
        --repo-id) REPO_ID="${2:?--repo-id needs a value}"; shift ;;
        --installation-id) INSTALLATION_ID="${2:?--installation-id needs a value}"; shift ;;
        -*) echo "Unknown option: $1" >&2; exit 2 ;;
        *) URL="$1" ;;
    esac
    shift
done

[[ "$REPO_ID" =~ ^[0-9]+$ && "$INSTALLATION_ID" =~ ^[0-9]+$ ]] || { echo "ids must be numbers" >&2; exit 2; }
[[ "$EVENT" =~ ^[a-z_]{1,64}$ ]] || { echo "invalid event name" >&2; exit 2; }
if [[ -z "$URL" ]]; then
    : "${SECMAN_HOST:?give the webhook URL as an argument or set SECMAN_HOST and SECMAN_GITHUB_CONNECTION_ID}"
    : "${SECMAN_GITHUB_CONNECTION_ID:?set SECMAN_GITHUB_CONNECTION_ID or give the URL}"
    URL="${SECMAN_HOST%/}/api/public/github/webhooks/$SECMAN_GITHUB_CONNECTION_ID"
fi
[[ "$URL" =~ ^https?://[^[:space:]]+$ ]] || { echo "the URL must start with http:// or https://" >&2; exit 2; }
[[ -n "$DELIVERY" ]] || DELIVERY="example-$(openssl rand -hex 8)"
[[ "$DELIVERY" =~ ^[A-Za-z0-9-]{8,64}$ ]] || { echo "delivery id must be 8-64 letters, digits or dashes" >&2; exit 2; }

for tool in curl openssl; do command -v "$tool" >/dev/null || { echo "Required command not found: $tool" >&2; exit 1; }; done

SECRET="${GITHUB_WEBHOOK_SECRET:-}"
[[ -n "$SECRET" ]] || { echo "GITHUB_WEBHOOK_SECRET is not set (see --help)" >&2; exit 1; }
[[ "$SECRET" != pass://* ]] || { echo "GITHUB_WEBHOOK_SECRET is an unresolved pass:// reference; run under: pass-cli run --env-file <file> -- $0" >&2; exit 1; }

WORK="$(umask 077 && mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
printf '{"action":"created","repository":{"id":%s},"installation":{"id":%s}}' "$REPO_ID" "$INSTALLATION_ID" > "$WORK/body.json"
# The key goes to openssl through a mode-600 file so it never appears in the process list.
printf '%s' "$SECRET" > "$WORK/key"
SIGNATURE="sha256=$(openssl dgst -sha256 -mac HMAC -macopt "hexkey:$(od -An -tx1 -v "$WORK/key" | tr -d ' \n')" -hex < "$WORK/body.json" | sed 's/^.*= //')"

printf '%s' "-sS -X POST $URL -H 'Content-Type: application/json' -H 'X-GitHub-Event: $EVENT' -H 'X-GitHub-Delivery: $DELIVERY' -H 'X-Hub-Signature-256: sha256=<redacted>' --data-binary @body.json" > "$WORK/shown"
if [[ "$DRY_RUN" == true ]]; then
    echo "curl $(cat "$WORK/shown")"
    echo "body: $(cat "$WORK/body.json")"
    exit 0
fi

status="$(curl -sS -o "$WORK/answer" -w '%{http_code}' -X POST "$URL" \
    -H 'Content-Type: application/json' -H "X-GitHub-Event: $EVENT" -H "X-GitHub-Delivery: $DELIVERY" \
    -H "X-Hub-Signature-256: $SIGNATURE" --data-binary "@$WORK/body.json")"
echo "HTTP $status (delivery $DELIVERY): $(head -c 300 "$WORK/answer")"
case "$status" in
    202|200) exit 0 ;;
    401) echo "401: the secret does not match the connection, or the connection id is unknown or disabled." >&2 ;;
    404) echo "404: webhooks are switched off on the server (SECMAN_GITHUB_WEBHOOKS_ENABLED=true) or the URL is wrong." >&2 ;;
    413) echo "413: the body is over secman.github.webhooks.max-body-bytes." >&2 ;;
esac
exit 1
