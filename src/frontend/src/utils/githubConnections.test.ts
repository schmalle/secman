import assert from 'node:assert/strict';
import test from 'node:test';
import {
  SECRET_MASK,
  buildCreatePayload,
  buildUpdatePayload,
  connectionLabel,
  deriveInstanceHost,
  emptyConnectionForm,
  formFromConnection,
  installationStatus,
  isNewSecret,
  parseOrganizations,
  permissionLabel,
  type GithubConnection,
  type InstallationReport,
} from './githubConnections.ts';

const connection: GithubConnection = {
  id: 3,
  appId: '12345',
  privateKeyPem: SECRET_MASK,
  installationId: null,
  organization: 'acme',
  apiBaseUrl: 'https://ghe.corp.example/api/v3',
  isActive: true,
  displayName: 'Corp GHES',
  instanceHost: 'ghe.corp.example',
  allowedOrganizations: 'acme,tools',
  ownerDiscoveryEnabled: true,
  webhookSecret: SECRET_MASK,
  createdAt: '2026-01-01T00:00:00',
  updatedAt: '2026-01-01T00:00:00',
};

test('the edit form keeps both secrets masked', () => {
  const form = formFromConnection(connection);
  assert.equal(form.privateKeyPem, SECRET_MASK);
  assert.equal(form.webhookSecret, SECRET_MASK);
  assert.equal(form.allowedOrganizations, 'acme,tools');
});

test('an update never sends a masked or empty secret', () => {
  const payload = buildUpdatePayload(formFromConnection(connection));
  assert.equal('privateKeyPem' in payload, false);
  assert.equal('webhookSecret' in payload, false);
  assert.equal(payload.displayName, 'Corp GHES');
  const empty = buildUpdatePayload({ ...formFromConnection(connection), privateKeyPem: '  ', webhookSecret: '' });
  assert.equal('privateKeyPem' in empty, false);
  assert.equal('webhookSecret' in empty, false);
});

test('an update sends a secret only when a new one was typed', () => {
  const payload = buildUpdatePayload({
    ...formFromConnection(connection),
    privateKeyPem: '-----BEGIN PRIVATE KEY-----\nfake\n-----END PRIVATE KEY-----',
    webhookSecret: 'whsec-fake',
  });
  assert.match(String(payload.privateKeyPem), /BEGIN PRIVATE KEY/);
  assert.equal(payload.webhookSecret, 'whsec-fake');
});

test('an update sends blanks so pins and filters can be cleared', () => {
  const payload = buildUpdatePayload({ ...formFromConnection(connection), organization: '', allowedOrganizations: '' });
  assert.equal(payload.organization, '');
  assert.equal(payload.allowedOrganizations, '');
});

test('a create payload nulls blank optional fields and omits an empty webhook secret', () => {
  const payload = buildCreatePayload({ ...emptyConnectionForm, appId: ' 99 ', privateKeyPem: 'pem' });
  assert.equal(payload.appId, '99');
  assert.equal(payload.apiBaseUrl, null);
  assert.equal(payload.displayName, null);
  assert.equal('webhookSecret' in payload, false);
  assert.equal(payload.ownerDiscoveryEnabled, true);
});

test('isNewSecret rejects blank and the mask', () => {
  assert.equal(isNewSecret(undefined), false);
  assert.equal(isNewSecret(''), false);
  assert.equal(isNewSecret(SECRET_MASK), false);
  assert.equal(isNewSecret('value'), true);
});

test('instance host derivation matches the backend rule', () => {
  assert.equal(deriveInstanceHost(''), 'github.com');
  assert.equal(deriveInstanceHost('https://api.github.com'), 'github.com');
  assert.equal(deriveInstanceHost('https://api.corp.ghe.com'), 'corp.ghe.com');
  assert.equal(deriveInstanceHost('https://ghe.corp.example/api/v3'), 'ghe.corp.example');
  assert.equal(deriveInstanceHost('https://ghe.corp.example:8443/api/v3'), 'ghe.corp.example:8443');
  assert.equal(deriveInstanceHost('https://ghe.corp.example:443/api/v3'), 'ghe.corp.example');
  assert.equal(deriveInstanceHost('http://ghe.corp.example/api/v3'), null);
  assert.equal(deriveInstanceHost('not a url'), null);
});

test('organisation lists are normalised and invalid logins reported', () => {
  assert.deepEqual(parseOrganizations(' Acme, tools ,acme,,bad/name'), { valid: ['acme', 'tools'], invalid: ['bad/name'] });
  assert.deepEqual(parseOrganizations(''), { valid: [], invalid: [] });
});

test('permission names are shown with their GitHub labels', () => {
  assert.equal(permissionLabel('vulnerability_alerts'), 'Dependabot alerts');
  assert.equal(permissionLabel('metadata:read'), 'Metadata (read)');
  assert.equal(permissionLabel('unknown_permission'), 'unknown_permission');
});

test('installation status ranks suspended, missing required, filtered, optional-missing, ok', () => {
  const base: InstallationReport = {
    installationId: 1, accountLogin: 'acme', accountType: 'Organization', imported: true, suspended: false,
    permissionsGranted: [], permissionsMissing: [], optionalMissing: [],
  };
  assert.equal(installationStatus({ ...base, suspended: true }).label, 'suspended');
  assert.equal(installationStatus({ ...base, permissionsMissing: ['metadata'] }).label, 'missing required permissions');
  assert.equal(installationStatus({ ...base, imported: false }).label, 'not imported (filtered)');
  assert.equal(installationStatus({ ...base, optionalMissing: ['contents'] }).className, 'bg-warning text-dark');
  assert.equal(installationStatus(base).label, 'ok');
});

test('connection label falls back to app id and instance', () => {
  assert.equal(connectionLabel(connection), 'Corp GHES');
  assert.equal(connectionLabel({ ...connection, displayName: ' ' }), 'GitHub App 12345 (ghe.corp.example)');
});
