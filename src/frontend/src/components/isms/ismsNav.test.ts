import assert from 'node:assert/strict';
import test from 'node:test';

import { ISMS_NAV, activeIsmsHref, canSeeIsms, isIsmsPath } from './ismsNav';

test('isIsmsPath matches the workspace only', () => {
  assert.equal(isIsmsPath('/isms'), true);
  assert.equal(isIsmsPath('/isms/'), true);
  assert.equal(isIsmsPath('/isms/soa'), true);
  assert.equal(isIsmsPath('/ismsfoo'), false);
  assert.equal(isIsmsPath('/'), false);
  assert.equal(isIsmsPath('/assets'), false);
});

test('canSeeIsms follows the backend role list', () => {
  assert.equal(canSeeIsms(['ADMIN']), true);
  assert.equal(canSeeIsms(['USER', 'SECCHAMPION']), true);
  assert.equal(canSeeIsms(['ISMS_MANAGER']), true);
  assert.equal(canSeeIsms(['USER', 'RISK', 'DPMANAGER']), false);
  assert.equal(canSeeIsms([]), false);
  assert.equal(canSeeIsms(null), false);
  assert.equal(canSeeIsms(undefined), false);
});

test('activeIsmsHref picks the entry for the current page', () => {
  assert.equal(activeIsmsHref('/isms'), '/isms');
  assert.equal(activeIsmsHref('/isms/'), '/isms');
  assert.equal(activeIsmsHref('/isms/soa'), '/isms/soa');
  assert.equal(activeIsmsHref('/isms/audits/3'), '/isms/audits');
  assert.equal(activeIsmsHref('/isms/ai'), '/isms/ai');
  assert.equal(activeIsmsHref('/isms/auditor-export'), '/isms/auditor-export');
  assert.equal(activeIsmsHref('/assets'), null);
  assert.equal(activeIsmsHref('/isms/unknown'), null);
});

test('every sidebar entry lives under /isms and is unique', () => {
  const hrefs = ISMS_NAV.flatMap((g) => g.items.map((i) => i.href));
  assert.equal(hrefs.length, 13);
  assert.equal(new Set(hrefs).size, hrefs.length);
  for (const href of hrefs) assert.ok(isIsmsPath(href));
});
