import assert from 'node:assert/strict';
import test from 'node:test';
import {
  PQC_STATUSES,
  PQC_VERDICTS,
  buildPqcAssetQuery,
  buildPqcExportPath,
  buildPqcQuery,
  formatEndpoint,
  isPqcStatus,
  isPqcVerdict,
  notifyErrorMessage,
  ownerLabel,
  verdictBadgeClass,
  verdictLabel,
  statusBadgeClass,
  statusLabel,
} from './pqcReadiness.ts';

test('statuses are ordered most severe first', () => {
  assert.deepEqual(PQC_STATUSES, ['NO_TLS13', 'CLASSICAL_ONLY', 'INCONCLUSIVE', 'PQ_SUPPORTED', 'PQ_PREFERRED']);
});

test('unknown statuses fall back safely', () => {
  assert.equal(isPqcStatus('CLASSICAL_ONLY'), true);
  assert.equal(isPqcStatus('toString'), false);
  assert.equal(statusLabel('WHATEVER'), 'WHATEVER');
  assert.equal(statusBadgeClass('WHATEVER'), 'bg-secondary');
  assert.equal(statusLabel('PQ_PREFERRED'), 'PQ preferred');
});

test('query builder clamps size and page', () => {
  assert.equal(buildPqcQuery({ size: 1000 }), 'page=0&size=100');
  assert.equal(buildPqcQuery({ size: 0, page: -3 }), 'page=0&size=1');
  assert.equal(buildPqcQuery({}), 'page=0&size=50');
  assert.equal(buildPqcQuery({ size: Number.NaN, page: 2.7 }), 'page=2&size=50');
});

test('query builder drops unknown statuses and encodes search', () => {
  assert.equal(buildPqcQuery({ status: 'BOGUS' }), 'page=0&size=50');
  assert.equal(buildPqcQuery({ status: 'NO_TLS13' }), 'page=0&size=50&status=NO_TLS13');
  assert.equal(buildPqcQuery({ search: ' a&b=c ' }), 'page=0&size=50&search=a%26b%3Dc');
  assert.equal(buildPqcQuery({ search: '   ' }), 'page=0&size=50');
  assert.ok(buildPqcQuery({ search: 'x'.repeat(500) }).endsWith('x'.repeat(200)));
});

test('query builder carries the asset only when given', () => {
  assert.equal(buildPqcQuery({ assetId: 42 }), 'page=0&size=50&assetId=42');
  assert.equal(buildPqcQuery({ assetId: null }), 'page=0&size=50');
});

test('endpoint formatting brackets IPv6', () => {
  assert.equal(formatEndpoint('example.com', 443), 'example.com:443');
  assert.equal(formatEndpoint('2001:db8::1', 443), '[2001:db8::1]:443');
  assert.equal(formatEndpoint('[::1]', 8443), '[::1]:8443');
  assert.equal(formatEndpoint('example.com', null), 'example.com');
});

test('verdicts are labelled and unknown values fall back safely', () => {
  assert.deepEqual(PQC_VERDICTS.map(verdictLabel), ['Ready', 'Partly ready', 'Not ready', 'Unknown']);
  assert.equal(isPqcVerdict('toString'), false);
  assert.equal(verdictLabel('WHATEVER'), 'WHATEVER');
  assert.equal(verdictBadgeClass('WHATEVER'), 'bg-secondary');
});

test('asset query and export path carry only known filters', () => {
  assert.equal(buildPqcAssetQuery({ size: 1000, verdict: 'BOGUS' }), 'page=0&size=100');
  assert.equal(
    buildPqcAssetQuery({ page: 2, verdict: 'PARTIAL', search: ' a&b ' }),
    'page=2&size=50&verdict=PARTIAL&search=a%26b',
  );
  assert.equal(buildPqcExportPath({ page: 3, search: '  ' }), '/api/pqc/assets/export');
  assert.equal(
    buildPqcExportPath({ page: 3, verdict: 'READY', search: 'web' }),
    '/api/pqc/assets/export?verdict=READY&search=web',
  );
});

test('the import placeholder is not shown as an owner', () => {
  assert.equal(ownerLabel('CLI-IMPORT'), 'No owner set');
  assert.equal(ownerLabel(undefined), 'No owner set');
  assert.equal(ownerLabel('alice'), 'alice');
});

test('notification errors name a concurrent run and an unknown send result', () => {
  assert.match(notifyErrorMessage(409, true), /already in progress/);
  assert.match(notifyErrorMessage(500, true), /unknown/);
  assert.match(notifyErrorMessage(undefined, false), /preview/);
});
