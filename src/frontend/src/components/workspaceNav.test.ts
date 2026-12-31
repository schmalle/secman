import assert from 'node:assert/strict';
import test from 'node:test';

import { ADMIN_NAV } from './adminNav';
import {
  WORKSPACES,
  availableWorkspaces,
  navContextFromUser,
  openFoldKey,
  resolveWorkspace,
  sectionsFor,
  showWorkspaceTabs,
  workspaceForPath,
  workspaceLanding,
  type NavContext,
  type WorkspaceId,
} from './workspaceNav';

// Builds a gate context with only the fields a test cares about.
const ctx = (roles: string[], extra: Partial<NavContext> = {}): NavContext => ({
  ...navContextFromUser({ roles }),
  ...extra,
});

const hrefs = (workspace: WorkspaceId, context: NavContext) =>
  sectionsFor(workspace, context).flatMap((s) => s.items.map((i) => i.href));

const allHrefs = (context: NavContext) =>
  new Set((['compliance', 'vulnerabilities', 'isms', 'administration'] as WorkspaceId[]).flatMap((workspace) => hrefs(workspace, context)));

test('workspaceForPath maps each workspace and leaves shared pages open', () => {
  assert.equal(workspaceForPath('/requirements'), 'compliance');
  assert.equal(workspaceForPath('/requirements/download'), 'compliance');
  assert.equal(workspaceForPath('/releases/42/alignment'), 'compliance');
  assert.equal(workspaceForPath('/riskassessment'), 'compliance');
  assert.equal(workspaceForPath('/admin/requirements'), 'compliance');
  assert.equal(workspaceForPath('/admin/account-onboarding'), 'compliance');
  assert.equal(workspaceForPath('/vulnerabilities/eol/products/x'), 'vulnerabilities');
  assert.equal(workspaceForPath('/security-tickets/7'), 'vulnerabilities');
  assert.equal(workspaceForPath('/admin/aws-account-sharing'), 'vulnerabilities');
  assert.equal(workspaceForPath('/admin/falcon-config'), 'vulnerabilities');
  assert.equal(workspaceForPath('/scans/'), 'vulnerabilities');
  assert.equal(workspaceForPath('/admin'), 'administration');
  assert.equal(workspaceForPath('/admin/user-management'), 'administration');
  for (const shared of ['/', '/profile', '/about', '/workgroups', '/assets', '/assets/5', '/applications',
    '/import', '/export', '/export?type=assets', '/notification-logs', '/notification-preferences']) {
    assert.equal(workspaceForPath(shared), null, shared);
  }
});

test('a prefix match needs a segment boundary', () => {
  // /risks must not claim /risksomething, and /products is not /products-x.
  assert.equal(workspaceForPath('/risksomething'), null);
  assert.equal(workspaceForPath('/adminx'), null);
});

test('resolveWorkspace prefers the URL, then the remembered choice, then the first available', () => {
  const all: WorkspaceId[] = ['compliance', 'vulnerabilities', 'administration'];
  assert.equal(resolveWorkspace('/scans', all, 'compliance'), 'vulnerabilities');
  assert.equal(resolveWorkspace('/assets', all, 'vulnerabilities'), 'vulnerabilities');
  assert.equal(resolveWorkspace('/assets', all, 'bogus'), 'compliance');
  assert.equal(resolveWorkspace('/assets', all, null), 'compliance');
  // A workspace the user cannot use is passed over.
  assert.equal(resolveWorkspace('/admin', ['compliance', 'vulnerabilities'], 'administration'), 'compliance');
});

test('workspace landing pages follow the role', () => {
  assert.equal(workspaceLanding('administration', ctx(['ADMIN'])), '/admin');
  assert.equal(workspaceLanding('vulnerabilities', ctx(['VULN'])), '/assets');
  assert.equal(workspaceLanding('compliance', ctx(['REQ'])), '/requirements');
  assert.equal(workspaceLanding('compliance', ctx(['RISK'])), '/riskassessment');
  assert.equal(workspaceLanding('compliance', ctx(['USER'])), '/riskassessment');
  assert.equal(workspaceLanding('compliance', ctx([])), '/assets');
});

test('tabs are role-aware and the gear is ADMIN only', () => {
  assert.deepEqual(availableWorkspaces(ctx(['ADMIN'])), ['vulnerabilities', 'compliance', 'isms', 'dataprotection', 'administration']);
  for (const role of ['USER', 'VULN', 'REQ', 'RISK', 'SECCHAMPION', 'CYBERDEF']) {
    assert.ok(!availableWorkspaces(ctx([role])).includes('administration'), role);
  }
  // Every signed-in user owns at least Integration Results/Tickets and My assessments.
  assert.deepEqual(availableWorkspaces(ctx(['USER'])), ['vulnerabilities', 'compliance']);
  assert.deepEqual(availableWorkspaces(ctx([])), ['vulnerabilities']);
  assert.equal(showWorkspaceTabs(availableWorkspaces(ctx([]))), false);
  assert.equal(showWorkspaceTabs(availableWorkspaces(ctx(['USER']))), true);
});

