#!/usr/bin/env bash
# Self-test for scripts/lib/mcp-credentials.sh: stub pass-cli and aws, no vault, no AWS, no stack.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
export HOME="$WORK/home"
BIN="$HOME/.local/bin"            # aws-secrets.sh puts $HOME/.local/bin first on PATH
mkdir -p "$BIN" "$WORK/repo/scripts/lib"
cp "$REPO_ROOT/scripts/lib/mcp-credentials.sh" "$REPO_ROOT/scripts/lib/aws-secrets.sh" "$WORK/repo/scripts/lib/"
: > "$WORK/repo/secmanpp.env"
export PATH="$BIN:$PATH"

KEY="fixture-key-9f3a7c"
URL="https://secman.example.invalid"
export STUB_LOG="$WORK/calls.log"

cat > "$BIN/pass-cli" <<'STUB'
#!/usr/bin/env bash
echo "pass-cli $*" >> "$STUB_LOG"
shift   # run
[[ "$1" == "--env-file" ]] && shift 2
[[ "$1" == "--" ]] && shift
if [[ "${STUB_PASS_SETS:-1}" == 1 ]]; then
    export SECMAN_BACKEND_URL="$STUB_URL" SECMAN_MCP_KEY="$STUB_KEY" SECMAN_ADMIN_EMAIL="admin@example.test"
fi
exec "$@"
STUB
cat > "$BIN/aws" <<'STUB'
#!/usr/bin/env bash
echo "aws $*" >> "$STUB_LOG"
cat "$STUB_AWS_SECRET"
STUB
chmod +x "$BIN/pass-cli" "$BIN/aws"
export STUB_URL="$URL" STUB_KEY="$KEY"

# The probe is a tiny script that behaves like a real client: strip --secrets, ensure credentials.
cat > "$WORK/repo/probe.sh" <<'PROBE'
#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
source "$ROOT/scripts/lib/mcp-credentials.sh"
secman_mcp_split_args "$@"
set -- ${SECMAN_MCP_ARGS[@]+"${SECMAN_MCP_ARGS[@]}"}
secman_mcp_ensure_credentials "$ROOT/probe.sh" "${PROBE_REQUIRE:-SECMAN_BACKEND_URL SECMAN_MCP_KEY}"
echo "ready backend=$SECMAN_SECRET_BACKEND key_length=${#SECMAN_MCP_KEY} rest=[$*]"
PROBE
chmod +x "$WORK/repo/probe.sh"

printf '{"SECMAN_BACKEND_BASE_URL":"%s","SECMAN_MCP_KEY":"%s","SECMAN_ADMIN_EMAIL":"admin@example.test","SECMAN_CYBERDEF_EMAIL":"cd@example.test"}' \
    "$URL" "$KEY" > "$WORK/secret-full.json"
printf '{"SECMAN_BACKEND_BASE_URL":"%s","SECMAN_MCP_KEY":"%s"}' "$URL" "$KEY" > "$WORK/secret-no-email.json"
export STUB_AWS_SECRET="$WORK/secret-full.json"

failures=0
pass() { echo "ok   - $1"; }
fail() { echo "FAIL - $1" >&2; failures=$((failures + 1)); }
# run_probe <env assignments...> -- <args>: output in $OUT, exit code in $RC, calls in $STUB_LOG
run_probe() {
    : > "$STUB_LOG"
    local envs=()
    while [[ "$1" != "--" ]]; do envs+=("$1"); shift; done
    shift
    RC=0
    OUT="$(env -u SECMAN_BACKEND_URL -u SECMAN_MCP_KEY -u SECMAN_SECRET_BACKEND -u SECMAN_MCP_CREDS_REEXEC \
        -u SECMAN_CYBERDEF_EMAIL -u SECMAN_ADMIN_EMAIL ${envs[@]+"${envs[@]}"} "$WORK/repo/probe.sh" "$@" 2>&1)" || RC=$?
}
calls() { grep -c "^$1" "$STUB_LOG" || true; }

run_probe SECMAN_BACKEND_URL="$URL" SECMAN_MCP_KEY="$KEY" -- --secrets aws keep --me
[[ $RC == 0 && "$(calls pass-cli)" == 0 && "$(calls aws)" == 0 ]] && pass "complete environment: no vault or AWS call" || fail "complete environment fetched anyway ($RC): $OUT"
[[ "$OUT" == *"rest=[keep --me]"* ]] && pass "the --secrets flag is stripped from the remaining arguments" || fail "flag not stripped: $OUT"

