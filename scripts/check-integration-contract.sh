#!/usr/bin/env bash
# Opt-in, database-free contract checks. Never starts SecMan or reads vault credentials.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
if [[ "${1:-}" != "--run" ]]; then
    echo "No tests run. Pass --run only when test execution is authorized."
    exit 2
fi
github_python="${SECMAN_GITHUB_TEST_PYTHON:-extensions/secman_ai_github/.venv/bin/python}"
visual_python="${SECMAN_VISUAL_TEST_PYTHON:-extensions/secman_visual_check/.venv/bin/python}"
web_python="${SECMAN_WEB_TEST_PYTHON:-extensions/secman_web_check/.venv/bin/python}"
for client in secman_ai_github secman_visual_check secman_web_check secman_source; do
    cmp docs/contracts/integration-run-v1.json "extensions/$client/tests/fixtures/integration-run-v1.json"
done
cmp docs/contracts/integration-direct-run-v1.json extensions/secman_web_check/tests/fixtures/integration-direct-run-v1.json
# The Dependabot collector payload and the owner-resolution vectors are shared with secman_source byte for byte.
cmp docs/contracts/dependabot-snapshot-v1.json extensions/secman_source/tests/fixtures/dependabot-snapshot-v1.json
cmp docs/contracts/github-owner-resolution-v1.json extensions/secman_source/tests/fixtures/github-owner-resolution-v1.json
# The GitHub notification mails render from the same bytes in SecMan and in secman_source (design 6.4).
for template in digest new-critical oversight; do
    for part in txt html; do
        cmp "src/backendng/src/main/resources/email-templates/github-repo-$template.$part" \
            "extensions/secman_source/src/secman/dependabot/templates/github-repo-$template.$part"
    done
done
./gradlew :backendng:test \
    --tests '*IntegrationRunValidatorTest' \
    --tests '*IntegrationRunWriterTest' \
    --tests '*IntegrationDirectRunIntegrationTest' \
    --tests '*IntegrationHealthNotifierTest' \
    --tests '*IntegrationHealthRepositoryTest' \
    --tests '*IntegrationRelaySnapshotTest' \
    --tests '*GithubOwnerResolutionVectorsTest' \
    --tests '*GithubContractVectorsTest' \
    --tests '*DependabotSnapshotValidatorTest' \
    --tests '*GithubCollectorServiceTest' \
    --tests '*GithubCollectorOwnersTest' --console=plain
"$github_python" -m pytest extensions/secman_ai_github/tests/test_integration_results.py \
    extensions/secman_ai_github/tests/test_cli_integration_results.py -q
"$visual_python" -m pytest extensions/secman_visual_check/tests/test_secman_integration_results.py -q
"$web_python" -m pytest extensions/secman_web_check/tests/test_secman_integration_results.py extensions/secman_web_check/tests/test_contract_conformance.py extensions/secman_web_check/tests/test_secman_direct.py extensions/secman_web_check/tests/test_delivery.py extensions/secman_web_check/tests/test_integration_outbox.py -q

"${SECMAN_SOURCE_TEST_PYTHON:-extensions/secman_source/.venv/bin/python}" -m pytest extensions/secman_source/tests/test_integration_results.py extensions/secman_source/tests/test_integration_outbox.py \
    extensions/secman_source/tests/test_dependabot_submit.py extensions/secman_source/tests/test_owner_resolution_vectors.py -q
