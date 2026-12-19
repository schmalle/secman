import { authenticatedGet, authenticatedPost, authenticatedPut, authenticatedDelete } from '../utils/auth';
import { buildRepoQuery, emptyRepoFilters, type RepoFilters } from '../utils/githubRepos';
import type { GithubImportRun, PagedImportRuns } from '../utils/githubImportRuns';
import type { GithubCollector } from '../utils/githubCollectors';
import type { GithubWebhookStatusReport, PagedWebhookDeliveries } from '../utils/githubWebhooks';
import type { NotificationLogPage, NotificationRequest, NotificationResult } from '../utils/githubNotifications';
import {
  identityLinksQuery,
  type GithubIdentityLink,
  type GithubRepoContact,
  type GithubSuggestion,
  type IdentityImportResult,
  type OwnerDiscoveryResult,
  type PagedIdentityLinks,
  type RecipientDetail,
} from '../utils/githubOwners';

/**
 * Active alert exception attached to a repository row
 * (GET /api/github/repositories).
 */
export interface GithubRepoActiveException {
  id: number;
  reason: string;
  expirationDate?: string | null;
  createdBy: string;
  createdAt: string;
}

/**
 * A GitHub repository as returned by GET /api/github/repositories.
 * Shape mirrors the backend GithubRepositoryDto.
 */
export interface GithubRepo {
  id: number;
  githubRepoId: number;
  githubInstance: string;
  name: string;
  owner: string;
  fullName: string;
  htmlUrl?: string | null;
  /** The manual override; the effective recipients are in [recipients]. */
  ownerEmail?: string | null;
  recipients?: RecipientDetail[];
  unowned?: boolean;
  ownerPropertyInvalid?: boolean;
  bestSuggestion?: GithubSuggestion | null;
  criticalCount: number;
  highCount: number;
  mediumCount: number;
  lowCount: number;
  /** OK, DISABLED, FORBIDDEN, ERROR or UNKNOWN; counts are current only for OK. */
  alertsStatus: string;
  lastAlertsOkAt?: string | null;
  lastImportError?: string | null;
  lastImportAt?: string | null;
  lastHighCriticalFindingAt?: string | null;
  lastSeenAt?: string | null;
  removedAt?: string | null;
  archived: boolean;
  visibility?: string | null;
  githubConnectionId?: number | null;
  activeException?: GithubRepoActiveException | null;
}

/** A repo alert exception row (GET /api/github/repo-alert-exceptions). */
export interface GithubRepoAlertException {
  id: number;
  githubRepositoryId: number;
  reason: string;
  expirationDate?: string | null;
  createdBy: string;
  createdAt: string;
}

/** Paged envelope shared with OutdatedAssetController-style endpoints. */
export interface PagedGithubRepos {
  content: GithubRepo[];
  totalElements: number;
  totalPages: number;
  size: number;
  number: number;
}

export interface GithubRepoTotals {
  criticalTotal: number;
  highTotal: number;
  totalCount: number;
}

export async function getGithubRepositories(
  page: number,
  size: number,
  filters: RepoFilters | string = emptyRepoFilters
): Promise<PagedGithubRepos> {
  // A plain string is the legacy "search" argument.
  const effective: RepoFilters = typeof filters === 'string' ? { ...emptyRepoFilters, search: filters } : filters;
  const response = await authenticatedGet(`/api/github/repositories?${buildRepoQuery(page, size, effective)}`);
  if (!response.ok) {
    throw new Error(`Failed to fetch GitHub repositories: ${response.status}`);
  }
  return response.json();
}

export async function getGithubRepositoriesSummary(): Promise<GithubRepoTotals> {
  const response = await authenticatedGet('/api/github/repositories/summary');
  if (!response.ok) {
    throw new Error(`Failed to fetch GitHub repository totals: ${response.status}`);
  }
  return response.json();
}

export async function updateOwnerEmail(id: number, ownerEmail: string | null): Promise<void> {
  const response = await authenticatedPut(`/api/github/repositories/${id}/owner-email`, { ownerEmail });
  if (!response.ok) {
    const body = await response.json().catch(() => null);
    throw new Error(body?.error || `Failed to update owner email: ${response.status}`);
  }
}

