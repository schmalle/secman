import assert from 'node:assert/strict';
import { test } from 'node:test';

import { normalizeIntegrationPage, normalizeIntegrationRunDetail, type IntegrationRunDetail, scanTargetQuery } from './integrationsService';

test('normalizes an omitted empty content collection', () => {
  const page = normalizeIntegrationPage({
    totalElements: 0,
    totalPages: 0,
    number: 0,
    size: 25,
  });

  assert.deepEqual(page.content, []);
});

test('preserves returned page content', () => {
  const content = [{ id: 1 }];
  const page = normalizeIntegrationPage({
    content,
    totalElements: 1,
    totalPages: 1,
    number: 0,
    size: 25,
  });

  assert.equal(page.content, content);
});


test('normalizes omitted empty historical findings and attachments', () => {
  const result = normalizeIntegrationRunDetail({ run: { id: 1 } } as IntegrationRunDetail);
  assert.deepEqual(result.findings, []);
  assert.deepEqual(result.attachments, []);
  assert.deepEqual(result.screenshots, []);
  assert.equal(result.run.id, 1);
});

test('the scan-target query encodes the mode and omits an empty state', () => {
  assert.equal(scanTargetQuery('pqc'), 'mode=pqc&page=0&size=25');
  assert.equal(new URLSearchParams(scanTargetQuery('visual', 'FAILING', 2)).get('state'), 'FAILING');
});

test('the AWS address filter is sent only when chosen', () => {
  assert.equal(new URLSearchParams(scanTargetQuery('pqc')).has('awsIps'), false);
  assert.equal(new URLSearchParams(scanTargetQuery('security', undefined, 0, 'only')).get('awsIps'), 'only');
});
