/**
 * Pure logic of the admin "GitHub App" connections screen (form <-> payload mapping, instance
 * preview, test-result summary). Kept free of React so `node:test` can cover it.
 */

/** Sentinel the backend returns for a stored secret; sending it back means "keep". */
export const SECRET_MASK = '***HIDDEN***';

export const DEFAULT_API_BASE_URL = 'https://api.github.com';

/** A connection as `GET /api/github-config` returns it; both secrets are masked. */
export interface GithubConnection {
  id: number;
  appId: string;
  privateKeyPem: string;
  installationId?: string | null;
  organization?: string | null;
  apiBaseUrl?: string | null;
  isActive: boolean;
  displayName?: string | null;
  instanceHost: string;
  allowedOrganizations?: string | null;
  ownerDiscoveryEnabled: boolean;
  webhookSecret?: string | null;
  createdAt: string;
  updatedAt: string;
}

/** One installation in a connection test: account, import status and permission gaps. */
export interface InstallationReport {
  installationId: number;
  accountLogin: string;
  accountType: string;
  repositorySelection?: string | null;
  imported: boolean;
  suspended: boolean;
  permissionsGranted: string[];
  permissionsMissing: string[];
  optionalMissing: string[];
}

/** Response of `POST /api/github-config/{id}/test`. */
export interface ConnectionTestResult {
  success: boolean;
  message: string;
  installations?: InstallationReport[];
}

/** Text-field state of the create and edit form; the secrets hold the mask until the admin types a new value. */
export interface ConnectionForm {
  displayName: string;
  appId: string;
  privateKeyPem: string;
  installationId: string;
  organization: string;
  apiBaseUrl: string;
  allowedOrganizations: string;
  ownerDiscoveryEnabled: boolean;
  webhookSecret: string;
}

export const emptyConnectionForm: ConnectionForm = {
  displayName: '',
  appId: '',
  privateKeyPem: '',
  installationId: '',
  organization: '',
  apiBaseUrl: '',
  allowedOrganizations: '',
  ownerDiscoveryEnabled: true,
  webhookSecret: '',
};

/** Edit form of an existing connection; the masked secrets stay masked until the admin types a new value. */
export function formFromConnection(c: GithubConnection): ConnectionForm {
  return {
    displayName: c.displayName ?? '',
    appId: c.appId,
    privateKeyPem: c.privateKeyPem,
    installationId: c.installationId ?? '',
    organization: c.organization ?? '',
    apiBaseUrl: c.apiBaseUrl ?? '',
    allowedOrganizations: c.allowedOrganizations ?? '',
    ownerDiscoveryEnabled: c.ownerDiscoveryEnabled,
    webhookSecret: c.webhookSecret ?? '',
  };
}

/** True when the field holds a value the admin actually entered (not empty, not the mask). */
export function isNewSecret(value: string | null | undefined): boolean {
  return !!value && value.trim() !== '' && value !== SECRET_MASK;
}

const blankToNull = (value: string): string | null => (value.trim() === '' ? null : value.trim());

/** Create request body: blank optional fields become null, an empty webhook secret is left out. */
export function buildCreatePayload(form: ConnectionForm): Record<string, unknown> {
  const payload: Record<string, unknown> = {
    appId: form.appId.trim(),
    privateKeyPem: form.privateKeyPem,
    displayName: blankToNull(form.displayName),
    installationId: blankToNull(form.installationId),
    organization: blankToNull(form.organization),
    apiBaseUrl: blankToNull(form.apiBaseUrl),
    allowedOrganizations: blankToNull(form.allowedOrganizations),
    ownerDiscoveryEnabled: form.ownerDiscoveryEnabled,
  };
  if (isNewSecret(form.webhookSecret)) payload.webhookSecret = form.webhookSecret;
  return payload;
}

/**
 * Update payload: text fields are always sent (a blank clears the pin or filter, as the API defines);
 * the private key and the webhook secret only when the admin entered a new value, so the mask can
 * never overwrite a stored secret.
 */
export function buildUpdatePayload(form: ConnectionForm): Record<string, unknown> {
  const payload: Record<string, unknown> = {
    appId: form.appId.trim(),
    displayName: form.displayName.trim(),
    installationId: form.installationId.trim(),
    organization: form.organization.trim(),
    apiBaseUrl: form.apiBaseUrl.trim(),
    allowedOrganizations: form.allowedOrganizations.trim(),
    ownerDiscoveryEnabled: form.ownerDiscoveryEnabled,
  };
  if (isNewSecret(form.privateKeyPem)) payload.privateKeyPem = form.privateKeyPem;
  if (isNewSecret(form.webhookSecret)) payload.webhookSecret = form.webhookSecret;
  return payload;
}

/**
 * Preview of the instance identity the backend derives from the API base URL:
 * api.github.com -> github.com, api.<tenant>.ghe.com -> <tenant>.ghe.com, any other host unchanged.
 * Returns null for something that is not an https URL.
 */
export function deriveInstanceHost(apiBaseUrl: string): string | null {
  const raw = apiBaseUrl.trim() === '' ? DEFAULT_API_BASE_URL : apiBaseUrl.trim();
  let url: URL;
  try {
    url = new URL(raw);
  } catch {
    return null;
  }
  if (url.protocol !== 'https:') return null;
  const host = url.hostname.toLowerCase();
  let web = host;
  if (host === 'api.github.com') web = 'github.com';
  else if (host.startsWith('api.') && host.endsWith('.ghe.com')) web = host.slice(4);
  return url.port && url.port !== '443' ? `${web}:${url.port}` : web;
}

/** Comma list of organisation logins, trimmed, lower-cased, de-duplicated; invalid entries are returned separately. */
export function parseOrganizations(text: string): { valid: string[]; invalid: string[] } {
  const seen = new Set<string>();
  const valid: string[] = [];
  const invalid: string[] = [];
  for (const part of text.split(',')) {
    const login = part.trim().toLowerCase();
    if (!login || seen.has(login)) continue;
    seen.add(login);
    (/^[a-z0-9][a-z0-9_-]*$/.test(login) ? valid : invalid).push(login);
  }
  return { valid, invalid };
}

const PERMISSION_LABELS: Record<string, string> = {
  metadata: 'Metadata',
  vulnerability_alerts: 'Dependabot alerts',
  contents: 'Contents',
  administration: 'Administration',
  members: 'Members',
};

/** Human label of a GitHub permission name; an entry like `metadata:read` keeps its level. */
export function permissionLabel(entry: string): string {
  const [name, level] = entry.split(':');
  const label = PERMISSION_LABELS[name] ?? name;
  return level ? `${label} (${level})` : label;
}

/** One-line status of an installation for the test result list. */
export function installationStatus(i: InstallationReport): { label: string; className: string } {
  if (i.suspended) return { label: 'suspended', className: 'bg-secondary' };
  if (i.permissionsMissing.length > 0) return { label: 'missing required permissions', className: 'bg-danger' };
  if (!i.imported) return { label: 'not imported (filtered)', className: 'bg-secondary' };
  if (i.optionalMissing.length > 0) return { label: 'ok, optional permissions missing', className: 'bg-warning text-dark' };
  return { label: 'ok', className: 'bg-success' };
}

/** Connection label for lists: the display name, else the App on its instance. */
export function connectionLabel(c: Pick<GithubConnection, 'displayName' | 'appId' | 'instanceHost'>): string {
  return c.displayName?.trim() || `GitHub App ${c.appId} (${c.instanceHost})`;
}
