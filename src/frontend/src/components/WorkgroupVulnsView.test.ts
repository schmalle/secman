import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

test('workgroup vulnerability totals use scoped findings without displaying global import counts', () => {
  const view = readFileSync(new URL('./WorkgroupVulnsView.tsx', import.meta.url), 'utf8');

  assert.match(view, /\{summary\.totalVulnerabilities\}/);
  assert.doesNotMatch(view, /summary\.lastImport|vulnerabilitiesImported/);
});
