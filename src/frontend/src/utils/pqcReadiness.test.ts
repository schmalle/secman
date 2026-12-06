import assert from 'node:assert/strict';
import test from 'node:test';
import {
  PQC_STATUSES,
  buildPqcQuery,
  formatEndpoint,
  isPqcStatus,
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

test('endpoint formatting brackets IPv6', () => {
  assert.equal(formatEndpoint('example.com', 443), 'example.com:443');
  assert.equal(formatEndpoint('2001:db8::1', 443), '[2001:db8::1]:443');
  assert.equal(formatEndpoint('[::1]', 8443), '[::1]:8443');
  assert.equal(formatEndpoint('example.com', null), 'example.com');
});
