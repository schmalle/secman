---
name: finalizer
description: >
  End-of-work finalization pass for the secman repo: checks CLAUDE.md runtime
  versions against the build files, re-verifies every extensions/ client call
  against the live controller contract (path, method, fields, auth, RBAC) and
  commits fixes inside those repos, reviews the branch diff for HIGH/CRITICAL
  security findings, audits frontend JSON consumers against backend
  serialization, re-checks the iOS relay contract, and archives the CLAUDE.md
  changelog to docs/CHANGELOG.md. Owns full build/startup and E2E validation
  of the combined change before merge; a static-only review cannot establish
  merge readiness. Use whenever the user says "finalizer", "finalize", "wrap
  up this change", "pre-merge check", "ready to merge?", "check CLAUDE.md is
  current", "are the extensions still in sync", "tidy up CLAUDE.md", or asks
  for a final consistency or contract-drift pass, even for only one of these
  jobs.
context: fork
---

> **Sync policy (two-way, mandatory)**: This file and
> `.claude/skills/finalizer/SKILL.md` are one skill kept in two harness trees
> — Codex reads this copy, Claude Code reads the other. Whichever copy an
> agent edits, the same change is ported to the other **in the same commit**;
> translate harness-specific mechanics rather than copying verbatim (e.g.
> `sandbox_permissions: "require_escalated"` ↔ Bash tool
> `dangerouslyDisableSandbox: true`). `.claude/skills/` is the tie-breaker
> when the two disagree — that is a conflict rule, not a licence to edit one
> side only. Verify with `./scripts/check-skill-sync.sh` (exit 0) before
> calling the change done. See `CLAUDE.md` §"Tooling Conventions" and
> `AGENTS.md` §Skills.

# Finalizer — combined-change validation before merge

You are finishing a piece of work in the secman repo. Six kinds of rot creep
in while a change is being built. A green `./gradlew build` or a page-visit
E2E scan does not guarantee that these were checked:

1. **CLAUDE.md drifts from the build files.** Someone bumps Kotlin in
   `build.gradle.kts` and CLAUDE.md keeps advertising the old number. Every
   future session then starts from a false premise about the toolchain.
2. **The extension client repos drift from the backend.** They live in
   `extensions/`, they are *separate git repos with their own remotes*, and
   nothing in this build compiles against them — so a renamed endpoint or a
   changed request field breaks them silently, and you find out in production.
3. **Security regressions hide in a green build.** A missing `@Secured`, a
   concatenated native query, or a DTO that started leaking a secret all
   compile fine.
4. **CLAUDE.md grows monotonically.** It is prepended to every session's
   context, so every stale paragraph is a permanent tax on every future task.
5. **The two skill trees drift apart.** `.claude/skills/` and `.agents/skills/`
   are required to move together in both directions, and they do not do it on
   their own.

6. **Frontend JSON contracts drift from their consumers.** Empty lists can be
   omitted during serialization; a TypeScript cast hides the missing nested
   field until a sorter or renderer calls `.includes`, `.map` or `.length`.

Resolve scope first. Complete the applicable checks in steps 1–5 even if
one fails. Carry any unresolved blocker into the final readiness decision.

## Scope and ownership

Claude Code and Codex use the same steps, gates, and readiness criteria. Use
native forked skill execution when supported. Otherwise run these instructions
in the current session. Use each harness's own shell approval mechanism when
a command needs escalation. Open referenced skills from this skill's tree and
follow their instructions directly if skill invocation is unavailable. A
missing invocation mechanism does not change the required checks.

Default finalization validates the combined change before merge. Workers run
focused tests and affected-module checks; they do not invoke this skill merely
to finish an individual task. Preserve unrelated work and the normal 8080/4321
stack. Read `../_shared/stack-lifecycle.md` in full before runtime validation.

An explicitly requested static-only/read-only review runs steps 0–5 without
starting services, using secrets, editing files, committing, or running runtime
gates. Report **static review only — not ready to merge**. Documentation-only
changes outside `src/`, `tests/`, and `scripts/` may skip runtime gates with a
stated scope reason. Explicit requests for a particular test remain in scope.

