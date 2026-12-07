import assert from 'node:assert/strict';
import test from 'node:test';

import {
  aiMissingSettings, aiUsable, canGenerateEntry, canRaiseGapAction, canRespond, jobItems, jobProgressPercent,
  jobSubject, mailKindForStatus, normalizeAnalysis, parseReviewParam, severityBadge, shouldPoll, toggleId, verdictBadge,
} from './ismsAiLogic';
import type { AiJobDto } from '../../services/ismsService';

const job = (status: AiJobDto['status']) => ({ status }) as Pick<AiJobDto, 'status'>;

test('shouldPoll is true only while a job can still change', () => {
  assert.equal(shouldPoll([]), false);
  assert.equal(shouldPoll([job('SUCCEEDED'), job('FAILED')]), false);
  assert.equal(shouldPoll([job('SUCCEEDED'), job('QUEUED')]), true);
  assert.equal(shouldPoll([job('RUNNING')]), true);
});

test('jobItems accepts a paged envelope, a bare array and nothing', () => {
  const one = { id: 1 } as AiJobDto;
  assert.deepEqual(jobItems({ items: [one] }), [one]);
  assert.deepEqual(jobItems([one]), [one]);
  assert.deepEqual(jobItems(null), []);
  assert.deepEqual(jobItems({}), []);
});

test('verdict and severity badges map to colours', () => {
  assert.equal(verdictBadge('ADEQUATE'), 'bg-success');
  assert.equal(verdictBadge('NEEDS_IMPROVEMENT'), 'bg-warning text-dark');
  assert.equal(verdictBadge('INADEQUATE'), 'bg-danger');
  assert.equal(verdictBadge('???'), 'bg-secondary');
  assert.equal(severityBadge('HIGH'), 'bg-danger');
  assert.equal(severityBadge('MEDIUM'), 'bg-warning text-dark');
  assert.equal(severityBadge('LOW'), 'bg-info text-dark');
  assert.equal(severityBadge(null), 'bg-secondary');
});

test('a gap offers a corrective action only until one exists', () => {
  assert.equal(canRaiseGapAction({ correctiveActionId: null }), true);
  assert.equal(canRaiseGapAction({}), true);
  assert.equal(canRaiseGapAction({ correctiveActionId: 7 }), false);
});

test('jobProgressPercent clamps and tolerates missing totals', () => {
  assert.equal(jobProgressPercent({ progressTotal: null, progressDone: null }), null);
  assert.equal(jobProgressPercent({ progressTotal: 0, progressDone: 0 }), null);
  assert.equal(jobProgressPercent({ progressTotal: 4, progressDone: 1 }), 25);
  assert.equal(jobProgressPercent({ progressTotal: 4, progressDone: 9 }), 100);
});

test('AI actions need both the switch and the API key', () => {
  assert.equal(aiUsable(null), false);
  assert.equal(aiUsable({ enabled: true, configured: false }), false);
  assert.equal(aiUsable({ enabled: true, configured: true }), true);
  assert.deepEqual(aiMissingSettings({ enabled: false, configured: false }), ['SECMAN_ISMS_AI_ENABLED', 'OPENROUTER_API_KEY']);
  assert.deepEqual(aiMissingSettings({ enabled: true, configured: false }), ['OPENROUTER_API_KEY']);
});

test('only missing documents and empty drafts can be generated', () => {
  assert.equal(canGenerateEntry({ documentId: null, documentStatus: null }), true);
  assert.equal(canGenerateEntry({ documentId: 3, documentStatus: 'DRAFT' }), true);
  assert.equal(canGenerateEntry({ documentId: 3, documentStatus: 'APPROVED' }), false);
});

test('jobSubject names the target of each job kind', () => {
  assert.equal(jobSubject({ kind: 'GENERATE_ALL', catalogueCode: null, documentId: null, versionId: null }), 'All missing documents');
  assert.equal(jobSubject({ kind: 'GENERATE', catalogueCode: 'ISMS-POL', documentId: 1, versionId: null }), 'ISMS-POL');
  assert.equal(jobSubject({ kind: 'REVIEW', catalogueCode: null, documentId: 4, versionId: 9 }), 'Document #4 / version #9');
});

test('normalizeAnalysis reads flat and grouped shapes', () => {
  const flat = normalizeAnalysis({ catalogueTotal: 20, mandatoryTotal: 10, averageScore: 71.5, gapsBySeverity: { HIGH: 2 }, lowestScored: [{ documentId: 1 }] });
  assert.equal(flat.catalogueTotal, 20);
  assert.equal(flat.averageScore, 71.5);
  assert.deepEqual(flat.gapsBySeverity, { HIGH: 2 });
  assert.equal(flat.lowestScored.length, 1);
  const grouped = normalizeAnalysis({ catalogue: { catalogueTotal: 5, missingMandatory: [{ code: 'A' }] }, scores: { averageScore: 50, verdictCounts: { ADEQUATE: 1 } } });
  assert.equal(grouped.catalogueTotal, 5);
  assert.equal(grouped.missingMandatory.length, 1);
  assert.equal(grouped.averageScore, 50);
  assert.deepEqual(grouped.verdictCounts, { ADEQUATE: 1 });
  const empty = normalizeAnalysis(null);
  assert.equal(empty.averageScore, null);
  assert.deepEqual(empty.gapsByClause, []);
});

test('parseReviewParam accepts a positive integer only', () => {
  assert.equal(parseReviewParam('?review=12'), 12);
  assert.equal(parseReviewParam('review=3&x=1'), 3);
  assert.equal(parseReviewParam('?review=0'), null);
  assert.equal(parseReviewParam('?review=-4'), null);
  assert.equal(parseReviewParam('?review=1e3'), null);
  assert.equal(parseReviewParam('?review=abc'), null);
  assert.equal(parseReviewParam(''), null);
});

test('mail kind follows the review status', () => {
  assert.equal(mailKindForStatus('DRAFT'), 'INVITATION');
  assert.equal(mailKindForStatus('FINAL'), 'MINUTES');
});

test('the response form needs an invited ISMS_MANAGER and a DRAFT review', () => {
  const invited = [{ userId: 5 }, { userId: 6 }];
  assert.equal(canRespond('DRAFT', invited, 5, ['ISMS_MANAGER']), true);
  assert.equal(canRespond('FINAL', invited, 5, ['ISMS_MANAGER']), false);
  assert.equal(canRespond('DRAFT', invited, 9, ['ISMS_MANAGER']), false);
  assert.equal(canRespond('DRAFT', invited, 5, ['ADMIN']), false);
  assert.equal(canRespond('DRAFT', invited, null, ['ISMS_MANAGER']), false);
});

test('toggleId adds and removes without mutating', () => {
  const ids = [1, 2];
  assert.deepEqual(toggleId(ids, 3), [1, 2, 3]);
  assert.deepEqual(toggleId(ids, 1), [2]);
  assert.deepEqual(ids, [1, 2]);
});
