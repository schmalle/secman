import assert from 'node:assert/strict';
import test from 'node:test';
import { collectorStatusBadge, collectorSummary, NO_COLLECTORS_HINT, type GithubCollector } from './githubCollectors.ts';

const base: GithubCollector = {
  scannerId: 12, name: 'ghe collector', githubInstance: 'ghe.corp.example.com', enabled: true, serviceUserId: 5,
  lastRunRepositories: 0, repositories: 0,
};

test('status badge distinguishes the run states and the missing run', () => {
  assert.equal(collectorStatusBadge('SUCCESS').className, 'bg-success');
  assert.equal(collectorStatusBadge('PARTIAL').label, 'Partial');
  assert.equal(collectorStatusBadge('FAILURE').className, 'bg-danger');
  assert.equal(collectorStatusBadge(null).label, 'No submission yet');
  assert.equal(collectorStatusBadge('SOMETHING').label, 'SOMETHING');
});

test('summary reads differently before and after the first run', () => {
  assert.match(collectorSummary(base), /nothing submitted yet/);
  assert.match(collectorSummary({ ...base, lastRunId: 9, lastRunRepositories: 120, repositories: 118 }), /118 active repositories, last run reported 120/);
});

test('the empty-state hint names the scanner kind', () => {
  assert.match(NO_COLLECTORS_HINT, /Dependabot collector/);
});
