import assert from 'node:assert/strict';
import test from 'node:test';

import { ISMS_NAV, canSeeIsms } from './ismsNav';
import { workspaceForPath } from '../workspaceNav';

test('canSeeIsms follows the backend role list', () => {
  assert.equal(canSeeIsms(['ADMIN']), true);
  assert.equal(canSeeIsms(['USER', 'SECCHAMPION']), true);
  assert.equal(canSeeIsms(['ISMS_MANAGER']), true);
  assert.equal(canSeeIsms(['USER', 'RISK', 'DPMANAGER']), false);
  assert.equal(canSeeIsms([]), false);
  assert.equal(canSeeIsms(null), false);
  assert.equal(canSeeIsms(undefined), false);
});

test('every sidebar entry belongs to the ISMS workspace and is unique', () => {
  const hrefs = ISMS_NAV.flatMap((g) => g.items.map((i) => i.href));
  assert.equal(hrefs.length, 13);
  assert.equal(new Set(hrefs).size, hrefs.length);
  for (const href of hrefs) assert.equal(workspaceForPath(href), 'isms', href);
});