Complete documentation and authorized contract fixes before step 6, including
focused extension tests. Any edits after validation invalidate affected gate
evidence. Never change the integration workspace while its stack is running.


---

## Step 0 — Resolve the review scope

The security review (step 3) needs a diff. Resolve it with this ladder and
**state which rung you landed on** in the report, so a reader knows what was
actually examined:

1. Use an explicit integration base when supplied. Otherwise use `dev` for a
   `task/<name>` branch, or `origin/dev` when on `dev`. Record its resolved hash
   and verify that it exists; do not silently substitute `main`.
2. Review `git diff <base>...HEAD`, `git diff HEAD`, and untracked files.
   If the committed and working-tree scopes are empty, review `git show HEAD`
   and state that the last commit is the fallback scope.
3. If no valid base or target exists, report the missing scope. Do not claim
   merge readiness from an invented or empty target.

Steps 1, 2, 4 and 5 ignore the diff entirely — they verify current state from
scratch. This matters: drift introduced three commits ago is exactly the drift
a diff-based check misses, and it is the drift most likely to still be broken.

---

## Step 1 — CLAUDE.md must state what the build actually declares

Gather ground truth first, in one shot:

```bash
cd <repo-root>
echo "--- kotlin / micronaut / plugins"; grep -nE 'kotlin.jvm|kotlinVersion|micronautVersion|io.micronaut.application' build.gradle.kts
echo "--- gradle";   grep distributionUrl gradle/wrapper/gradle-wrapper.properties
echo "--- java";     grep -nE 'jvmToolchain|JavaVersion' src/backendng/build.gradle.kts src/cli/build.gradle.kts
echo "--- frontend"; grep -E '"(astro|react|axios|typescript)":' src/frontend/package.json
echo "--- cli deps"; grep -nE 'picocli|aws|software.amazon' src/cli/build.gradle.kts | head
echo "--- go";       grep -nE '^go |^toolchain' src/relay/go.mod
echo "--- mariadb";  grep -rn 'image: mariadb' docker/
echo "--- claimed";  sed -n '/^## Stack/,/^## Roles/p' CLAUDE.md
```

Compare each claim in CLAUDE.md's **Stack** section against its source of
truth. Where they disagree, the build file wins — edit CLAUDE.md, never the
build.

A judgment call worth getting right: match the **precision CLAUDE.md already
uses**. It says "React 19", not "React 19.2.8" — a major-version claim is still
true after a patch bump and does not need touching. Only rewrite a number that
is actually *wrong*, not one that is merely less precise than the lockfile.
Churning CLAUDE.md on every patch release makes the file's git history useless.

Call out **major-version drift separately** in the report. A stale patch number
is cosmetic; a stale major (CLAUDE.md saying Micronaut 4 when the build is on 5,
or Astro 6 when it is on 7) actively misleads — every future session reasons
about the wrong framework generation, and the advice it produces is wrong in
ways that compile. Treat those as the headline result of step 1, not a row in a
table.

### 1b — Mechanically verifiable claims beyond versions

While you have the ground truth open, check the small set of CLAUDE.md claims
that can be *proven* against the tree, because they rot the same way version
numbers do and mislead just as badly:

- **Auth mechanism** — does the Auth pattern section match reality? Check
  `src/frontend/src/middleware.ts` and `src/frontend/src/utils/` for whether
  the JWT lives in `localStorage` or an HttpOnly cookie, and check
  `AuthController` for the cookie name.
- **Script names** — every `./scripts/…` path named in CLAUDE.md exists.
- **File-layout paths** — the directories under "File Layout" exist.
- **Endpoint paths** — spot-check a handful from the API table against
  `@Controller`/`@Get`/`@Post` annotations; correct any that moved.

Do not extend this into a general prose review. The test for inclusion is
"could a grep prove this wrong?" If it needs judgment, leave it alone — that is
the user's call, not yours.

---

