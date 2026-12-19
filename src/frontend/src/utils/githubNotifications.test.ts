import assert from 'node:assert/strict';
import test from 'node:test';
import {
  DEFAULT_FORM,
  buildRequest,
  canSendNotifications,
  confirmMessage,
  oversightCount,
  oversightWarning,
  parseDomains,
  resultSummary,
  statusBadge,
  type NotificationResult,
} from './githubNotifications.ts';

/** A finished send result with fields overridable per test. */
function result(over: Partial<NotificationResult> = {}): NotificationResult {
  return {
    status: 'SUCCESS', policy: 'digest', dryRun: false, sendId: 's', period: '2026-W51', minSeverity: 'high', reposSelected: 4, ownerMails: 3,
    oversightMails: 2, sent: 5, failed: 0, alreadySent: 0, skippedFailed: 0, retried: 0, oversightUndeliverable: false, oversightRecipients: [],
    unownedRepos: [], rejectedByDomain: [], exceptedRepos: [], oversight: {}, mails: [], ...over,
  };
}

test('a blank domain list means no restriction and a list is lower-cased and de-duplicated', () => {
  assert.deepEqual(parseDomains('  '), { domains: null, invalid: [] });
  assert.deepEqual(parseDomains('Corp.example, b.example;corp.example\nc.example'), { domains: ['corp.example', 'b.example', 'c.example'], invalid: [] });
});

test('anything that is not a plain domain is reported', () => {
  assert.deepEqual(parseDomains('corp.example, evil/path, @x.example, nodot').invalid, ['evil/path', '@x.example', 'nodot']);
});

test('only ADMIN and SECCHAMPION may send', () => {
  assert.equal(canSendNotifications(['ADMIN']), true);
  assert.equal(canSendNotifications(['USER', 'SECCHAMPION']), true);
  assert.equal(canSendNotifications(['VULN']), false);
  assert.equal(canSendNotifications([]), false);
});

test('the digest request carries the minimum severity and the domains and no force', () => {
  const built = buildRequest({ ...DEFAULT_FORM, domains: 'corp.example', force: true });
  assert.deepEqual(built.request, { policy: 'digest', minSeverity: 'high', allowedDomains: ['corp.example'] });
  assert.equal(built.error, null);
});

test('force is only sent for non-decrease and the severity only for a digest', () => {
  assert.deepEqual(buildRequest({ ...DEFAULT_FORM, policy: 'non-decrease', force: true }).request, { policy: 'non-decrease', force: true });
  assert.deepEqual(buildRequest({ ...DEFAULT_FORM, policy: 'new-critical', force: true }).request, { policy: 'new-critical' });
});

test('retry failed adds the flag and a repository id must be positive digits', () => {
  assert.equal(buildRequest(DEFAULT_FORM, true).request?.retryFailed, true);
  assert.equal(buildRequest({ ...DEFAULT_FORM, repositoryId: '42' }).request?.onlyRepositoryId, 42);
  assert.match(buildRequest({ ...DEFAULT_FORM, repositoryId: '0' }).error ?? '', /positive/);
  assert.match(buildRequest({ ...DEFAULT_FORM, repositoryId: '1;2' }).error ?? '', /positive/);
  assert.match(buildRequest({ ...DEFAULT_FORM, domains: 'bad domain!' }).error ?? '', /Not a domain/);
});

test('statuses map to a label and a class', () => {
  assert.equal(statusBadge('SENT').className, 'bg-success');
  assert.equal(statusBadge('FAILED').label, 'Failed');
  assert.equal(statusBadge('PARTIAL_FAILURE').className, 'bg-warning text-dark');
  assert.equal(statusBadge('DRY_RUN').label, 'Preview');
  assert.equal(statusBadge(undefined).label, 'Unknown');
});

test('the summary line differs for a preview and a send', () => {
  assert.equal(resultSummary(result({ dryRun: true })), 'Preview: 4 repositories, 3 owner mails, 2 oversight mails');
  assert.equal(resultSummary(result({ failed: 1, alreadySent: 2 })), '5 sent, 1 failed, 2 already sent');
});

test('the confirm text names the scope and the counts, and the retry wording differs', () => {
  const request = buildRequest({ ...DEFAULT_FORM, domains: 'corp.example' }).request!;
  assert.match(confirmMessage(request, result()), /3 owner mails and 2 oversight mails, only to corp\.example/);
  assert.match(confirmMessage({ policy: 'digest' }, null), /every recipient domain/);
  assert.match(confirmMessage({ policy: 'digest', retryFailed: true }, null), /Resend the failed digest mails/);
});

test('an undeliverable oversight mail warns and the sections are counted', () => {
  assert.equal(oversightWarning(result()), null);
  assert.match(oversightWarning(result({ oversightUndeliverable: true })) ?? '', /oversight mail would not be delivered/);
  assert.equal(oversightCount(result({ oversight: { a: ['x', 'y'], b: ['z'] } })), 3);
});
