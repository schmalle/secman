#!/usr/bin/env bash
# Self-test for scripts/import-aws-public-ips.sh: runs it against a local stub MCP server
# (python3 stdlib, loopback only), so it needs no SecMan stack and no credentials.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SCRIPT="$REPO_ROOT/scripts/import-aws-public-ips.sh"
WORK="$(mktemp -d)"
STUB_PID=""
cleanup() { [[ -n "$STUB_PID" ]] && kill "$STUB_PID" 2>/dev/null || true; find "$WORK" -delete 2>/dev/null || true; }
trap cleanup EXIT

failures=0
pass() { echo "ok   - $1"; }
fail() { echo "FAIL - $1" >&2; failures=$((failures + 1)); }
# Runs a command quietly and records it as one named pass/fail.
expect() { local name="$1"; shift; if "$@" >/dev/null; then pass "$name"; else fail "$name"; fi; }

for tool in curl jq python3 iconv; do command -v "$tool" >/dev/null || { echo "skip: $tool missing" >&2; exit 0; }; done

# --- stub MCP server: the account id in the file selects the answer ------------------------
cat >"$WORK/stub.py" <<'PY'
import json, sys
from http.server import BaseHTTPRequestHandler, HTTPServer

LOG = sys.argv[1]

def answer(args):
    csv, confirm = args["csv"], args["confirm"]
    counts = {k: 0 for k in ("created", "updated", "unchanged", "reactivated", "moved", "retired",
                             "conflicts", "rejected", "skippedOlder", "notScannable", "warnings")}
    result = {"dryRun": not confirm, "applied": confirm, "blocked": False, "blockReason": None,
              "rows": 1, "accounts": 1, "addresses": 1, "counts": counts, "issues": [], "issuesTotal": 0,
              "changes": [{"action": "CREATE", "ip": "5.6.7.8", "accountId": "000000000001",
                           "previousAccountId": None, "owner": None, "label": None, "scannable": True}],
              "changesTotal": 1}
    counts["created"] = 1
    if "000000000009" in csv and not args["allowMassRetire"]:
        counts.update(created=0, retired=11)
        result.update(applied=False, blocked=True, blockReason="11 of 20 addresses would be retired")
    if "000000000008" in csv:
        counts.update(conflicts=1, rejected=1)
        result["issues"] = [{"level": "ERROR", "line": 3, "field": "Elastic IP",
                             "message": "not a public address", "value": "bad\u001b[31mvalue"}]
        result["issuesTotal"] = 1
    if "000000000005" in csv:
        counts.update(created=0, unchanged=1)
        result.update(changes=[], changesTotal=0)
    return result

class Handler(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        with open(LOG, "a") as f:
            f.write(json.dumps({"key": self.headers.get("X-MCP-API-Key"),
                                "user": self.headers.get("X-MCP-User-Email"), "body": body}) + "\n")
        args = body["params"]["arguments"]
        reply = {"jsonrpc": "2.0", "id": body["id"]}
        if "000000000007" in args["csv"]:
            reply["error"] = {"code": -32603, "message": "IMPORT_BUSY: another import is running"}
        elif "000000000006" in args["csv"]:
            reply["error"] = {"code": -32603, "message": "No permission for tool"}
        else:
            reply["result"] = {"content": [{"type": "text", "text": json.dumps(answer(args))}], "isError": False}
        data = json.dumps(reply).encode()
        self.send_response(200); self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data))); self.end_headers(); self.wfile.write(data)

server = HTTPServer(("127.0.0.1", 0), Handler)
print(server.server_address[1], flush=True)
server.serve_forever()
PY
python3 -I "$WORK/stub.py" "$WORK/requests.jsonl" >"$WORK/port" &
STUB_PID=$!
for _ in $(seq 50); do [[ -s "$WORK/port" ]] && break; sleep 0.1; done
: >"$WORK/requests.jsonl"