test('shared pages alone never make a tab appear', () => {
  // Compliance for a user with no roles would only hold Assets and Import-like links.
  assert.ok(!availableWorkspaces(ctx([])).includes('compliance'));
});

test('role filtering in Compliance', () => {
  assert.deepEqual(hrefs('compliance', ctx(['USER'])), ['/assets', '/applications', '/riskassessment']);
  const req = hrefs('compliance', ctx(['REQ']));
  assert.ok(req.includes('/requirements') && req.includes('/norms') && req.includes('/releases'));
  assert.ok(req.includes('/riskassessment'), 'REQ still sees My assessments');
  assert.ok(!req.includes('/risks') && !req.includes('/admin/requirements'));
  const risk = hrefs('compliance', ctx(['RISK']));
  assert.ok(['/risks', '/reports', '/demands'].every((h) => risk.includes(h)));
  assert.ok(!risk.includes('/public-classification'));
  assert.equal(risk.filter((h) => h === '/riskassessment').length, 1);
  const champion = hrefs('compliance', ctx(['SECCHAMPION']));
  assert.ok(champion.includes('/public-classification'));
  assert.ok(champion.includes('/admin/account-onboarding'));
  assert.ok(champion.includes('/import') && champion.includes('/export'));
  assert.ok(!champion.includes('/admin/requirements'));
  assert.ok(hrefs('compliance', ctx(['ADMIN'])).includes('/admin/requirement-export-templates'));
});

test('role filtering in Vulnerabilities', () => {
  const user = hrefs('vulnerabilities', ctx(['USER']));
  assert.deepEqual(user, ['/assets', '/applications', '/integrations', '/security-tickets']);
  // Ticket creation is the "New ticket" button on /security-tickets, not a sidebar item.
  assert.ok(!hrefs('vulnerabilities', ctx(['CYBERDEF'])).includes('/cyberdef/new'));
  const vuln = hrefs('vulnerabilities', ctx(['VULN'], { workgroupCount: 2, domainCount: 1, accountVulnsAvailable: true }));
  for (const href of ['/analytics', '/products', '/vulnerabilities/pqc', '/github-repos', '/vulnerabilities/domain',
    '/account-vulns', '/wg-vulns', '/vulnerabilities/exceptions', '/admin/aws-account-sharing']) {
    assert.ok(vuln.includes(href), href);
  }
  for (const href of ['/account-finding-age', '/vulnerabilities/system', '/exception-approvals', '/import', '/scans']) {
    assert.ok(!vuln.includes(href), `${href} must not show for VULN`);
  }
  const admin = hrefs('vulnerabilities', ctx(['ADMIN']));
  for (const href of ['/account-finding-age', '/vulnerabilities/system', '/exception-approvals', '/scans',
    '/admin/add-system', '/admin/ec2-compliance', '/export?type=assets']) {
    assert.ok(admin.includes(href), href);
  }
  // Admin sees every account, so the per-user scopes stay hidden.
  assert.ok(!admin.includes('/wg-vulns') && !admin.includes('/account-vulns'));
  const champion = hrefs('vulnerabilities', ctx(['SECCHAMPION']));
  assert.ok(champion.includes('/exception-approvals') && champion.includes('/export?type=assets'));
  assert.ok(champion.includes('/wg-vulns') && champion.includes('/vulnerabilities/domain'));
});

test('self-service AWS sharing is for users with accounts but no vulnerability role', () => {
  assert.ok(hrefs('vulnerabilities', ctx(['USER'], { awsAccountCount: 2 })).includes('/aws-account-sharing'));
  assert.ok(!hrefs('vulnerabilities', ctx(['USER'])).includes('/aws-account-sharing'));
  assert.ok(!hrefs('vulnerabilities', ctx(['VULN'], { awsAccountCount: 2 })).includes('/aws-account-sharing'));
});

test('Administration holds only the global admin items, ADMIN only', () => {
  assert.deepEqual(sectionsFor('administration', ctx(['SECCHAMPION'])), []);
  const labels = sectionsFor('administration', ctx(['ADMIN'])).map((s) => s.label);
  assert.deepEqual(labels, [null, 'Users & Access', 'System Configuration', 'I/O', 'Monitoring']);
  const admin = hrefs('administration', ctx(['ADMIN']));
  for (const href of ['/admin', '/admin/user-management', '/workgroups', '/admin/user-mappings', '/admin/identity-providers',
    '/admin/mcp-api-keys', '/admin/email-config', '/admin/notification-settings', '/admin/chat-config',
    '/admin/github-config', '/admin/translation-config', '/admin/config-bundle',
    '/notification-preferences', '/notification-logs']) {
    assert.ok(admin.includes(href), href);
  }
});

