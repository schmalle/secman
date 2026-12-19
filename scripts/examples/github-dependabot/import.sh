#!/usr/bin/env bash
# Starts the GitHub import (all enabled connections), waits for it and prints the run summary.
#
# Usage:
#   import.sh [--no-wait] [--timeout 30m] [--instance HOST]
#
#   --no-wait        only start the run and print its id
#   --timeout DUR    longest wait, e.g. 90s, 30m, 2h (default 30m); the import keeps running in the backend
#   --instance HOST  after the run, list the repositories of this instance (e.g. github.com)
#
# The import only reads from GitHub and updates SecMan's repository and alert tables, so it has no dry run.
# Credentials and SECMAN_HOST come from the environment at run time; with Proton Pass run it as
#   pass-cli run --env-file secmanpp.env -- scripts/examples/github-dependabot/import.sh
# (./scripts/secman does that wrapping itself, so this script works from a plain shell too).
# Needs the CLI jar: ./gradlew :cli:shadowJar
set -euo pipefail

SECMAN="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)/scripts/secman"
WAIT=(--wait) TIMEOUT="30m" INSTANCE=""
while (( $# > 0 )); do
    case "$1" in
        --help|-h) sed -n '2,15p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 0 ;;
        --no-wait) WAIT=(--no-wait) ;;
        --timeout) TIMEOUT="${2:?--timeout needs a value}"; shift ;;
        --instance) INSTANCE="${2:?--instance needs a value}"; shift ;;
        *) echo "Unknown option: $1" >&2; exit 2 ;;
    esac
    shift
done
[[ "$TIMEOUT" =~ ^[0-9]+[smh]$ ]] || { echo "--timeout must look like 90s, 30m or 2h" >&2; exit 2; }
[[ -x "$SECMAN" ]] || { echo "Wrapper not found: $SECMAN" >&2; exit 1; }

echo "Starting the GitHub import ..."
"$SECMAN" import-github-repos "${WAIT[@]}" --timeout "$TIMEOUT"

if [[ "${WAIT[0]}" == "--wait" ]]; then
    echo
    echo "Latest runs:"
    "$SECMAN" github-import-runs --limit 3
    if [[ -n "$INSTANCE" ]]; then
        echo
        echo "Repositories of $INSTANCE with an open alert:"
        "$SECMAN" list-github-repos --instance "$INSTANCE" --min-severity low
    fi
fi
