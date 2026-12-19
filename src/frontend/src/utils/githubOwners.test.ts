import assert from 'node:assert/strict';
import test from 'node:test';
import {
  availableDecisions,
  canManageIdentities,
  canReviewContacts,
  canRunDiscovery,
  confidenceClass,
  contactIdentity,
  contactStatusBadge,
  discoverySummary,
  identityLinksQuery,
  importSummaryText,
  ownerSummary,
  recipientChip,
  sourceLabel,
  validateIdentityForm,
} from './githubOwners.ts';

test('recipients win over a suggestion and carry source and confidence', () => {
  const summary = ownerSummary({
    recipients: [{ email: 'team@corp.example', source: 'CUSTOM_PROPERTY', confidence: 'AUTHORITATIVE' }],
    bestSuggestion: { contactId: 1, email: 'x@corp.example', login: '', source: 'CODEOWNERS', confidence: 'HIGH' },
  });
  assert.equal(summary.kind, 'recipients');
  if (summary.kind === 'recipients') {
    assert.deepEqual(summary.chips[0], {
      email: 'team@corp.example',
      label: 'Property',
      className: 'bg-success',
      title: 'Property, authoritative',
    });
  }
});

test('without recipients the best suggestion is shown, else unowned', () => {
  const suggestion = { contactId: 4, email: 'dev@corp.example', login: 'dev', source: 'COMMIT_ACTIVITY', confidence: 'MEDIUM' };
  assert.deepEqual(ownerSummary({ recipients: [], bestSuggestion: suggestion }), { kind: 'suggestion', suggestion });
  assert.deepEqual(ownerSummary({ recipients: null, bestSuggestion: null }), { kind: 'unowned' });
  assert.deepEqual(ownerSummary({}), { kind: 'unowned' });
});

test('source labels and confidence colours; an unknown source is shown as it is', () => {
  assert.equal(sourceLabel('COMMIT_ACTIVITY'), 'Committer');
  assert.equal(sourceLabel('SOMETHING_NEW'), 'SOMETHING_NEW');
  assert.equal(confidenceClass('HIGH'), 'bg-primary');
  assert.equal(confidenceClass('MEDIUM'), 'bg-info text-dark');
  assert.match(confidenceClass('LOW'), /bg-light/);
  assert.equal(recipientChip({ email: 'a@corp.example', source: 'ORG_MAPPING', confidence: 'MEDIUM' }).label, 'Org mapping');
});

test('a decision offers only what changes the state', () => {
  assert.deepEqual(availableDecisions({ status: 'SUGGESTED' }), ['confirm', 'reject']);
  assert.deepEqual(availableDecisions({ status: 'CONFIRMED' }), ['reject']);
  assert.deepEqual(availableDecisions({ status: 'REJECTED' }), ['confirm']);
  assert.equal(contactStatusBadge('CONFIRMED').label, 'Confirmed');
  assert.equal(contactStatusBadge('REJECTED').className, 'bg-secondary');
  assert.equal(contactStatusBadge('SUGGESTED').label, 'Suggested');
});

test('contact identity joins the address and the login', () => {
  assert.equal(contactIdentity({ email: 'a@corp.example', login: 'alice' }), 'a@corp.example @alice');
  assert.equal(contactIdentity({ email: 'a@corp.example', login: '' }), 'a@corp.example');
  assert.equal(contactIdentity({ email: '', login: 'alice' }), '@alice');
});

test('role checks mirror the controllers', () => {
  assert.equal(canReviewContacts(['SECCHAMPION']), true);
  assert.equal(canReviewContacts(['USER']), false);
  assert.equal(canRunDiscovery(['VULN']), true);
  assert.equal(canRunDiscovery(['SECCHAMPION']), false);
  assert.equal(canManageIdentities(['ADMIN']), true);
  assert.equal(canManageIdentities(['VULN', 'SECCHAMPION']), false);
});

test('the identity form rejects bad hosts, logins and several addresses', () => {
  const valid = { instance: ' GitHub.com ', login: 'jdoe', email: 'jane@corp.example' };
  assert.equal(validateIdentityForm(valid), null);
  assert.match(validateIdentityForm({ ...valid, instance: 'not a host' }) ?? '', /Instance/);
  assert.match(validateIdentityForm({ ...valid, login: '../x' }) ?? '', /Login/);
  assert.match(validateIdentityForm({ ...valid, email: 'a@corp.example, b@corp.example' }) ?? '', /e-mail/);
  assert.equal(validateIdentityForm({ ...valid, login: 'jdoe_corp' }), null);
});

test('discovery and import summaries', () => {
  const base = { status: 'PARTIAL', dryRun: false, reposEvaluated: 10, reposResolved: 8, reposFailed: 2, reposUnowned: 3, contactsWritten: 5, rateLimited: true, staleSuggestionsDeleted: 0, errors: [] };
  assert.equal(discoverySummary(base), 'Owner discovery partial: 10 evaluated, 8 resolved, 3 unowned, 2 failed. Stopped early at the GitHub API budget; run again later.');
  assert.equal(discoverySummary({ ...base, dryRun: true, status: 'DRY_RUN', reposFailed: 0, rateLimited: false }), 'Dry run (nothing written): 10 evaluated, 8 resolved, 3 unowned.');
  assert.equal(importSummaryText({ created: 2, updated: 1, skipped: 1, errors: ['Row 3: bad'] }), '2 created, 1 updated, 1 rejected. First problem: Row 3: bad');
  assert.equal(importSummaryText({ created: 1, updated: 0, skipped: 0, errors: [] }), '1 created, 0 updated, 0 rejected');
});

test('the identity list query leaves a blank search out', () => {
  assert.equal(identityLinksQuery(0, 50, '  '), 'page=0&size=50');
  assert.equal(identityLinksQuery(2, 50, ' jdoe '), 'page=2&size=50&search=jdoe');
});
