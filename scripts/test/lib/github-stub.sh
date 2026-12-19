#!/usr/bin/env bash
# Source, do not run. Shared set-up of the fake GitHub for the Dependabot E2E scripts.
#
#   github_stub_prepare DIR PORT SCRIPT_NAME   outside the runner, before it starts: certificate, key and trust store
#   github_stub_require DIR                    inside the runner: refuse to run unless the runner carries the trust and host settings
#   github_stub_start DIR PORT WORKDIR         starts scripts/test/github-api-stub.py; sets STUB_PID and STUB_URL
#   github_stub_control METHOD PATH            talks to the stub's control endpoints (needs STUB_DIR and STUB_URL)
#
# Why this shape: the backend only talks https on port 443 to hosts named in
# SECMAN_GITHUB_ALLOWED_API_HOSTS (and, for loopback, SECMAN_GITHUB_PRIVATE_API_HOSTS), and the stub's
# generated certificate must be trusted by the backend JVM before the runner starts it. See the header of
# test-e2e-github-dependabot.sh. Nothing here relaxes the production policy.

STUB_PID=""
STUB_URL="https://localhost"

# Generates the throwaway certificate and the trust store copy, and prints the exact runner command.
github_stub_prepare() {
    local dir="$1" port="$2" script="$3" java_home cacerts root
    for tool in openssl keytool; do command -v "$tool" >/dev/null || { echo "Required command not found: $tool" >&2; return 1; }; done
    root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
    java_home="$(dirname "$(dirname "$(readlink -f "$(command -v keytool)")")")"
    cacerts="${JAVA_HOME:-$java_home}/lib/security/cacerts"
    [[ -f "$cacerts" ]] || cacerts="$java_home/lib/security/cacerts"
    [[ -f "$cacerts" ]] || { echo "JDK trust store not found (set JAVA_HOME)" >&2; return 1; }
    (umask 077 && mkdir -p "$dir")
    ( umask 077
      openssl req -x509 -newkey rsa:2048 -nodes -days 2 -subj "/CN=localhost" \
          -addext "subjectAltName=DNS:localhost,IP:127.0.0.1" \
          -keyout "$dir/key.pem" -out "$dir/cert.pem" 2>/dev/null
      cp "$cacerts" "$dir/truststore.p12" && chmod 600 "$dir/truststore.p12" )
    keytool -importcert -noprompt -alias secman-e2e-github-stub -file "$dir/cert.pem" \
        -keystore "$dir/truststore.p12" -storepass changeit >/dev/null
    echo "Prepared $dir (certificate valid 2 days, copy of the JDK trust store plus that certificate)."
    echo "Now run, from $root:"
    echo
    echo "  SECMAN_GITHUB_ALLOWED_API_HOSTS=localhost SECMAN_GITHUB_PRIVATE_API_HOSTS=localhost \\"
    echo "  JAVA_TOOL_OPTIONS=\"-Djavax.net.ssl.trustStore=$dir/truststore.p12 -Djavax.net.ssl.trustStorePassword=changeit\" \\"
    echo "  ./scripts/test/run-isolated-e2e.sh -- ./scripts/test/$script --stub-dir $dir --stub-port $port"
    echo
    echo "Port $port must be bindable by your user (see the header). Delete $dir afterwards."
}

# Refuses to run unless the backend was started with the stub certificate trusted and localhost allowed.
github_stub_require() {
    local dir="$1" file
    for file in cert.pem key.pem truststore.p12; do
        [[ -f "$dir/$file" ]] || { echo "Missing $dir/$file: run --prepare first (see the header)" >&2; return 2; }
    done
    [[ "${SECMAN_GITHUB_ALLOWED_API_HOSTS:-}" == *localhost* && "${SECMAN_GITHUB_PRIVATE_API_HOSTS:-}" == *localhost* ]] ||
        { echo "The runner command must carry SECMAN_GITHUB_ALLOWED_API_HOSTS=localhost and SECMAN_GITHUB_PRIVATE_API_HOSTS=localhost" >&2; return 2; }
    [[ "${JAVA_TOOL_OPTIONS:-}" == *"$dir/truststore.p12"* ]] ||
        { echo "The runner command must carry JAVA_TOOL_OPTIONS with the trust store of --prepare" >&2; return 2; }
}

# Starts the stub in the background and waits until it answers over https.
github_stub_start() {
    local dir="$1" port="$2" work="$3" script_dir
    script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
    STUB_DIR="$dir"
    [[ "$port" == 443 ]] || STUB_URL="https://localhost:$port"
    python3 "$script_dir/github-api-stub.py" --port "$port" --cert "$dir/cert.pem" --key "$dir/key.pem" > "$work/stub.log" 2>&1 &
    STUB_PID=$!
    for _ in $(seq 1 20); do
        grep -q READY "$work/stub.log" 2>/dev/null && break
        kill -0 "$STUB_PID" 2>/dev/null || break
        sleep 0.5
    done
    grep -q READY "$work/stub.log" || { echo "the GitHub stub did not start (port $port bindable?): $(cat "$work/stub.log")" >&2; STUB_PID=""; return 1; }
    github_stub_control GET /__stub/requests >/dev/null || { echo "the stub is not reachable over https" >&2; return 1; }
}

github_stub_control() { curl -sS --cacert "$STUB_DIR/cert.pem" -X "$1" "$STUB_URL$2"; }
