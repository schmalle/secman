/**
 * Pure logic of the GitHub "Notifications" tab: the request body, the allowed-domains input, who may send,
 * the status badges and the confirm text. Kept free of React so `node:test` can cover it.
 */

export type NotificationPolicy = 'digest' | 'non-decrease' | 'new-critical';
/** The severities a digest may start at. */
export type NotificationSeverity = 'critical' | 'high' | 'medium';

export const POLICIES: { value: NotificationPolicy; label: string; help: string }[] = [
  { value: 'digest', label: 'Digest', help: 'Open alerts at or above the minimum severity, one mail per repository and owner.' },
  { value: 'non-decrease', label: 'Not decreasing (30 days)', help: 'Owners whose open high and critical alerts did not decrease over 30 days.' },
  { value: 'new-critical', label: 'New critical alerts', help: 'Critical alerts first seen since the previous successful send of this policy.' },
];

export const SEVERITIES: NotificationSeverity[] = ['critical', 'high', 'medium'];

/** Body of `POST /api/github/notifications/{preview,send}`. */
export interface NotificationRequest {
  policy: NotificationPolicy;
  minSeverity?: NotificationSeverity;
  allowedDomains?: string[];
  onlyRepositoryId?: number;
  retryFailed?: boolean;
  force?: boolean;
}

/** One mail line of a result. */
export interface PlannedMail {
  kind: string;
  recipient: string;
  subject: string;
  repositories: string[];
  status: string;
}

/** The result of a preview or a send. */
export interface NotificationResult {
  status: string;
  policy: string;
  dryRun: boolean;
  sendId?: string | null;
  period: string;
  minSeverity: string;
  reposSelected: number;
  ownerMails: number;
  oversightMails: number;
  sent: number;
  failed: number;
  alreadySent: number;
  skippedFailed: number;
  retried: number;
  oversightUndeliverable: boolean;
  oversightRecipients: string[];
  unownedRepos: string[];
  rejectedByDomain: string[];
  exceptedRepos: string[];
  oversight: Record<string, string[]>;
  mails: PlannedMail[];
}

/** One row of the outbox log (`GET /api/github/notifications`). */
export interface NotificationLogEntry {
  id: number;
  policy: string;
  period: string;
  kind: string;
  recipient: string;
  status: string;
  attempts: number;
  repoCount: number;
  detail?: string | null;
  actor?: string | null;
  sendId?: string | null;
  lastAttemptAt?: string | null;
  sentAt?: string | null;
  createdAt: string;
}

/** A page of the outbox log. */
export interface NotificationLogPage {
  content: NotificationLogEntry[];
  totalElements: number;
  page: number;
  size: number;
}

/** The state of the notification form. */
export interface NotificationForm {
  policy: NotificationPolicy;
  minSeverity: NotificationSeverity;
  domains: string;
  repositoryId: string;
  force: boolean;
}

export const DEFAULT_FORM: NotificationForm = { policy: 'digest', minSeverity: 'high', domains: '', repositoryId: '', force: false };

const DOMAIN = /^[a-z0-9-]+(\.[a-z0-9-]+)+$/;

/** Splits a comma, space or newline separated list; a blank input means no restriction (null). */
export function parseDomains(input: string): { domains: string[] | null; invalid: string[] } {
  const parts = input.split(/[\s,;]+/).map((part) => part.trim().toLowerCase()).filter(Boolean);
  if (parts.length === 0) return { domains: null, invalid: [] };
  const invalid = parts.filter((part) => !DOMAIN.test(part));
  return { domains: [...new Set(parts)], invalid };
}

/** Only the owners of ADMIN or SECCHAMPION may send; the preview is open to VULN as well. */
export function canSendNotifications(roles: string[]): boolean {
  return roles.includes('ADMIN') || roles.includes('SECCHAMPION');
}

/** The request for [form]; `error` names the first problem and the request is null then. */
export function buildRequest(form: NotificationForm, retryFailed = false): { request: NotificationRequest | null; error: string | null } {
  const { domains, invalid } = parseDomains(form.domains);
  if (invalid.length > 0) return { request: null, error: `Not a domain: ${invalid.slice(0, 3).join(', ')}` };
  const repositoryId = form.repositoryId.trim();
  if (repositoryId !== '' && !/^[1-9][0-9]{0,17}$/.test(repositoryId)) return { request: null, error: 'Repository id must be a positive number' };
  const request: NotificationRequest = { policy: form.policy };
  if (form.policy === 'digest') request.minSeverity = form.minSeverity;
  if (domains) request.allowedDomains = domains;
  if (repositoryId !== '') request.onlyRepositoryId = Number(repositoryId);
  if (form.policy === 'non-decrease' && form.force) request.force = true;
  if (retryFailed) request.retryFailed = true;
  return { request, error: null };
}

/** Bootstrap badge of a result or log status. */
export function statusBadge(status: string | undefined | null): { label: string; className: string } {
  switch (status) {
    case 'SENT':
    case 'SUCCESS':
      return { label: status === 'SENT' ? 'Sent' : 'Success', className: 'bg-success' };
    case 'DRY_RUN':
    case 'WOULD_SEND':
      return { label: status === 'DRY_RUN' ? 'Preview' : 'Would send', className: 'bg-info text-dark' };
    case 'PARTIAL_FAILURE':
      return { label: 'Partial failure', className: 'bg-warning text-dark' };
    case 'FAILURE':
    case 'FAILED':
      return { label: status === 'FAILED' ? 'Failed' : 'Failure', className: 'bg-danger' };
    case 'ALREADY_SENT':
      return { label: 'Already sent', className: 'bg-secondary' };
    case 'PENDING':
    case 'SKIPPED':
      return { label: status === 'PENDING' ? 'Pending' : 'Skipped', className: 'bg-secondary' };
    default:
      return { label: status ? status : 'Unknown', className: 'bg-light text-dark border' };
  }
}

/** One line for the toast under the buttons. */
export function resultSummary(result: NotificationResult): string {
  if (result.dryRun) {
    return `Preview: ${result.reposSelected} repositories, ${result.ownerMails} owner mails, ${result.oversightMails} oversight mails`;
  }
  const parts = [`${result.sent} sent`];
  if (result.failed) parts.push(`${result.failed} failed`);
  if (result.alreadySent) parts.push(`${result.alreadySent} already sent`);
  if (result.skippedFailed) parts.push(`${result.skippedFailed} skipped`);
  return parts.join(', ');
}

/** The text of the confirm dialog before a send. */
export function confirmMessage(request: NotificationRequest, preview: NotificationResult | null): string {
  const scope = request.allowedDomains ? `only to ${request.allowedDomains.join(', ')}` : 'to every recipient domain';
  if (request.retryFailed) return `Resend the failed ${request.policy} mails of the current period (${scope})?`;
  const counts = preview ? `${preview.ownerMails} owner mails and ${preview.oversightMails} oversight mails` : 'the planned mails';
  return `Send ${request.policy} notifications now: ${counts}, ${scope}? Mails cannot be recalled.`;
}

/** Whether the oversight mail has content that nobody can receive: the send would exit with an error. */
export function oversightWarning(result: NotificationResult): string | null {
  return result.oversightUndeliverable
    ? 'No enabled ADMIN or SECCHAMPION address passes the domain filter; the oversight mail would not be delivered.'
    : null;
}

/** Total lines in the oversight sections, for a badge. */
export function oversightCount(result: NotificationResult): number {
  return Object.values(result.oversight ?? {}).reduce((sum, lines) => sum + lines.length, 0);
}
