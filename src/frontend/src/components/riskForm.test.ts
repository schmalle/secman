import { test } from 'node:test';
import assert from 'node:assert/strict';
import { blankRiskForm, ownerLabel, riskFormFrom, riskPayload } from './riskForm';

const filled = { ...blankRiskForm, name: 'n', description: 'd', status: 'MITIGATED', severity: 'HIGH', deadline: '2027-01-31' };

test('everything the form collects reaches the API', () => {
  const payload = riskPayload({ ...filled, subject: 'ASSET', assetId: 7, applicationId: 9, owner: '3' });
  assert.deepEqual(payload, {
    name: 'n', description: 'd', likelihood: 1, impact: 1, status: 'MITIGATED', severity: 'HIGH', deadline: '2027-01-31',
    subject: 'ASSET', assetId: 7, applicationId: undefined, ownerId: 3, ownerEmail: undefined,
  });
});

test('the subject decides which id is sent', () => {
  assert.equal(riskPayload({ ...filled, subject: 'APPLICATION', assetId: 7, applicationId: 9 }).applicationId, 9);
  const isms = riskPayload({ ...filled, subject: 'ISMS', assetId: 7, applicationId: 9 });
  assert.equal(isms.assetId ?? isms.applicationId, undefined);
});

test('an email owner is sent trimmed, and no owner clears it', () => {
  assert.equal(riskPayload({ ...filled, owner: 'email', ownerEmail: ' a@example.com ' }).ownerEmail, 'a@example.com');
  assert.equal(riskPayload({ ...filled, owner: '', ownerEmail: 'old@example.com' }).ownerEmail, '');
});

test('editing starts from what is stored', () => {
  const base = { name: 'n', description: 'd', likelihood: 2, impact: 3 };
  const byUser = riskFormFrom({ ...base, subjectType: 'APPLICATION', applicationId: 9, owner: { id: 3, username: 'anna' } });
  assert.deepEqual([byUser.subject, byUser.applicationId, byUser.owner], ['APPLICATION', 9, '3']);
  const byMail = riskFormFrom({ ...base, subjectType: 'ASSET', asset: { id: 7, name: 'a' }, ownerEmail: 'x@example.com' });
  assert.deepEqual([byMail.assetId, byMail.owner, byMail.ownerEmail], [7, 'email', 'x@example.com']);
});

test('the table shows a username, an email or a dash', () => {
  assert.equal(ownerLabel({ owner: { id: 1, username: 'anna' } }), 'anna');
  assert.equal(ownerLabel({ ownerEmail: 'x@example.com' }), 'x@example.com');
  assert.equal(ownerLabel({}), '-');
});
