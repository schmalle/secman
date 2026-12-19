import assert from 'node:assert/strict';
import test from 'node:test';
import {
  buildRepoQuery,
  countsAreCurrent,
  emptyRepoFilters,
  hasActiveFilters,
  instanceOptions,
  statusBadge,
  totalOpenAlerts,
} from './githubRepos.ts';

test('an empty filter set only carries paging', () => {
  assert.equal(buildRepoQuery(0, 50, emptyRepoFilters), 'page=0&size=50');
  assert.equal(hasActiveFilters(emptyRepoFilters), false);
});

test('filters become query parameters and unknown values are dropped', () => {
  const query = new URLSearchParams(
    buildRepoQuery(2, 50, {
      instance: ' ghe.corp.example ',
      status: 'FORBIDDEN',
      unowned: true,
      minSeverity: 'high',
      search: ' pay ',
    })
  );
  assert.equal(query.get('page'), '2');
  assert.equal(query.get('instance'), 'ghe.corp.example');
  assert.equal(query.get('status'), 'FORBIDDEN');
  assert.equal(query.get('unowned'), 'true');
  assert.equal(query.get('minSeverity'), 'high');
  assert.equal(query.get('q'), 'pay');

  const dropped = new URLSearchParams(buildRepoQuery(0, 50, { ...emptyRepoFilters, status: 'BROKEN', minSeverity: 'urgent' }));
  assert.equal(dropped.has('status'), false);
  assert.equal(dropped.has('minSeverity'), false);
});

test('values with special characters are encoded', () => {
  assert.equal(new URLSearchParams(buildRepoQuery(0, 10, { ...emptyRepoFilters, search: 'a&b=c' })).get('q'), 'a&b=c');
});

test('any filter counts as active', () => {
  assert.equal(hasActiveFilters({ ...emptyRepoFilters, unowned: true }), true);
  assert.equal(hasActiveFilters({ ...emptyRepoFilters, search: '  ' }), false);
});

test('status badges cover every status and use the stored error as tooltip', () => {
  assert.equal(statusBadge('OK').label, 'OK');
  assert.equal(statusBadge('DISABLED').label, 'Disabled');
  assert.equal(statusBadge('FORBIDDEN', 'no permission').title, 'no permission');
  assert.equal(statusBadge('ERROR', 'read failed (HTTP 502)').title, 'read failed (HTTP 502)');
  assert.equal(statusBadge('UNKNOWN').label, 'Unknown');
  assert.equal(statusBadge(undefined).label, 'Unknown');
});

test('only OK counts are current', () => {
  assert.equal(countsAreCurrent('OK'), true);
  assert.equal(countsAreCurrent('ERROR'), false);
  assert.equal(countsAreCurrent(null), false);
});

test('total open alerts sums all four severities and tolerates older payloads', () => {
  assert.equal(totalOpenAlerts({ criticalCount: 1, highCount: 2, mediumCount: 3, lowCount: 4 }), 10);
  assert.equal(totalOpenAlerts({ criticalCount: 1, highCount: 2 }), 3);
});

test('instance options are sorted, de-duplicated and keep the current selection', () => {
  assert.deepEqual(
    instanceOptions([{ githubInstance: 'github.com' }, { githubInstance: 'ghe.corp.example' }, { githubInstance: 'github.com' }, {}], 'old.example'),
    ['ghe.corp.example', 'github.com', 'old.example']
  );
});
