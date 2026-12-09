import assert from 'node:assert/strict';
import test from 'node:test';

import { REGISTERS, SCOPE_TABS, SECTIONS, countFindings, groupByArea, moveId, orderSlug, suggestionBody, suggestionTitle } from './ismsScopeConfig.ts';

test('every scope field explains itself', () => {
  for (const register of Object.values(REGISTERS)) {
    assert.ok(register.help.length > 20, register.slug);
    for (const field of register.fields) {
      assert.ok(field.help.trim().length > 10, `${register.slug}.${field.key} needs help text`);
      assert.ok(field.label.trim().length > 0, `${register.slug}.${field.key} needs a label`);
    }
  }
  for (const section of Object.values(SECTIONS)) assert.ok(section.help.length > 10, section.key);
});

test('select fields carry options and blank rows cover every field', () => {
  for (const register of Object.values(REGISTERS)) {
    for (const field of register.fields) {
      if (field.kind === 'select') assert.ok(field.options && field.options.length > 1, `${register.slug}.${field.key}`);
      assert.ok(field.key in register.blank, `${register.slug}.${field.key} missing from the blank row`);
    }
    assert.equal(register.slug in REGISTERS, true);
  }
});

test('the tabs follow the document and are unique', () => {
  assert.deepEqual(SCOPE_TABS.map((t) => t.label).slice(0, 5), ['Cover', 'Purpose', 'References', 'Context', 'Scope']);
  assert.equal(SCOPE_TABS.length, 14);
  assert.equal(new Set(SCOPE_TABS.map((t) => t.id)).size, SCOPE_TABS.length);
});

test('moveId swaps neighbours and ignores moves past the ends', () => {
  assert.deepEqual(moveId([1, 2, 3], 2, -1), [2, 1, 3]);
  assert.deepEqual(moveId([1, 2, 3], 2, 1), [1, 3, 2]);
  assert.deepEqual(moveId([1, 2, 3], 1, -1), [1, 2, 3]);
  assert.deepEqual(moveId([1, 2, 3], 3, 1), [1, 2, 3]);
  assert.deepEqual(moveId([1, 2, 3], 99, 1), [1, 2, 3]);
});

test('only registers with a stored order offer moving', () => {
  assert.equal(orderSlug('processes'), 'processes');
  assert.equal(orderSlug('revisions'), null);
});

test('groupByArea keeps the first appearance of each area', () => {
  const groups = groupByArea([{ area: 'Ops' }, { area: 'Dev' }, { area: 'Ops' }]);
  assert.deepEqual(groups.map((g) => [g.area, g.rows.length]), [['Ops', 2], ['Dev', 1]]);
});

test('findings are counted by severity', () => {
  assert.deepEqual(countFindings([{ severity: 'BLOCKER' }, { severity: 'WARNING' }, { severity: 'WARNING' }]), { blockers: 1, warnings: 2 });
  assert.deepEqual(countFindings([]), { blockers: 0, warnings: 0 });
});

test('accepted suggestions become register bodies and obligations stay to be confirmed', () => {
  assert.deepEqual(suggestionBody('processes', { area: 'IT', name: 'Hosting', purpose: null, owner: null, reason: 'x' }), { area: 'IT', name: 'Hosting', purpose: '', owner: '', inScope: true });
  assert.deepEqual(suggestionBody('exclusions', { item: 'Cafeteria', justification: 'Not ours', controlIds: [3], controlRefs: ['A.7.4'] }), { item: 'Cafeteria', justification: 'Not ours', controlIds: [3] });
  const obligation = suggestionBody('compliance', { name: 'Example Act', kind: 'LEGAL', note: null });
  assert.equal(obligation.applicability, 'TO_CONFIRM');
  assert.equal(suggestionTitle('exclusions', { item: 'Cafeteria', justification: 'x', controlIds: [], controlRefs: [] }), 'Cafeteria');
  assert.equal(suggestionTitle('processes', { area: 'IT', name: 'Hosting', purpose: null, owner: null, reason: null }), 'Hosting');
});
