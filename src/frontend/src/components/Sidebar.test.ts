import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

import { WORKSPACES } from './workspaceNav';

// The sidebar renders from workspaceNav.ts, so link assertions read the model.
const modelItems = () => Object.values(WORKSPACES).flatMap((sections) => sections.flatMap((s) => s.items));
const sectionOf = (key: string, workspace: keyof typeof WORKSPACES) =>
  WORKSPACES[workspace].find((s) => s.key === key);

test('sidebar labels the products link as vulnerable products', () => {
  const item = modelItems().find((i) => i.href === '/products');
  assert.equal(item?.label, 'Vulnerable products');
});

test('sidebar links the requirement download page below requirements overview', () => {
  const hrefs = sectionOf('requirements', 'compliance')!.items.map((i) => i.href);
  assert.ok(hrefs.indexOf('/requirements/download') === hrefs.indexOf('/requirements') + 1);
});

test('account onboarding sits in the Compliance administration fold, not as a hand-written link', () => {
  const source = readFileSync(new URL('./Sidebar.tsx', import.meta.url), 'utf8');
  const fold = sectionOf('compliance-admin', 'compliance')!;
  assert.equal(fold.fold, true);
  assert.ok(fold.items.some((i) => i.href === '/admin/account-onboarding'));
  assert.doesNotMatch(source, /href="\/admin\/account-onboarding"/);
});

test('vulnerability management is grouped into Analyze / Inventory / Workflow', () => {
  // Order matters: the groups read analyze-then-inventory-then-workflow, which is
  // the sequence someone works in, not alphabetical.
  const keys = WORKSPACES.vulnerabilities.map((s) => s.key);
  assert.ok(keys.indexOf('analyze') < keys.indexOf('inventory'));
  assert.ok(keys.indexOf('inventory') < keys.indexOf('workflow'));
  assert.equal(sectionOf('analyze', 'vulnerabilities')!.items[0].href, '/analytics');
});

test('grouping the vulnerability rail dropped no destination', () => {
  const hrefs = new Set(modelItems().map((i) => i.href));
  for (const href of [
    '/analytics', '/vulnerabilities/system', '/vulnerabilities/domain', '/account-vulns', '/wg-vulns',
    '/products', '/installed-products', '/outdated-assets', '/vulnerabilities/eol', '/vulnerabilities/pqc', '/aws-public-ips',
    '/github-repos', '/account-finding-age', '/vulnerabilities/exceptions', '/my-exception-requests',
    '/exception-approvals', '/admin/aws-account-sharing', '/aws-account-sharing',
  ]) {
    assert.ok(hrefs.has(href), `${href} disappeared from the sidebar`);
  }
});

test('the standalone analysis routes survive the consolidation', () => {
  // /analytics is an additional entry point, not a replacement: the three routes
  // it hosts stay reachable so existing bookmarks and the E2E page sweep still work.
  const source = readFileSync(new URL('./AnalyticsTabs.tsx', import.meta.url), 'utf8');

  for (const href of ['/vulnerabilities/current', '/vulnerability-statistics', '/vulnerability-heatmap']) {
    assert.ok(source.includes(href), `${href} is no longer linked from the analytics page`);
  }
});

test('the admin workspace filters and folds rather than unrolling every entry', () => {
  // The markup must stay driven by the list: a hand-written <a> list here can
  // neither be filtered nor folded, which is the whole point.
  const source = readFileSync(new URL('./Sidebar.tsx', import.meta.url), 'utf8');

  assert.match(source, /from '\.\/adminNav'/);
  assert.match(source, /filterAdminNav\(sections, adminQuery\)/);
  assert.match(source, /visibleAdminGroups\.map/);
  assert.match(source, /aria-label="Filter admin menu"/);
  // One group open at a time: toggling sets the key, it does not add to a set.
  assert.match(source, /setOpenAdminGroup\(\s*openAdminGroup === group\.key \? null : group\.key,?\s*\)/);
});

test('internet-facing addresses are gated to ADMIN, VULN and SECCHAMPION', () => {
  const item = modelItems().find((i) => i.href === '/aws-public-ips')!;
  const gate = (roles: string[]) =>
    item.visible!({ roles, workgroupCount: 0, accountVulnsAvailable: false, awsAccountCount: 0, domainCount: 0 });
  for (const role of ['ADMIN', 'VULN', 'SECCHAMPION']) assert.equal(gate([role]), true, role);
  for (const role of ['USER', 'REQ', 'RISK', 'CYBERDEF']) assert.equal(gate([role]), false, role);
});

test('PQC readiness is gated to ADMIN, VULN and SECCHAMPION', () => {
  const pqc = modelItems().find((i) => i.href === '/vulnerabilities/pqc')!;
  const gate = (roles: string[]) =>
    pqc.visible!({ roles, workgroupCount: 0, accountVulnsAvailable: false, awsAccountCount: 0, domainCount: 0 });
  for (const role of ['ADMIN', 'VULN', 'SECCHAMPION']) assert.equal(gate([role]), true, role);
  for (const role of ['USER', 'REQ', 'RISK', 'CYBERDEF']) assert.equal(gate([role]), false, role);
});

test('the sidebar shares the pending-exception count with the header without a second connection', () => {
  const sidebar = readFileSync(new URL('./Sidebar.tsx', import.meta.url), 'utf8');
  const header = readFileSync(new URL('./Header.tsx', import.meta.url), 'utf8');
  assert.match(sidebar, /secman:pending-exceptions/);
  assert.match(header, /secman:pending-exceptions/);
  assert.doesNotMatch(header, /connectToBadgeUpdates|EventSource/);
});
