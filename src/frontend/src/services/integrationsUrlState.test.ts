import assert from 'node:assert/strict';
import test from 'node:test';
import { activeTab, choiceParam, idParam, pageParam, patchParams, tabParams, visibleTabs } from './integrationsUrlState.ts';

const keys = (roles: string[]) => visibleTabs(roles).map(([key]) => key);

test('tabs a role cannot read are hidden', () => {
  assert.deepEqual(keys(['USER']), ['findings', 'targets', 'history']);
  assert.deepEqual(keys(['VULN']), ['health', 'findings', 'targets', 'history', 'privacy']);
  assert.equal(keys(['ADMIN']).length, 6);
});

test('a hidden or unknown tab in a link falls back to the first visible one', () => {
  assert.equal(activeTab('tab=privacy', ['USER']), 'findings');
  assert.equal(activeTab('tab=nonsense', ['ADMIN']), 'health');
  assert.equal(activeTab('tab=history', ['USER']), 'history');
});

test('changing a filter returns to the first page, paging and selecting do not', () => {
  assert.equal(patchParams('tab=findings&page=3', { severity: 'HIGH' }), 'tab=findings&severity=HIGH');
  assert.equal(patchParams('page=3', { page: 4 }), 'page=4');
  assert.equal(patchParams('page=3', { runId: 7 }), 'page=3&runId=7');
  assert.equal(patchParams('page=3', { tab: 'history', runId: 7 }), 'page=3&tab=history&runId=7');
  assert.equal(patchParams('owner=a&historical=true', { owner: '', historical: false }), '');
});

test('switching tabs keeps only the scope', () => {
  assert.equal(tabParams('tab=findings&scannerId=2&assetId=5&state=OPEN&page=1', 'history'), 'tab=history&scannerId=2&assetId=5');
});

test('parameters from a link are validated', () => {
  const params = new URLSearchParams('assetId=12&runId=-1&page=x&state=OPEN');
  assert.equal(idParam(params, 'assetId'), 12);
  assert.equal(idParam(params, 'runId'), undefined);
  assert.equal(pageParam(params), 0);
  assert.equal(choiceParam(params, 'state', ['OPEN', 'RESOLVED']), 'OPEN');
  assert.equal(choiceParam(params, 'state', ['NEVER']), undefined);
});
