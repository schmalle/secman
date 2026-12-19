import assert from 'node:assert/strict';
import test from 'node:test';
import {
  formatDuration,
  hasRunningRun,
  importSummary,
  isRunning,
  MAX_WAIT_MS,
  pollRun,
  runDurationSeconds,
  runStatusBadge,
  shouldStopPolling,
  visibleErrors,
  type GithubImportRun,
} from './githubImportRuns.ts';

/** A finished SUCCESS run, with fields overridable per test. */
function run(over: Partial<GithubImportRun> = {}): GithubImportRun {
  return {
    id: 7,
    trigger: 'UI',
    actor: 'alice@example.com',
    startedAt: '2026-12-19T05:40:00Z',
    finishedAt: '2026-12-19T05:43:05Z',
    status: 'SUCCESS',
    reposSeen: 12,
    reposOk: 12,
    reposFailed: 0,
    reposRemoved: 0,
    alertsOpen: 30,
    rateLimited: false,
    errors: [],
    ...over,
  };
}

test('status badges cover every status and fall back for unknown ones', () => {
  assert.equal(runStatusBadge('RUNNING').label, 'Running');
  assert.equal(runStatusBadge('SUCCESS').className, 'bg-success');
  assert.equal(runStatusBadge('PARTIAL').label, 'Partial');
  assert.equal(runStatusBadge('FAILURE').className, 'bg-danger');
  assert.equal(runStatusBadge('???').label, 'Unknown');
  assert.equal(runStatusBadge(null).label, 'Unknown');
});

test('only a RUNNING run is running', () => {
  assert.equal(isRunning(run({ status: 'RUNNING' })), true);
  assert.equal(isRunning(run({ status: 'PARTIAL' })), false);
  assert.equal(isRunning(null), false);
  assert.equal(hasRunningRun([run(), run({ status: 'RUNNING' })]), true);
  assert.equal(hasRunningRun([run()]), false);
});

test('duration is null while running and for bad times', () => {
  assert.equal(runDurationSeconds(run()), 185);
  assert.equal(runDurationSeconds(run({ finishedAt: null })), null);
  assert.equal(runDurationSeconds(run({ finishedAt: 'nope' })), null);
  assert.equal(runDurationSeconds(run({ finishedAt: '2026-12-19T05:00:00Z' })), null);
});

test('durations read naturally', () => {
  assert.equal(formatDuration(null), '-');
  assert.equal(formatDuration(45), '45 s');
  assert.equal(formatDuration(185), '3 min 5 s');
  assert.equal(formatDuration(120), '2 min');
  assert.equal(formatDuration(3720), '1 h 2 min');
});

test('the summary names counts, removals, rate limit and errors', () => {
  assert.equal(importSummary(run()), 'Import run 7 success: 12 repositories, 0 failed, 30 open alerts');
  const partial = importSummary(run({ status: 'PARTIAL', reposFailed: 2, reposRemoved: 1, rateLimited: true, errors: ['a', 'b'] }));
  assert.match(partial, /partial: 12 repositories, 2 failed, 30 open alerts, 1 no longer listed/);
  assert.match(partial, /rate limit/);
  assert.match(partial, /2 errors/);
});

test('polling stops when the run ended or the wait ran out', () => {
  assert.equal(shouldStopPolling(run({ status: 'RUNNING' }), 1000), false);
  assert.equal(shouldStopPolling(run({ status: 'SUCCESS' }), 1000), true);
  assert.equal(shouldStopPolling(run({ status: 'RUNNING' }), MAX_WAIT_MS), true);
  assert.equal(shouldStopPolling(null, 0), true);
});

test('errors are flattened to single lines and capped', () => {
  const many = Array.from({ length: 60 }, (_, i) => `repo${i}: failed\nwith detail`);
  const { shown, hidden } = visibleErrors({ errors: many });
  assert.equal(shown.length, 50);
  assert.equal(hidden, 10);
  assert.ok(shown.every((line) => !line.includes('\n')));
  assert.deepEqual(visibleErrors({ errors: [] }), { shown: [], hidden: 0 });
});

test('pollRun reads until the run ends', async () => {
  const states: GithubImportRun[] = [run({ status: 'RUNNING' }), run({ status: 'RUNNING' }), run({ status: 'PARTIAL' })];
  let reads = 0;
  let slept = 0;
  const result = await pollRun({
    fetchRun: async () => states[reads++],
    sleep: async () => { slept++; },
    now: () => 0,
    active: () => true,
  });
  assert.equal(result?.status, 'PARTIAL');
  assert.equal(reads, 3);
  assert.equal(slept, 2);
});

test('pollRun gives up after the longest wait and returns the last state', async () => {
  let clock = 0;
  const result = await pollRun({
    fetchRun: async () => run({ status: 'RUNNING' }),
    sleep: async () => { clock += MAX_WAIT_MS; },
    now: () => clock,
    active: () => true,
  });
  assert.equal(result?.status, 'RUNNING');
});

test('pollRun returns null without reading when the page is gone', async () => {
  let reads = 0;
  const result = await pollRun({
    fetchRun: async () => { reads++; return run(); },
    sleep: async () => {},
    now: () => 0,
    active: () => false,
  });
  assert.equal(result, null);
  assert.equal(reads, 0);
});