/** The import lease is held: [runningRunId] is the run to follow instead. */
export class GithubImportBusyError extends Error {
  constructor(public readonly runningRunId: number | null) {
    super(runningRunId ? `An import is already running (run ${runningRunId})` : 'An import is already running');
  }
}

/** Starts the import in the background (POST /api/github/import/jobs) and returns the run id. */
export async function startGithubImportJob(): Promise<number> {
  const response = await authenticatedPost('/api/github/import/jobs', {});
  if (response.status === 409) {
    const body = await response.json().catch(() => null);
    throw new GithubImportBusyError(typeof body?.runningRunId === 'number' ? body.runningRunId : null);
  }
  if (!response.ok) {
    const body = await response.json().catch(() => null);
    throw new Error(body?.error || `Import failed: ${response.status}`);
  }
  return (await response.json()).runId;
}

/** One run, for polling after an import was started. */
export async function getGithubImportRun(id: number): Promise<GithubImportRun> {
  const response = await authenticatedGet(`/api/github/import/runs/${id}`);
  if (!response.ok) {
    throw new Error(`Failed to fetch import run ${id}: ${response.status}`);
  }
  return response.json();
}

/** One page of the import history, newest first. */
export async function getGithubImportRuns(page: number, size: number): Promise<PagedImportRuns> {
  const response = await authenticatedGet(`/api/github/import/runs?page=${page}&size=${size}`);
  if (!response.ok) {
    throw new Error(`Failed to fetch import runs: ${response.status}`);
  }
  return response.json();
}

/** One page of received webhook deliveries, newest first (ADMIN). */
export async function getGithubWebhookDeliveries(page: number, size: number): Promise<PagedWebhookDeliveries> {
  const response = await authenticatedGet(`/api/github/webhooks/deliveries?page=${page}&size=${size}`);
  if (!response.ok) {
    throw new Error(`Failed to fetch webhook deliveries: ${response.status}`);
  }
  return response.json();
}

/** Webhook switch, queue length and per-connection endpoint and secret state (ADMIN); never a secret. */
export async function getGithubWebhookStatus(): Promise<GithubWebhookStatusReport> {
  const response = await authenticatedGet('/api/github/webhooks/status');
  if (!response.ok) {
    throw new Error(`Failed to fetch the webhook status: ${response.status}`);
  }
  return response.json();
}

/** Registered Dependabot edge collectors with their last submission (ADMIN). */
export async function getGithubCollectors(): Promise<GithubCollector[]> {
  const response = await authenticatedGet('/api/integrations/v1/dependabot-collectors');
  if (!response.ok) {
    throw new Error(`Failed to fetch collectors: ${response.status}`);
  }
  return response.json();
}

export async function createRepoAlertException(request: {
  githubRepositoryId: number;
  reason: string;
  expirationDate?: string | null;
}): Promise<GithubRepoAlertException> {
  const response = await authenticatedPost('/api/github/repo-alert-exceptions', request);
  if (!response.ok) {
    const body = await response.json().catch(() => null);
    throw new Error(body?.error || `Failed to create exception: ${response.status}`);
  }
  return response.json();
}

export async function deleteRepoAlertException(id: number): Promise<void> {
  const response = await authenticatedDelete(`/api/github/repo-alert-exceptions/${id}`);
  if (!response.ok && response.status !== 204) {
    throw new Error(`Failed to delete exception: ${response.status}`);
  }
}

/** A repo's Dependabot alert row (GET /api/github/repositories/{id}/alerts). */
export interface GithubRepoAlert {
  id: number;
  alertNumber: number;
  packageName: string;
  ecosystem: string;
  manifestPath?: string | null;
  severity: string;
  ghsaId?: string | null;
  cveId?: string | null;
  summary?: string | null;
  vulnerableVersionRange?: string | null;
  firstPatchedVersion?: string | null;
  htmlUrl?: string | null;
  alertUpdatedAt?: string | null;
}

export async function getGithubRepoAlerts(repositoryId: number): Promise<GithubRepoAlert[]> {
  const response = await authenticatedGet(`/api/github/repositories/${repositoryId}/alerts`);
  if (!response.ok) {
    throw new Error(`Failed to fetch repository alerts: ${response.status}`);
  }
  return response.json();
}

