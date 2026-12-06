#!/usr/bin/env bash
# Use case 1: create a ticket. Thin entry point over send-ticket.sh (same flags, same exit codes)
# so each use case has its own script. Documentation: docs/cyberdef-ticket-scripts/create.md
set -euo pipefail

CYBERDEF_PROG="$(basename "${BASH_SOURCE[0]}")" exec "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/send-ticket.sh" "$@"
