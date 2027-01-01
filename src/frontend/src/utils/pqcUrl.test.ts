import assert from 'node:assert/strict';
import test from 'node:test';
import { adjacentPqcTab, buildPqcSearch, parsePqcLocation } from './pqcUrl.ts';

test('the location is read from the query string', () => {
  assert.deepEqual(parsePqcLocation('?tab=trend&assetId=42'), { tab: 'trend', assetId: 42 });
  assert.deepEqual(parsePqcLocation(''), { tab: 'assets', assetId: null });
  assert.equal(parsePqcLocation('?tab=toString').tab, 'assets');
  for (const bad of ['0', '-1', '1.5', '1e3', 'abc', '', '99999999999999999999']) {
    assert.equal(parsePqcLocation(`?assetId=${bad}`).assetId, null, bad);
  }
});

test('the query string is rewritten and foreign parameters are kept', () => {
  assert.equal(buildPqcSearch('', { tab: 'trend', assetId: 42 }), '?tab=trend&assetId=42');
  assert.equal(buildPqcSearch('?x=1&tab=trend&assetId=42', { tab: 'assets', assetId: null }), '?x=1&tab=assets');
});

test('arrow keys move through three tabs and wrap', () => {
  assert.equal(adjacentPqcTab('assets', 'ArrowRight'), 'endpoints');
  assert.equal(adjacentPqcTab('endpoints', 'ArrowRight'), 'trend');
  assert.equal(adjacentPqcTab('trend', 'ArrowRight'), 'assets');
  assert.equal(adjacentPqcTab('assets', 'ArrowLeft'), 'trend');
  assert.equal(adjacentPqcTab('trend', 'ArrowLeft'), 'endpoints');
  assert.equal(adjacentPqcTab('assets', 'Enter'), null);
});