# Shims record every command line of jq, curl and iconv, to prove what never appears there.
mkdir "$WORK/bin"
for tool in curl jq iconv; do
    printf '#!/usr/bin/env bash\nprintf "%%s\\n" "$*" >>"%s"\nexec "%s" "$@"\n' "$WORK/argv.log" "$(command -v "$tool")" >"$WORK/bin/$tool"
    chmod +x "$WORK/bin/$tool"
done

export SECMAN_BACKEND_URL="http://127.0.0.1:$(cat "$WORK/port")"
export SECMAN_MCP_KEY="test-key-not-a-secret"
export SECMAN_ADMIN_EMAIL="admin@example.test"
export SECMAN_CYBERDEF_EMAIL="soc@example.test"
export NO_PROXY="127.0.0.1" no_proxy="127.0.0.1"

# One made-up row; the marker in the label must never reach a command line.
csv() { # csv <name> <account> -> path
    printf 'Timestamp;Account ID;Elastic IP;Account Owner\n2027-01-01-06:00:00;%s;5.6.7.8 (csv-marker);owner@example.test\n' \
        "$2" >"$WORK/$1.csv"
    echo "$WORK/$1.csv"
}
requests() { wc -l <"$WORK/requests.jsonl" | tr -d ' '; }
last_request() { tail -n 1 "$WORK/requests.jsonl"; }
run() { set +e; PATH="$WORK/bin:$PATH" "$SCRIPT" "$@" >"$WORK/out" 2>"$WORK/err"; RC=$?; set -e; }

OK="$(csv ok 000000000001)"

run "$OK"
expect "preview exits 0" test "$RC" = 0
expect "preview asks for no write, as the ADMIN user" jq -e '.key == "test-key-not-a-secret" and .user == "admin@example.test"
    and .body.params.name == "import_aws_public_ips" and .body.params.arguments.confirm == false
    and .body.params.arguments.allowMassRetire == false' <<<"$(last_request)"
expect "the file arrives unchanged" cmp -s "$OK" <(last_request | jq -j '.body.params.arguments.csv')
expect "preview shows the counts and the change" grep -q "created 1" "$WORK/out"
expect "and names the address" grep -q "CREATE 5.6.7.8 account 000000000001" "$WORK/out"
expect "and the next step" grep -q "run again with --apply" "$WORK/out"

run --apply "$OK"
expect "apply exits 0" test "$RC" = 0
expect "apply confirms" jq -e '.body.params.arguments.confirm == true' <<<"$(last_request)"
expect "apply says it wrote" grep -q "^Applied" "$WORK/out"

run "$(csv same 000000000005)"
expect "a file without changes says so" grep -q "No address would change" "$WORK/out"

BLOCKED="$(csv blocked 000000000009)"
run --apply "$BLOCKED"
expect "a blocked import exits 3" test "$RC" = 3
expect "and says nothing was written" grep -q "BLOCKED: nothing was written. 11 of 20" "$WORK/out"
expect "and names the override" grep -q -- "--apply --allow-mass-retire" "$WORK/out"
run --apply --allow-mass-retire "$BLOCKED"
expect "--allow-mass-retire is sent and accepted" test "$RC" = 0
expect "as allowMassRetire" jq -e '.body.params.arguments.allowMassRetire == true' <<<"$(last_request)"

run "$(csv conflict 000000000008)"
expect "conflicts and rejected rows exit 3" test "$RC" = 3
expect "the issue has its line number" grep -q "ERROR line 3: Elastic IP: not a public address" "$WORK/out"
expect "control characters from the file are removed" bash -c "! grep -q $'\\x1b' '$WORK/out'"

run "$(csv busy 000000000007)"
expect "an MCP error exits 1" test "$RC" = 1
expect "and shows the server's message" grep -q "IMPORT_BUSY" "$WORK/err"
run "$(csv denied 000000000006)"
expect "a missing right exits 1" test "$RC" = 1
expect "and names the needed permission" grep -q "ASSETS_WRITE" "$WORK/err"
expect "not the ticket rights" bash -c "! grep -q TICKETS_SUBMIT '$WORK/err'"