## Step 2 — Extension and frontend clients must match the serialized contract

`extensions/` holds independent client repos. They are **gitignored by the
parent repo** and have **their own GitHub remotes**, so changes you make there
are invisible to `git status` at the repo root. Be deliberate.

Inventory the available checkouts with `ls -d extensions/*/` and reconcile
them with **Extension Clients** in `CLAUDE.md`. Apply steps 2b–2d to the Python
backend clients and to the SecMan integration path in `secman_source`.
Apply step 2e to the Swift relay client. Record missing checkouts and any
client surface the available sources cannot verify.

### 2a — Record what was already dirty

Before touching anything:

```bash
for d in extensions/*/; do
  [ -e "$d/.git" ] || continue
  printf '%s\n' "$d"
  git -C "$d" status --short --branch
  git -C "$d" rev-parse HEAD
done
```

Keep this list. At least one of these repos routinely carries unrelated
uncommitted work, and the whole point of the commit rule in 2d is to not
swallow it.

### 2b — Discover the call sites (do not work from a hardcoded list)

```bash
grep -rnE '/api/[A-Za-z0-9/_.{}$-]+|"/mcp"|X-MCP-User-Email|tools/call' extensions \
  --include='*.py' --exclude-dir=.venv --exclude-dir=.git --exclude-dir=node_modules
```

Discovery rather than a fixed checklist is deliberate: when someone adds a
sixth backend call, a hardcoded list silently ignores it, and the missing check
looks identical to a passing one.

The `*.py` scope is deliberate too: this step is about the backend clients. The
Swift relay client speaks a different contract and is handled in 2e — widening
the include here would surface its paths without any of the checks that actually
apply to them.

Use **Extension Clients** in `CLAUDE.md` to check discovery against the legacy
REST and integration v1 surfaces expected in the available checkouts. Follow
client URL builders and constants when search results omit a route. For each
missing expected call, confirm whether it was removed, moved, or belongs to
an unavailable checkout.

Ignore hits inside each repo's `tests/` for the purpose of *finding* the
contract (they mock it), but do come back to them in 2c: a test asserting the
old shape is itself drift and must be updated with the client.

### 2c — Verify each call against the Kotlin controller

For each discovered call, open the client function *and* the backing
controller, and compare all five dimensions. Anything that differs is a
finding:

| Dimension | Where the truth lives |
|---|---|
| Path and HTTP method | `@Controller("…")` + `@Get`/`@Post`/`@Put`/`@Delete` in `src/backendng/src/main/kotlin/com/secman/controller/` |
| Request body field names and types | the `@Serdeable data class …Request` the endpoint takes |
| Response fields the client reads | the response DTO the endpoint returns |
| Auth scheme | `AuthController` — login returns the JWT **only** in `Set-Cookie: secman_auth=…`; clients retain the cookie or send the token as `Authorization: Bearer …` |
| Required roles / headers | `@Secured(…)` on the endpoint; for MCP, the mandatory `X-MCP-User-Email` header |

Field-name mismatches are the most common and the least visible failure —
Jackson silently drops an unknown key, so the client "succeeds" while sending
nothing. Compare names character by character rather than eyeballing shape.

An RBAC tightening (an endpoint that gained a role requirement the extension's
service account may not hold) is a **finding to report, not to fix** — you
cannot see which roles that account has. Say what changed and let the user
decide.

### 2d — Fix and commit, path-scoped, never push

In static-only mode, report drift without editing or committing. Otherwise,
verify each extension branch is `dev` or a `task/<name>` branch based on `dev`
before edits and again before committing. For drift you can fix unambiguously (renamed path, renamed field, changed
method, changed auth header), edit the client and any test that asserts the old
shape. Then commit **only the files you edited**:

```bash
git -C extensions/<repo> log --oneline -5          # match the local message style
git -C extensions/<repo> commit -m "<message>" -- <file> [<file> …]
```