test('no destination of the old sidebar and admin rail was lost for ADMIN', () => {
  const reachable = allHrefs(ctx(['ADMIN']));
  const oldSidebar = [
    '/assets', '/applications', '/integrations', '/security-tickets',
    '/requirements', '/requirements/download', '/norms', '/standards', '/usecases', '/releases',
    '/riskassessment', '/risks', '/reports', '/demands', '/public-classification',
    '/analytics', '/account-finding-age', '/vulnerabilities/system', '/products', '/installed-products',
    '/outdated-assets', '/vulnerabilities/eol', '/vulnerabilities/pqc', '/github-repos',
    '/vulnerabilities/exceptions', '/my-exception-requests', '/exception-approvals',
    '/admin/aws-account-sharing', '/import', '/export', '/export?type=assets',
  ];
  for (const href of [...oldSidebar, ...ADMIN_NAV.flatMap((g) => g.items.map((i) => i.href))]) {
    assert.ok(reachable.has(href), `${href} is no longer reachable for ADMIN`);
  }
});

test('each non-admin-only destination stays reachable for the roles that had it', () => {
  const user = ctx(['USER'], { workgroupCount: 1, domainCount: 1, accountVulnsAvailable: true, awsAccountCount: 1 });
  assert.ok(allHrefs(user).has('/aws-account-sharing'));
  const vuln = ctx(['VULN'], { workgroupCount: 1, domainCount: 1, accountVulnsAvailable: true });
  for (const href of ['/vulnerabilities/domain', '/account-vulns', '/wg-vulns']) assert.ok(allHrefs(vuln).has(href), href);
});

test('an item appears at most once per workspace for every role', () => {
  const roleSets = [['ADMIN'], ['USER'], ['VULN'], ['REQ'], ['RISK'], ['SECCHAMPION'], ['CYBERDEF'], ['ISMS_MANAGER']];
  for (const roles of roleSets) {
    const context = ctx(roles, { awsAccountCount: 1, workgroupCount: 1, domainCount: 1, accountVulnsAvailable: true });
    for (const workspace of Object.keys(WORKSPACES) as WorkspaceId[]) {
      const list = hrefs(workspace, context);
      assert.equal(new Set(list).size, list.length, `${roles} ${workspace} lists a link twice`);
    }
  }
});

test('a fold opens when the current page is inside it', () => {
  const sections = sectionsFor('vulnerabilities', ctx(['ADMIN']));
  assert.equal(openFoldKey(sections, '/admin/falcon-config'), 'vuln-admin');
  assert.equal(openFoldKey(sections, '/scans'), 'vuln-admin');
  assert.equal(openFoldKey(sections, '/analytics'), null);
  assert.equal(openFoldKey(sections, '/assets'), null);
});

test('the ISMS workspace mirrors the backend role list', () => {
  for (const role of ['ADMIN', 'SECCHAMPION', 'ISMS_MANAGER']) {
    assert.ok(availableWorkspaces(ctx([role])).includes('isms'), role);
  }
  for (const role of ['USER', 'VULN', 'REQ', 'REQADMIN', 'RISK', 'CYBERDEF', 'DPMANAGER']) {
    assert.ok(!availableWorkspaces(ctx([role])).includes('isms'), role);
    assert.deepEqual(hrefs('isms', ctx([role])), [], role);
  }
  // An ISMS manager without other roles still gets the tab bar, as their workspaces differ.
  assert.ok(showWorkspaceTabs(availableWorkspaces(ctx(['ISMS_MANAGER']))));
});

test('ISMS paths, landing page and links', () => {
  assert.equal(workspaceForPath('/isms'), 'isms');
  assert.equal(workspaceForPath('/isms/soa'), 'isms');
  assert.equal(workspaceForPath('/ismsx'), null);
  assert.equal(workspaceLanding('isms', ctx(['ISMS_MANAGER'])), '/isms');
  const links = hrefs('isms', ctx(['ISMS_MANAGER']));
  for (const href of ['/isms', '/isms/documents', '/isms/soa', '/isms/management-reviews', '/isms/corrective-actions']) {
    assert.ok(links.includes(href), href);
    assert.equal(workspaceForPath(href), 'isms', href);
  }
});

test('the Data Protection workspace is for ADMIN and DPMANAGER only', () => {
  for (const role of ['ADMIN', 'DPMANAGER']) {
    assert.ok(availableWorkspaces(ctx([role])).includes('dataprotection'), role);
    assert.deepEqual(hrefs('dataprotection', ctx([role])), ['/data-protection'], role);
  }
  for (const role of ['USER', 'VULN', 'RELEASE_MANAGER', 'REQ', 'REQADMIN', 'RISK', 'SECCHAMPION', 'REPORT', 'BETA', 'CYBERDEF', 'ISMS_MANAGER']) {
    assert.ok(!availableWorkspaces(ctx([role])).includes('dataprotection'), role);
    assert.deepEqual(hrefs('dataprotection', ctx([role])), [], role);
  }
  assert.equal(workspaceForPath('/data-protection'), 'dataprotection');
  assert.equal(workspaceLanding('dataprotection', ctx(['DPMANAGER'])), '/data-protection');
});