expect "no file content on any command line" bash -c "! grep -qE 'csv-marker|owner@example.test' '$WORK/argv.log'"
expect "no API key on any command line" bash -c "! grep -q test-key-not-a-secret '$WORK/argv.log'"
expect "the shims did see the calls" grep -q -- "--data-binary @-" "$WORK/argv.log"

# --- usage errors send nothing --------------------------------------------------------------
before="$(requests)"
run "$WORK/missing.csv";              expect "a missing file exits 2" test "$RC" = 2
run;                                  expect "no file exits 2" test "$RC" = 2
run --bogus "$OK";                    expect "an unknown option exits 2" test "$RC" = 2
run "$OK" "$OK";                      expect "two files exit 2" test "$RC" = 2
run --secrets vault "$OK";            expect "an unknown secret backend exits 2" test "$RC" = 2
: >"$WORK/empty.csv"
run "$WORK/empty.csv";                expect "an empty file exits 2" test "$RC" = 2
printf 'Timestamp;Account ID\n\xff\xfe\n' >"$WORK/latin.csv"
run "$WORK/latin.csv";                expect "a file that is not UTF-8 exits 2" test "$RC" = 2
python3 -I -c 'import sys; sys.stdout.write("x" * 1000001)' >"$WORK/big.csv"
run "$WORK/big.csv";                  expect "a file over the MCP limit exits 2" test "$RC" = 2
expect "none of these sent a request" test "$(requests)" = "$before"

# --- --print-request works offline ------------------------------------------------------------
set +e
out="$(env -u SECMAN_BACKEND_URL -u SECMAN_MCP_KEY "$SCRIPT" --print-request "$OK" 2>"$WORK/err")"; RC=$?
set -e
expect "--print-request needs no credentials" test "$RC" = 0
expect "it masks the key and previews" jq -e '.headers["X-MCP-API-Key"] == "***"
    and .body.params.name == "import_aws_public_ips" and .body.params.arguments.confirm == false' <<<"$out"
expect "it prints no secret" bash -c '! grep -q test-key-not-a-secret <<<"$1"' _ "$out"
out="$("$SCRIPT" --print-request --apply "$OK")"
expect "even with credentials it masks the key" bash -c '! grep -q test-key-not-a-secret <<<"$1"' _ "$out"
expect "and sends nothing" test "$(requests)" = "$before"

# --- credentials from AWS Secrets Manager (--secrets aws) -------------------------------------
AWS_HOME="$WORK/awshome"
mkdir -p "$AWS_HOME/.local/bin"
printf '#!/usr/bin/env bash\ncat "%s"\n' "$WORK/aws-secret.json" >"$AWS_HOME/.local/bin/aws"
chmod +x "$AWS_HOME/.local/bin/aws"
jq -n --arg url "$SECMAN_BACKEND_URL" '{SECMAN_BACKEND_BASE_URL:$url, SECMAN_MCP_KEY:"aws-key-not-a-secret",
    SECMAN_ADMIN_EMAIL:"admin-aws@example.test"}' >"$WORK/aws-secret.json"
set +e
env -u SECMAN_BACKEND_URL -u SECMAN_MCP_KEY -u SECMAN_ADMIN_EMAIL -u SECMAN_CYBERDEF_EMAIL HOME="$AWS_HOME" \
    PATH="$AWS_HOME/.local/bin:$PATH" "$SCRIPT" --secrets aws "$OK" >"$WORK/out" 2>"$WORK/err"
RC=$?
set -e
expect "--secrets aws works" test "$RC" = 0
expect "with the secret's key and user" jq -e '.key == "aws-key-not-a-secret" and .user == "admin-aws@example.test"' \
    <<<"$(last_request)"

expect "bash -n" bash -n "$SCRIPT"
if command -v shellcheck >/dev/null; then expect "shellcheck" shellcheck -x "$SCRIPT"; fi

if (( failures > 0 )); then
    echo "$failures check(s) failed" >&2
    exit 1
fi
echo "all AWS public IP import script checks passed"
