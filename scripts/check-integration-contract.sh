#!/usr/bin/env bash
# Opt-in contract checks; no SecMan stack is started. A client that is not checked out is skipped.
#   --run              fixture comparison, backend tests in the disposable database of
#                      runbackendtests.sh (needs pass-cli and MariaDB), client tests
#   --run-no-backend   fixture comparison and client tests only
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
case "${1:-}" in
    --run) backend=1 ;;
    --run-no-backend) backend=0 ;;
    *)
        echo "No tests run. Pass --run or --run-no-backend only when test execution is authorized."
        exit 2
        ;;
esac

present() {
    [[ -d "extensions/$1" ]] && return 0
    echo "SKIP: extensions/$1 is not checked out here; its contract was not checked" >&2
    return 1
}

compare_fixture() {
    if present "$1"; then
        cmp "docs/contracts/$2" "extensions/$1/tests/fixtures/$2"
    fi
}

client_tests() {
    local client="$1" python="$2"
    shift 2
    if present "$client"; then
        "${python:-extensions/$client/.venv/bin/python}" -m pytest "${@/#/extensions/$client/tests/}" -q
    fi
}

for client in secman_ai_github secman_visual_check secman_web_check secman_source; do
    compare_fixture "$client" integration-run-v1.json
done
compare_fixture secman_web_check integration-direct-run-v1.json
for client in secman_web_check secman_source; do
    compare_fixture "$client" integration-run-v2.json
    compare_fixture "$client" integration-direct-run-v2.json
done

if (( backend )); then
    ./scripts/runbackendtests.sh \
        --tests '*IntegrationRunValidatorTest' \
        --tests '*IntegrationRunWriterTest' \
        --tests '*IntegrationContractDigestTest' \
        --tests '*IntegrationDirectRunIntegrationTest' \
        --tests '*IntegrationExtensionResultsIntegrationTest' \
        --tests '*IntegrationHealthNotifierTest' \
        --tests '*IntegrationHealthRepositoryTest' \
        --tests '*IntegrationRelaySnapshotTest' --console=plain
fi

client_tests secman_ai_github "${SECMAN_GITHUB_TEST_PYTHON:-}" test_integration_results.py test_cli_integration_results.py
client_tests secman_visual_check "${SECMAN_VISUAL_TEST_PYTHON:-}" test_secman_integration_results.py
client_tests secman_web_check "${SECMAN_WEB_TEST_PYTHON:-}" test_secman_integration_results.py \
    test_contract_v2.py test_contract_conformance.py test_secman_direct.py test_delivery.py test_integration_outbox.py
client_tests secman_source "${SECMAN_SOURCE_TEST_PYTHON:-}" test_integration_results.py \
    test_integration_outbox.py test_integration_v2.py