Use the path-scoped form for files you own. A path-scoped commit includes
the full working-tree contents of those files. If a target file was already
dirty or changed concurrently, preserve its edits and leave it uncommitted
unless you can establish that the commit contains only your authorized work.
Review the exact candidate content for unrelated edits and confidential data
before committing. Never use `git add -A`, `git commit -a`, or a bare
`git commit`.

**Never push.** These repos have their own remotes and their own review
expectations; pushing on the user's behalf publishes work they have not seen.

Report every commit you made, with repo, hash, and the file list.

### 2e — The relay contract (`secman_app_ios`)

The iOS app is a relay client, not a backend client. A renamed `/api/…` endpoint
cannot break it; what can is the relay contract — `com.secman.relay.RelayDtos`,
the section names and `SECTION_POLICIES` in `RelaySnapshotBuilder`, or
`src/relay/internal/api`. Because the 2b grep is scoped to `*.py`, this client is
invisible to it, which is exactly how it went unchecked.

```bash
grep -rnE '/api/v1/|/ingest/v1/' extensions/secman_app_ios --include='*.swift'
grep -rn 'RELAY_SNAPSHOT_SCHEMA_VERSION\|RELAY_CONTROL_SCHEMA_VERSION' \
  src/backendng/src/main/kotlin/com/secman/relay/RelayDtos.kt
grep -rn 'relaySupportedSnapshotSchemaVersion' extensions/secman_app_ios --include='*.swift'
```

Two things to reconcile, and both are mechanical:

- **The schema versions must agree.** Both envelopes carry a `schemaVersion`
  precisely so a breaking change is visible. The backend's
  `RELAY_SNAPSHOT_SCHEMA_VERSION` and the app's
  `relaySupportedSnapshotSchemaVersion` are a pair: if the diff bumped one, the
  other has to move with it, and the app rejects a snapshot whose version it does
  not recognise. Report both numbers, even when they match — a version check
  whose green result is never stated provides no assurance.
- **The section names and paths the Swift client asks for still exist** in
  `RelaySnapshotBuilder` and `src/relay/internal/api`.

Treat a mismatch the same way as an RBAC tightening in 2c: **report it, do not
fix it**. Bumping a schema version is a release decision about which app builds
keep working, and it is not yours to make silently.

---

### 2f — Frontend JSON contracts, including nested and empty values

The frontend is a backend client too. A TypeScript interface or an `as` cast
cannot validate JSON, and a successful build does not exercise data-dependent
rendering. This audit is mandatory whenever the review scope touches frontend
API consumers or their backend response DTOs. Report it as not applicable only
when neither side was touched.

Discover consumers in the changed files, including untracked files, then follow
each response into helpers, sorting, state updates and rendering:

```bash
rg -n 'response\.json\(|authenticated(Get|Post|Put|Delete)|axios|fetch\(' src/frontend/src
rg -n '\.(includes|map|filter|sort|length|localeCompare)\b' <consumer-and-helper-files>
rg -n 'JsonInclude|Serdeable|serialization-inclusion' <response-dto-files> src/backendng/src/main/resources
```

For each consumed field, compare the **serialized JSON contract** with the
frontend's runtime checks. Check nested entries, not just the outer array.
Review absent fields, null, empty arrays, false booleans, malformed nested
entries and both successful and unsuccessful responses. Kotlin non-null fields
and default empty lists do not prove a field is present on the wire: Micronaut
Serde can omit empty values unless inclusion is explicit. Jackson configuration
or tests using a plain ObjectMapper alone do not prove Serde's output shape.

A concrete regression to recognize: a compatible provider can arrive as
`{"tag":"vendor","name":"Vendor","compatible":true}` with `reasons` omitted.
A sorter or renderer calling `provider.reasons.includes(...)` then crashes,
even if the outer `providers` and top-level `reasons` passed `Array.isArray`.
Trace that minimal payload through every consumer. Required collection fields
need explicit serialization inclusion and/or normalization at the client
boundary; malformed capability data must fail closed, never become an approved
or ZDR-verified route by default.

