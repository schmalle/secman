import { test } from 'node:test';
import assert from 'node:assert/strict';
import { EXAMPLE_ROLES, missingExampleRoles } from './ismsExampleRoles';

test('every example role is meaningful and names no person', () => {
  assert.ok(EXAMPLE_ROLES.length >= 8);
  assert.equal(new Set(EXAMPLE_ROLES.map((r) => r.roleName)).size, EXAMPLE_ROLES.length);
  for (const role of EXAMPLE_ROLES) {
    assert.ok(role.roleName && role.responsibilities.length > 60, role.roleName);
    assert.equal(role.assignee + role.deputy, '', role.roleName);
  }
});

test('only roles that do not exist yet are offered', () => {
  assert.equal(missingExampleRoles([]).length, EXAMPLE_ROLES.length);
  const existing = [{ roleName: `  ${EXAMPLE_ROLES[0].roleName.toUpperCase()} ` }];
  assert.deepEqual(missingExampleRoles(existing), EXAMPLE_ROLES.slice(1));
  assert.deepEqual(missingExampleRoles(EXAMPLE_ROLES), []);
});
