import assert from 'node:assert/strict';
import test from 'node:test';

import {
  allowedAuditActions,
  allowedCapaMoves,
  allowedDocumentActions,
  badgeClass,
  canDeleteCapa,
  canUploadVersion,
  clampPercent,
  flattenSnapshot,
  formatPercent,
  humanize,
  isOverdue,
  safeParseJson,
  soaValidationError,
  ownerOptions,
  addPerson,
  isEmail,
  splitPeople,
 } from './ismsLogic';

test('document actions follow the lifecycle table', () => {
  assert.deepEqual(allowedDocumentActions('DRAFT'), ['SUBMIT', 'RETIRE']);
  assert.deepEqual(allowedDocumentActions('IN_REVIEW'), ['APPROVE', 'REJECT']);
  assert.deepEqual(allowedDocumentActions('APPROVED'), ['REVISE', 'RETIRE']);
  assert.deepEqual(allowedDocumentActions('RETIRED'), []);
  assert.deepEqual(allowedDocumentActions('BOGUS'), []);
  assert.equal(canUploadVersion('DRAFT'), true);
  assert.equal(canUploadVersion('APPROVED'), false);
});

test('audit actions follow the lifecycle table', () => {
  assert.deepEqual(allowedAuditActions('PLANNED'), ['START']);
  assert.deepEqual(allowedAuditActions('IN_PROGRESS'), ['REPORT']);
  assert.deepEqual(allowedAuditActions('REPORTED'), ['CLOSE']);
  assert.deepEqual(allowedAuditActions('CLOSED'), []);
});

test('CAPA moves: closing needs a note, verification may go back', () => {
  assert.deepEqual(allowedCapaMoves('OPEN').map((m) => m.to), ['ANALYSIS']);
  const verificationMoves = allowedCapaMoves('VERIFICATION');
  assert.deepEqual(verificationMoves.map((m) => m.to), ['CLOSED', 'IMPLEMENTATION']);
  assert.equal(verificationMoves[0].needsNote, true);
  assert.equal(verificationMoves[1].backward, true);
  assert.deepEqual(allowedCapaMoves('CLOSED'), []);
});

test('CAPA delete only when OPEN and not tied to a finding', () => {
  assert.equal(canDeleteCapa('OPEN', null), true);
  assert.equal(canDeleteCapa('OPEN', 4), false);
  assert.equal(canDeleteCapa('ANALYSIS', null), false);
});

test('overdue ignores finished items and missing dates', () => {
  assert.equal(isOverdue('2026-01-01', false, '2026-06-01'), true);
  assert.equal(isOverdue('2026-06-01', false, '2026-06-01'), false);
  assert.equal(isOverdue('2026-01-01', true, '2026-06-01'), false);
  assert.equal(isOverdue(null, false, '2026-06-01'), false);
});

test('percent helpers', () => {
  assert.equal(formatPercent(44.44), '44.4%');
  assert.equal(formatPercent(50), '50%');
  assert.equal(formatPercent(null), '-');
  assert.equal(clampPercent(120), 100);
  assert.equal(clampPercent(-3), 0);
  assert.equal(clampPercent(undefined), 0);
});

test('badge and label helpers', () => {
  assert.equal(badgeClass('APPROVED'), 'bg-success');
  assert.equal(badgeClass('OFF_TRACK'), 'bg-danger');
  assert.equal(badgeClass('unknown'), 'bg-secondary');
  assert.equal(humanize('IN_REVIEW'), 'In review');
});

test('SoA requires justification for non-applicable controls', () => {
  assert.notEqual(soaValidationError(false, '  '), null);
  assert.equal(soaValidationError(false, 'No physical offices'), null);
  assert.equal(soaValidationError(true, ''), null);
});

test('snapshot parsing never throws and flattens nested values', () => {
  assert.equal(safeParseJson('{bad'), null);
  assert.equal(safeParseJson(null), null);
  const flat = flattenSnapshot(safeParseJson('{"soa":{"total":93},"lastManagementReview":null}'));
  assert.deepEqual(flat, [
    { label: 'soa.total', value: '93' },
    { label: 'lastManagementReview', value: '-' },
  ]);
});

test('the owner list keeps a stored value that matches no user', () => {
  assert.deepEqual(ownerOptions(['anna', 'ben'], ''), ['anna', 'ben']);
  assert.deepEqual(ownerOptions(['anna', 'ben'], 'ben'), ['anna', 'ben']);
  assert.deepEqual(ownerOptions(['anna'], 'IT department'), ['IT department', 'anna']);
});

test('several people are kept as one readable text', () => {
  assert.deepEqual(splitPeople(' anna, ben;\ncarl@example.com ,'), ['anna', 'ben', 'carl@example.com']);
  assert.equal(addPerson('anna, ben', 'carl'), 'anna, ben, carl');
  assert.equal(addPerson('anna', ' ANNA '), 'anna');
  assert.equal(addPerson(null, 'anna'), 'anna');
});

test('an email address needs a local part, a domain and no spaces', () => {
  assert.ok(isEmail('a.b@example.com'));
  for (const bad of ['', 'a', 'a@b', 'a b@example.com', 'a@example.com, c@example.com']) assert.ok(!isEmail(bad), bad);
});