Require regression coverage for the minimal serialized payload, empty/omitted
lists and malformed nested entries. Backend coverage must use the production
Micronaut serialization path when asserting the wire contract. Frontend fixtures
must include the serialized shape, not just fully populated typed objects.
During this static pass, inspect the fixtures and assertions **without executing
tests**. If coverage is missing, report the exact fixture and assertion needed.

Record endpoint, DTO, serializer inclusion, consumer file:line, reviewed payloads,
findings and coverage gaps. A missing nested guard or an unsafe dereference is a
**correctness blocker**, independently of the HIGH/CRITICAL security threshold;
do not bury it as a low-severity security note. A static audit can find this
pattern, but cannot guarantee all runtime failures are detected. Browser checks
must exercise API-driven controls (edit/open forms, load choices, empty results,
errors and selection), not just visit the page. Leave those checks in Still
required unless they actually ran; respect an explicit user instruction not to
test, compile or restart services.

---

## Step 3 — Security review, HIGH and CRITICAL only

Run the static gate first. It is deterministic, diff-scoped and offline, and
CLAUDE.md's review gate requires it before any change is reported complete:

```bash
./scripts/owasp-check.sh          # add --verbose to see the matching lines
```

State its verdict as one line in the report — the form CLAUDE.md asks for, e.g.
`OWASP: A01/A03/A09 touched — clean`. A `BLOCK` finding means the change is **not
complete**; a `REVIEW` finding needs a stated decision, not silence. Do not skip
this because you intend to read the diff yourself: the scanner and the read catch
different things, which is why both exist.

Then review the diff from step 0 by hand for what no grep can express. The user
wants signal, not a catalogue: report HIGH and CRITICAL findings in full, and
reduce everything below that to a single line stating the count. Resist the urge to list the medium ones "just in
case" — a report that buries two real findings under fifteen nits gets skimmed
and ignored, which is worse than not running the review.

**CRITICAL** — unauthenticated access to data or actions, cross-user data
exposure, secret disclosure, authentication bypass, remote code execution.

**HIGH** — privilege escalation between roles, injection (SQL/command/path),
sensitive data exposure to a lower-privileged role, a mutating endpoint with no
ownership check.

Codebase-specific patterns that earn those ratings here:

- **A new or modified controller endpoint without `@Secured`**, or with a role
  list weaker than its siblings in the same controller.
- **Bypassing the asset authorization boundary.** CLAUDE.md is explicit:
  `AssetFilterService.getAccessibleAssets()` is the authoritative filter, and
  SQL pre-filters in materialized views are performance hints *only*. Code that
  treats a view's pre-filter as the auth check is a HIGH finding even when it
  returns correct-looking data today.
- **String-concatenated native SQL.** This codebase uses a lot of hand-written
  native queries; any user-controlled value reaching one via interpolation
  rather than a bound parameter is an injection finding.
- **Secrets in source or logs.** The convention is `pass-cli` and
  `EncryptedStringConverter` with `***HIDDEN***` masking; a hardcoded
  credential, or a log line printing a token, key, or password, is CRITICAL.
- **DTO field leakage.** A response DTO that newly exposes a password hash,
  private key, API key, or another user's data.
- **Upload endpoints skipping validation.** The house pattern is size (≤10MB),
  MIME, and extension checks before parsing.

**Report; do not auto-fix.** Give file:line, why it is exploitable, and the
precise patch you would apply — then stop. Security fixes usually involve a
design decision (which roles, which boundary) that belongs to the user, and a
wrong "fix" here is worse than an open finding because it looks resolved. If
the user asks you to apply them afterwards, do it then.

If the diff contains no security-relevant change at all, say exactly that. A
confident "no HIGH/CRITICAL findings in <n> changed files" is a useful result;
padding it with speculation is not.

---

## Step 4 — Make CLAUDE.md crisp

CLAUDE.md is loaded into every session, so its length is a recurring cost paid
by every future task. The goal is fewer words carrying the same operating
knowledge — **relocation, not deletion**.

### 4a — Archive the changelog