/** Owner -> default email mapping row (GET /api/github/owner-email-mappings). */
export interface GithubOwnerEmailMapping {
  id: number;
  owner: string;
  email: string;
  repoCount: number;
  createdBy: string;
  createdAt: string;
  updatedAt: string;
}

export interface GithubOwnerEmailMappingCsvResult {
  imported: number;
  skipped: number;
  errors: { line: number; reason: string; value?: string | null }[];
}

export async function getOwnerEmailMappings(): Promise<GithubOwnerEmailMapping[]> {
  const response = await authenticatedGet('/api/github/owner-email-mappings');
  if (!response.ok) {
    throw new Error(`Failed to fetch GitHub owner email mappings: ${response.status}`);
  }
  return response.json();
}

export async function createOwnerEmailMapping(owner: string, email: string): Promise<GithubOwnerEmailMapping> {
  const response = await authenticatedPost('/api/github/owner-email-mappings', { owner, email });
  if (!response.ok) {
    const body = await response.json().catch(() => null);
    throw new Error(body?.error || `Failed to create mapping: ${response.status}`);
  }
  return response.json();
}

export async function updateOwnerEmailMapping(id: number, email: string): Promise<GithubOwnerEmailMapping> {
  const response = await authenticatedPut(`/api/github/owner-email-mappings/${id}`, { email });
  if (!response.ok) {
    const body = await response.json().catch(() => null);
    throw new Error(body?.error || `Failed to update mapping: ${response.status}`);
  }
  return response.json();
}

export async function deleteOwnerEmailMapping(id: number): Promise<void> {
  const response = await authenticatedDelete(`/api/github/owner-email-mappings/${id}`);
  if (!response.ok && response.status !== 204) {
    throw new Error(`Failed to delete mapping: ${response.status}`);
  }
}

export async function uploadOwnerEmailMappingsCsv(file: File): Promise<GithubOwnerEmailMappingCsvResult> {
  if (!file.name.toLowerCase().endsWith('.csv')) {
    throw new Error('File must be a CSV file (.csv extension)');
  }
  if (file.size > 10 * 1024 * 1024) {
    throw new Error('File size must not exceed 10 MB');
  }
  if (file.size === 0) {
    throw new Error('File is empty');
  }

  const formData = new FormData();
  formData.append('csvFile', file);

  const response = await authenticatedPost('/api/github/owner-email-mappings/upload-csv', formData);
  if (!response.ok) {
    const body = await response.json().catch(() => ({ error: 'Upload failed' }));
    throw new Error(body?.error || `Upload failed with status ${response.status}`);
  }
  return response.json();
}

/** The candidate owners of a repository, best first. */
export async function getGithubRepoContacts(repositoryId: number): Promise<GithubRepoContact[]> {
  const response = await authenticatedGet(`/api/github/repositories/${repositoryId}/contacts`);
  if (!response.ok) {
    throw new Error(`Failed to fetch the repository contacts: ${response.status}`);
  }
  return response.json();
}

/** Confirms or rejects one candidate; the answer is the updated contact. */
export async function decideGithubRepoContact(repositoryId: number, contactId: number, decision: 'confirm' | 'reject'): Promise<GithubRepoContact> {
  const response = await authenticatedPost(`/api/github/repositories/${repositoryId}/contacts/${contactId}/${decision}`, {});
  if (!response.ok) {
    const body = await response.json().catch(() => null);
    throw new Error(body?.error || `Failed to ${decision} the contact: ${response.status}`);
  }
  return response.json();
}

/** Runs the owner discovery for a bounded batch of due repositories (POST /api/github/owner-discovery/jobs). */
export async function runOwnerDiscovery(options: { dryRun: boolean; repositoryIds?: number[]; limit?: number }): Promise<OwnerDiscoveryResult> {
  const response = await authenticatedPost('/api/github/owner-discovery/jobs', options);
  if (!response.ok) {
    const body = await response.json().catch(() => null);
    throw new Error(body?.error || `Owner discovery failed: ${response.status}`);
  }
  return response.json();
}