run_probe -- --secrets pass x
[[ $RC == 0 && "$(calls pass-cli)" == 1 && "$(calls aws)" == 0 ]] && pass "--secrets pass: one pass-cli run, no aws" || fail "pass path wrong ($RC): $OUT"
grep -q -- "--env-file $WORK/repo/secmanpp.env" "$STUB_LOG" && pass "pass-cli reads secmanpp.env" || fail "env file not used"
[[ "$OUT" == *"backend=pass"* && "$OUT" == *"rest=[x]"* ]] && pass "the re-executed script keeps its arguments" || fail "re-exec lost state: $OUT"

run_probe -- --secrets aws
[[ $RC == 0 && "$(calls aws)" == 1 && "$(calls pass-cli)" == 0 ]] && pass "--secrets aws: one Secrets Manager read, no pass-cli" || fail "aws path wrong ($RC): $OUT"
grep -q -- "secretsmanager get-secret-value --secret-id secman/dev" "$STUB_LOG" && pass "default secret id is secman/dev" || fail "secret id"

run_probe SECMAN_SECRET_BACKEND=aws -- 
[[ $RC == 0 && "$OUT" == *"backend=aws"* ]] && pass "SECMAN_SECRET_BACKEND=aws selects aws" || fail "env selection failed ($RC): $OUT"
run_probe SECMAN_SECRET_BACKEND=aws -- --secrets pass
[[ $RC == 0 && "$OUT" == *"backend=pass"* ]] && pass "the flag beats the environment variable" || fail "precedence wrong: $OUT"

run_probe -- 
[[ "$OUT" == *"backend=pass"* ]] && pass "default backend is pass" || fail "default is not pass: $OUT"

STUB_AWS_SECRET="$WORK/secret-no-email.json" run_probe PROBE_REQUIRE="SECMAN_BACKEND_URL SECMAN_MCP_KEY SECMAN_CYBERDEF_EMAIL" STUB_AWS_SECRET="$WORK/secret-no-email.json" -- --secrets aws
[[ $RC == 1 && "$OUT" == *"SECMAN_CYBERDEF_EMAIL"* ]] && pass "a secret without the email key fails naming the key" || fail "missing key not reported ($RC): $OUT"
[[ "$OUT" != *"$KEY"* && "$OUT" != *"$URL"* ]] && pass "the failure message leaks no secret value" || fail "secret value in output: $OUT"

run_probe -- --secrets vault
[[ $RC == 2 ]] && pass "an unknown backend is a usage error" || fail "unknown backend exit $RC"
run_probe -- --secrets
[[ $RC == 2 ]] && pass "--secrets without a value is a usage error" || fail "dangling flag exit $RC"

run_probe STUB_PASS_SETS=0 -- --secrets pass
[[ $RC == 1 && "$(calls pass-cli)" == 1 ]] && pass "the re-exec loop guard stops after one attempt" || fail "loop guard ($RC, $(calls pass-cli) calls): $OUT"

# mcp-examples: environment-variable form. Nothing listens on the loopback address, so a run that
# got past credential resolution fails at the HTTP call, not at "is not set".
mkdir -p "$WORK/repo/scripts/mcp-examples"
cp "$REPO_ROOT/scripts/mcp-examples/lib.sh" "$REPO_ROOT/scripts/mcp-examples/get-assets.sh" "$WORK/repo/scripts/mcp-examples/"
printf '{"SECMAN_HOST":"http://127.0.0.1:9","SECMAN_MCP_KEY":"%s","SECMAN_MCP_USER_EMAIL":"me@example.test"}' "$KEY" > "$WORK/secret-sample.json"
sample() { RC=0; OUT="$(env -u SECMAN_HOST -u SECMAN_MCP_KEY -u SECMAN_MCP_USER_EMAIL SECMAN_SECRET_BACKEND=aws \
    STUB_AWS_SECRET="$1" "$WORK/repo/scripts/mcp-examples/get-assets.sh" 2>&1)" || RC=$?; }
sample "$WORK/secret-sample.json"
[[ $RC != 0 && "$OUT" == *"initialize failed"* && "$OUT" != *"is not set"* ]] \
    && pass "mcp-examples: SECMAN_SECRET_BACKEND=aws resolves the three values" || fail "sample did not resolve credentials ($RC): $OUT"
sample "$WORK/secret-no-email.json"
[[ $RC == 1 && "$OUT" == *"SECMAN_MCP_USER_EMAIL"* && "$OUT" != *"$KEY"* ]] \
    && pass "mcp-examples: a missing secret key is named, its value is not" || fail "missing key not named ($RC): $OUT"

if grep -q -- "$KEY" "$STUB_LOG"; then fail "the API key reached a command line"; else pass "the API key never appears in a stub's argv"; fi

(( failures == 0 )) && { echo "all mcp-credentials checks passed"; exit 0; }
echo "$failures check(s) failed" >&2; exit 1
