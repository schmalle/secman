import assert from 'node:assert/strict';
import test from 'node:test';
import { findingQuery, safeEvidenceUrl, coverageLabel, cweUrl, enumLabel, scanStateLabel, normalizeCwe, normalizeCategory } from './integrationPresentation.ts';

test('finding filters encode values without injecting another filter', () => {
  const query = findingQuery({ owner: 'a&state=RESOLVED', source: 'VISUAL', state: 'OPEN' }, 2);
  const parsed = new URLSearchParams(query);
  assert.equal(parsed.get('owner'), 'a&state=RESOLVED');
  assert.equal(parsed.get('state'), 'OPEN');
  assert.equal(parsed.get('page'), '2');
  assert.equal(parsed.get('size'), '25');
});

test('evidence links reject executable schemes and embedded credentials', () => {
  assert.equal(safeEvidenceUrl('javascript:alert(1)'), null);
  assert.equal(safeEvidenceUrl('data:text/html,hi'), null);
  assert.equal(safeEvidenceUrl('https://user:password@example.com'), null);
  assert.equal(safeEvidenceUrl('https://example.com/issue/1'), 'https://example.com/issue/1');
});

test('coverage distinguishes never scanned, failed, stale and partial from healthy', () => {
  assert.equal(coverageLabel({ lastStatus: null, stale: true }), 'Not scanned');
  assert.equal(coverageLabel({ lastStatus: 'FAILED', stale: false }), 'Failed');
  assert.equal(coverageLabel({ lastStatus: 'SUCCESS', stale: true }), 'Stale');
  assert.equal(coverageLabel({ lastStatus: 'PARTIAL', stale: false }), 'Partial');
  assert.equal(coverageLabel({ lastStatus: 'SUCCESS', stale: false }), 'Current');
});

test('CWE links are built only from a validated number', () => {
  assert.equal(cweUrl('CWE-079'), 'https://cwe.mitre.org/data/definitions/79.html');
  assert.equal(cweUrl('CWE-79/../x'), null);
  assert.equal(cweUrl('CWE-1234567'), null);
  assert.equal(cweUrl(null), null);
});

test('scan states and enum values read as plain text', () => {
  assert.equal(scanStateLabel('SKIPPED').label, 'Skipped on purpose');
  assert.equal(scanStateLabel('NEW_STATE').label, 'NEW_STATE');
  assert.equal(enumLabel('NEEDS_REVIEW'), 'Needs review');
});

test('the CWE filter accepts what people type and holds back partial input', () => {
  assert.equal(normalizeCwe(' cwe-79 '), 'CWE-79');
  assert.equal(normalizeCwe('79'), 'CWE-79');
  assert.equal(normalizeCwe('  '), '');
  for (const partial of ['c', 'CWE', 'CWE-', 'CWE-1234567', 'CWE-79x']) assert.equal(normalizeCwe(partial), null);
});

test('the category filter is lower case and holds back what the server rejects', () => {
  assert.equal(normalizeCategory(' Contact '), 'contact');
  assert.equal(normalizeCategory('special-data'), 'special-data');
  assert.equal(normalizeCategory(''), '');
  for (const invalid of ['-a', 'a b', 'e_mail', 'a'.repeat(51)]) assert.equal(normalizeCategory(invalid), null);
});
