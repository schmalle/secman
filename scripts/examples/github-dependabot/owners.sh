#!/usr/bin/env bash
# Owner resolution walk-through for one repository: discovery dry run, the contacts SecMan found,
# confirming one, and linking a GitHub login to a corporate address.
#
# Usage:
#   owners.sh --repo owner/name [--instance HOST] [--confirm CONTACT_ID] [--link LOGIN=EMAIL] [--apply]
#
#   --repo owner/name      the repository to look at (required)
#   --confirm CONTACT_ID   confirm this candidate (id from the contact list)
#   --link LOGIN=EMAIL     add an identity link: a GitHub login and its verified corporate address
#   --apply                actually run discovery and perform --confirm / --link; without it discovery is a
#                          dry run and the two writes are only printed
#
# Order of evidence SecMan uses: custom property `owner-email`, CODEOWNERS, direct admins and team
# maintainers, then verified commits; a login becomes an address only through an identity link,
# the register or an owner mapping. Needs ADMIN (links) or VULN/SECCHAMPION (contacts).
# Credentials and SECMAN_HOST come from the environment (see import.sh). Needs the CLI jar.
set -euo pipefail

SECMAN="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)/scripts/secman"
REPO="" INSTANCE="" CONTACT="" LINK="" APPLY=false
while (( $# > 0 )); do
    case "$1" in
        --help|-h) sed -n '2,16p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 0 ;;
        --repo) REPO="${2:?--repo needs owner/name}"; shift ;;
        --instance) INSTANCE="${2:?--instance needs a value}"; shift ;;
        --confirm) CONTACT="${2:?--confirm needs a contact id}"; shift ;;
        --link) LINK="${2:?--link needs LOGIN=EMAIL}"; shift ;;
        --apply) APPLY=true ;;
        *) echo "Unknown option: $1" >&2; exit 2 ;;
    esac
    shift
done
[[ "$REPO" =~ ^[A-Za-z0-9][A-Za-z0-9_-]*/[A-Za-z0-9_.-]+$ ]] || { echo "--repo must look like owner/name" >&2; exit 2; }
[[ -z "$CONTACT" || "$CONTACT" =~ ^[0-9]+$ ]] || { echo "--confirm takes a numeric contact id" >&2; exit 2; }
[[ -z "$LINK" || "$LINK" =~ ^[A-Za-z0-9][A-Za-z0-9_-]*=[^[:space:]=]+@[^[:space:]=]+$ ]] || { echo "--link must look like login=name@corp.example" >&2; exit 2; }
INSTANCE_ARGS=()
[[ -z "$INSTANCE" ]] || INSTANCE_ARGS=(--instance "$INSTANCE")

echo "=== 1. discovery ($([[ "$APPLY" == true ]] && echo "writes candidates" || echo "dry run"))"
DISCOVERY_ARGS=(--repo "$REPO" ${INSTANCE_ARGS[@]+"${INSTANCE_ARGS[@]}"})
[[ "$APPLY" == true ]] || DISCOVERY_ARGS+=(--dry-run)
"$SECMAN" github-owner-discovery "${DISCOVERY_ARGS[@]}"

echo; echo "=== 2. contacts of $REPO"
"$SECMAN" github-repo-contacts --repo "$REPO" ${INSTANCE_ARGS[@]+"${INSTANCE_ARGS[@]}"}

if [[ -n "$CONTACT" ]]; then
    echo; echo "=== 3. confirm contact $CONTACT"
    if [[ "$APPLY" == true ]]; then
        "$SECMAN" github-repo-contacts confirm --repo "$REPO" ${INSTANCE_ARGS[@]+"${INSTANCE_ARGS[@]}"} --contact "$CONTACT"
    else
        echo "would run: secman github-repo-contacts confirm --repo $REPO --contact $CONTACT   (add --apply)"
    fi
fi

if [[ -n "$LINK" ]]; then
    login="${LINK%%=*}" email="${LINK#*=}"
    echo; echo "=== 4. identity link $login -> $email"
    if [[ "$APPLY" == true ]]; then
        "$SECMAN" manage-github-identities add --login "$login" --email "$email" ${INSTANCE_ARGS[@]+"${INSTANCE_ARGS[@]}"}
    else
        echo "would run: secman manage-github-identities add --login $login --email $email   (add --apply)"
    fi
fi