/** One page of identity links, optionally filtered by login or e-mail text (ADMIN). */
export async function getGithubIdentityLinks(page: number, size: number, search: string): Promise<PagedIdentityLinks> {
  const response = await authenticatedGet(`/api/github/identity-links?${identityLinksQuery(page, size, search)}`);
  if (!response.ok) {
    throw new Error(`Failed to fetch identity links: ${response.status}`);
  }
  return response.json();
}

/** Creates or updates the manual link of a login; the server validates host, login and domain. */
export async function createGithubIdentityLink(link: { instance: string; login: string; email: string }): Promise<GithubIdentityLink> {
  const response = await authenticatedPost('/api/github/identity-links', link);
  if (!response.ok) {
    const body = await response.json().catch(() => null);
    throw new Error(body?.error || `Failed to save the identity link: ${response.status}`);
  }
  return response.json();
}

/** Removes one identity link by its id. */
export async function deleteGithubIdentityLink(linkId: number): Promise<void> {
  const response = await authenticatedDelete(`/api/github/identity-links/${linkId}`);
  if (!response.ok && response.status !== 204) {
    throw new Error(`Failed to delete the identity link: ${response.status}`);
  }
}

/** Uploads a CSV with the columns instance,login,email (at most 5000 rows, 2 MB). */
export async function uploadGithubIdentityLinksCsv(file: File): Promise<IdentityImportResult> {
  if (!file.name.toLowerCase().endsWith('.csv')) {
    throw new Error('File must be a CSV file (.csv extension)');
  }
  if (file.size === 0) {
    throw new Error('File is empty');
  }
  if (file.size > 2 * 1024 * 1024) {
    throw new Error('File size must not exceed 2 MB');
  }
  const formData = new FormData();
  formData.append('csvFile', file);
  const response = await authenticatedPost('/api/github/identity-links/upload-csv', formData);
  if (!response.ok) {
    const body = await response.json().catch(() => ({ error: 'Upload failed' }));
    throw new Error(body?.error || `Upload failed with status ${response.status}`);
  }
  return response.json();
}

/** Sort rank for severity (higher = more severe), case-insensitive. */
export function severityRank(severity: string): number {
  switch (severity?.toLowerCase()) {
    case 'critical': return 4;
    case 'high': return 3;
    case 'medium': return 2;
    case 'low': return 1;
    default: return 0;
  }
}

/** Bootstrap badge background class for a severity value. */
export function severityBadgeClass(severity: string): string {
  switch (severity?.toLowerCase()) {
    case 'critical': return 'bg-danger';
    case 'high': return 'bg-warning text-dark';
    case 'medium': return 'bg-info text-dark';
    case 'low': return 'bg-secondary';
    default: return 'bg-light text-dark';
  }
}

/** The exact plan of a send (POST /api/github/notifications/preview); nothing is written. */
export async function previewGithubNotifications(request: NotificationRequest): Promise<NotificationResult> {
  const response = await authenticatedPost('/api/github/notifications/preview', request);
  if (!response.ok) {
    const body = await response.json().catch(() => null);
    throw new Error(body?.error || `Preview failed: ${response.status}`);
  }
  return response.json();
}

/** Mails the owners and the oversight recipients (POST /api/github/notifications/send; ADMIN, SECCHAMPION). */
export async function sendGithubNotifications(request: NotificationRequest): Promise<NotificationResult> {
  const response = await authenticatedPost('/api/github/notifications/send', request);
  if (!response.ok) {
    const body = await response.json().catch(() => null);
    throw new Error(body?.error || `Send failed: ${response.status}`);
  }
  return response.json();
}

/** One page of the outbox log, newest first. */
export async function getGithubNotifications(page: number, size: number, policy = '', status = ''): Promise<NotificationLogPage> {
  const query = new URLSearchParams({ page: String(page), size: String(size) });
  if (policy) query.set('policy', policy);
  if (status) query.set('status', status);
  const response = await authenticatedGet(`/api/github/notifications?${query.toString()}`);
  if (!response.ok) {
    throw new Error(`Failed to fetch the notification log: ${response.status}`);
  }
  return response.json();
}