The `## Recent Changes` section is an append-only changelog that grows without
bound and typically accounts for half the file. Almost none of it is needed to
*operate* in the repo — it is history, and history belongs in a file you read
on demand.

The contract is **archive first, summarize second**:

- Every entry is written **verbatim** to `docs/CHANGELOG.md` (newest first) at
  the time the change is made. That file is the complete, greppable history.
  Create it if it does not exist, with a one-line header saying so.
- CLAUDE.md's `## Recent Changes` carries a **2–3 line summary** of the **three
  newest** entries and nothing more. A summary keeps only what a future session
  needs to act on: the feature name, the entry points (endpoint / CLI command /
  MCP tool), the key invariant, and the doc pointer.
- When a fourth entry arrives, the oldest summary simply **drops off**. There is
  nothing to move — its verbatim text is already archived. Verify that before
  deleting: `grep -F "<distinctive phrase>" docs/CHANGELOG.md` must hit.
- Never summarize on the way *into* `docs/CHANGELOG.md`. The point is that the
  detail survives somewhere greppable; a lossy archive is just deletion with
  extra steps.
- Entries carry a date in their heading (`**… (2026-08-25)**`), so use it to
  find the three newest — do not assume file order is chronological. If two
  entries share a date, or one is undated, fall back to
  `git log --follow -p -- CLAUDE.md | grep '^+- \*\*'` (which entry was added
  last?) before you slice. Getting this backwards drops the summary that
  mattered most and keeps two stale ones.

### 4b — Never touch these

These are operational contracts, and compressing them changes behavior:

- Tooling Conventions
- Hard Principles (including the numbered gates)
- Roles (RBAC)
- Unified Asset Access — the numbered list is the auth model
- The API Endpoints table
- Test Infrastructure setup, including the SQL and the `TEST_DB_*` warning
- E2E Runner

You may fix a factual error inside them (step 1b). You may not shorten them.

### 4c — Tighten what is left

- Collapse facts stated in two places into one.
- Cut narrative framing ("it is worth noting that…") that carries no fact.
- Drop dead references — sections describing files, scripts, or features that
  no longer exist.
- Update the `*Last updated: …*` line to today's date.

Report before/after line and word counts, and list what moved where. If the
file was already tight, say so and change nothing — a finalizer that always
finds something to trim will eventually trim something load-bearing.

---

## Step 5 — Skill mirror check

The repo keeps two skill trees — `.claude/skills/` (Claude Code) and
`.agents/skills/` (Codex) — that CLAUDE.md requires to move together in both
directions: whichever tree an agent edited, the other had to change too. They do
not stay together on their own; the audit that motivated this check found all but
one skill drifted, one of them into two materially different documents.

```bash
./scripts/check-skill-sync.sh
```

Exit `0` is in sync, `1` is real drift, `2` is a script or environment error.
Report the result either way — a check whose green result is never mentioned
provides no assurance.

On drift, report what it found; **do not fix it as part of finalizing**. Deciding
which tree is correct is a judgment call: `.claude` is authoritative by policy,
but it has been the stale side before, so a mechanical resync can propagate wrong
content or delete right content. Surface it and let the user choose.

Also surface any `WARNING: normalization rule … matched nothing` line. That
means a rule no longer matches the wording it was written for, so a green result
from that run is weaker than it looks.

## Step 6 — Build, startup, and E2E gates

Resolve gates from the entire combined scope, including finalizer fixes. Execute
once after integration and static checks; do not run them once per worker.

| Combined scope | Required validation |
|---|---|
| `src/`, `tests/`, or `scripts/` | Full build/test tier, clean isolated startup, `/e2ejs` for admin + normal user, `/e2evulnexception` including its cleanup repeat |
| `src/frontend/` | `cd src/frontend && npm ci && npm test && npm run build` |
| `src/relay/` | `cd src/relay && go build ./... && go vet ./... && gofmt -l . && go test ./...` |
| Feature-specific behavior | Relevant lifecycle skill (for example onboarding, EOL, import, or export templates); state why each was selected or not applicable |
| Integration v1 contract or client changes | `./scripts/check-integration-contract.sh --run` from the repository root. Inspect the script for the current checkout and Python requirements. |
| Other extension fixes | Affected extension tests and contract checks in that independent repository |

