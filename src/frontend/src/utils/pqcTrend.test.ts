import assert from 'node:assert/strict';
import test from 'node:test';
import { buildPqcTrendQuery, hasTrendData, toTrendRows } from './pqcTrend.ts';

test('rows keep the API order, fill missing verdicts and add up', () => {
  const rows = toTrendRows([
    { weekEnd: '2026-01-04T00:00:00Z', assetsByVerdict: { READY: 2, NOT_READY: 3 } },
    { weekEnd: '2026-01-11T00:00:00Z' },
  ]);
  assert.deepEqual(rows.map((row) => row.weekEnd), ['2026-01-04T00:00:00Z', '2026-01-11T00:00:00Z']);
  assert.deepEqual(rows[0].counts, { READY: 2, PARTIAL: 0, NOT_READY: 3, UNKNOWN: 0 });
  assert.equal(rows[0].total, 5);
  assert.equal(rows[1].total, 0);
});

test('a history of zeros or nothing is empty', () => {
  assert.equal(hasTrendData(toTrendRows(undefined)), false);
  assert.equal(hasTrendData(toTrendRows([{ weekEnd: 'w', assetsByVerdict: { READY: 0 } }])), false);
  assert.equal(hasTrendData(toTrendRows([{ weekEnd: 'w', assetsByVerdict: { UNKNOWN: 1 } }])), true);
});

test('the trend query carries the asset only when given', () => {
  assert.equal(buildPqcTrendQuery(12, null), 'weeks=12');
  assert.equal(buildPqcTrendQuery(52, 42), 'weeks=52&assetId=42');
});
