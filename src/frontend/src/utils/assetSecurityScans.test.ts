import test from 'node:test';
import assert from 'node:assert/strict';
import { assetPqcVerdict, canReadScanDetail, integrationsLink, pqcEndpointsLink } from './assetSecurityScans';
import { findingQuery } from '../services/integrationPresentation';

test('only ADMIN, VULN and SECCHAMPION read scan detail', () => {
  for (const role of ['ADMIN', 'VULN', 'SECCHAMPION']) assert.equal(canReadScanDetail(['USER', role]), true);
  assert.equal(canReadScanDetail(['USER', 'RISK', 'CYBERDEF']), false);
  assert.equal(canReadScanDetail([]), false);
});

test('the worst endpoint decides the verdict', () => {
  assert.equal(assetPqcVerdict(['PQ_PREFERRED', 'CLASSICAL_ONLY'], 2), 'NOT_READY');
  assert.equal(assetPqcVerdict(['INCONCLUSIVE', 'PQ_SUPPORTED'], 2), 'PARTIAL');
  assert.equal(assetPqcVerdict(['PQ_PREFERRED', 'INCONCLUSIVE'], 2), 'UNKNOWN');
  assert.equal(assetPqcVerdict(['PQ_PREFERRED'], 1), 'READY');
  assert.equal(assetPqcVerdict([], 0), null);
});

test('a partly read endpoint list only yields a verdict that cannot get worse', () => {
  assert.equal(assetPqcVerdict(['PQ_PREFERRED'], 30), null);
  assert.equal(assetPqcVerdict(['NO_TLS13'], 30), 'NOT_READY');
});

test('links carry the asset filter', () => {
  assert.equal(integrationsLink('history', 7), '/integrations?tab=history&assetId=7');
  assert.equal(integrationsLink('findings', 7), '/integrations?tab=findings&assetId=7&historical=true');
  assert.equal(pqcEndpointsLink(7), '/vulnerabilities/pqc?tab=endpoints&assetId=7');
});

test('a requested page size replaces the default', () => {
  const params = new URLSearchParams(findingQuery({ assetId: 7, size: 1 }));
  assert.deepEqual(params.getAll('size'), ['1']);
});