Run `./scripts/test/run-isolated-e2e.sh --database-only -- ./gradlew build`
for the full Gradle gate so backend tests receive a disposable database. Include
CLI/frontend unit tests and tooling self-tests from `/testsuite` where applicable;
do not repeat identical successful commands already recorded for this snapshot.

Read and follow `../e2ejs/SKILL.md` and `../e2evulnexception/SKILL.md`, then
run their drivers sequentially through the isolated runner. Its cold start via
`./scripts/startbackenddev.sh` verifies startup as well as the lifecycle gates.
The runner owns teardown; never stop the regular stack. Keep each lifecycle's
required cleanup repeat and five-iteration budget. A busy reservation is an
infrastructure result: retry when the owner finishes, never displace it.

On failure, let the runner tear down, apply or request a focused fix, and repeat
the gates that the fix can affect. Do not multiply skill retry budgets with an
outer finalizer retry loop. A remaining failure or unavailable prerequisite
means **not ready to merge**, with a concrete reason.

Record base and HEAD hashes, dirty-tree content fingerprint (including untracked
files) if applicable, dependency/configuration identity, exact commands, exit
codes, timestamps and log paths in the report or a linked `.e2e-logs/` artifact.
Reuse prior evidence only when these inputs and test selection are identical.
Do not introduce automatic caching based only on a commit hash or elapsed time.
Confirm the integration snapshot did not change during validation.

## Step 7 — Report

Write a self-contained final report. Include evidence and blockers even
when a harness also displays progress or tool output.

Use this structure:

```
# Finalizer report

## 1. CLAUDE.md version accuracy
<table: claim | actual | source file | action taken>
<or: all claims accurate>

## 2. Extension contract
Repos found by `ls -d extensions/*/`: <list>
<per Python repo: revision, calls checked, drift found, fixes applied, commits made (hash + files)>
<missing checkouts or client surfaces and their impact on readiness>
<findings reported but not fixed, and why>
<2e relay: backend schemaVersion <n> vs app relaySupportedSnapshotSchemaVersion <n>;
 section names / paths checked; agree or mismatch>

## 2f. Frontend JSON contracts
<endpoint / DTO / serializer inclusion / consumer file:line / payloads reviewed>
<correctness blockers and regression coverage gaps; or not applicable with scope reason>
<static audit only; browser interactions checked or still required>

## 3. Security review (HIGH / CRITICAL only)
OWASP: <categories touched> — <clean | n BLOCK | n REVIEW>
Scope: <which rung of the step 0 ladder, n files>
<findings with file:line, exploitability, proposed patch>
<n medium/low findings not listed>

## 4. CLAUDE.md crispness
Before: <n> lines / <n> words → After: <n> lines / <n> words
<what moved to docs/CHANGELOG.md, what was tightened>

## 5. Skill mirror
./scripts/check-skill-sync.sh → exit <0|1|2>
<in sync, or the findings verbatim; plus any dead-normalization-rule warnings>

## 6. Combined-change validation
Base / HEAD / dirty snapshot: <identity and evidence path>
<gate | command | exit code | log path | passed / failed / not run / reused>
<specialized suites selected and scope reasons; cleanup repeat outcome>
Readiness: <ready to merge | ready for integration | static review only | blocked>
<remaining gates and concrete blockers; never describe missing evidence as a pass>

## Not checked
<any step you could not complete, and why — omit the heading only if there were none>
```

Two reporting rules that matter more than they look:

- **Distinguish "checked and clean" from "not checked."** Silence reads as a
  pass, and a step you skipped looks identical to a step that found nothing.
  If you could not complete a step, say which one and why.
- **Every claim needs a locator.** `file:line` for findings, a commit hash for
  every commit, a source file for every version. A report the user cannot
  verify in ten seconds is a report they will stop trusting.
