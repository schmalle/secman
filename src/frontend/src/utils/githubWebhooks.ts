/**
 * Pure logic of the GitHub webhook views (Webhook deliveries tab, connection card): response shapes,
 * the URL an admin pastes into the GitHub App, status badges and the one-line summaries. Kept free of
 * React so `node:test` can cover it.
 */

export type DeliveryStatus = 'QUEUED' | 'PROCESSING' | 'DONE' | 'IGNORED' | 'FAILED';

/** A delivery as `GET /api/github/webhooks/deliveries` returns it: routing facts only, never a payload. */
export interface GithubWebhookDelivery {
  rowId: number;
  deliveryId: string;
  connectionId: number;
  event: string;
  action?: string | null;
  receivedAt: string;
  status: DeliveryStatus | string;
  routing: string;
  repoGithubId?: number | null;
  installationId?: number | null;
  processedAt?: string | null;
  detail?: string | null;
}

/** Paged envelope of the delivery list. */
export interface PagedWebhookDeliveries {
  content: GithubWebhookDelivery[];
  totalElements: number;
  totalPages: number;
  size: number;
  number: number;
}

/** Webhook state of one connection; the secret itself is never sent, only whether one is set. */
export interface GithubWebhookConnectionStatus {
  connectionId: number;
  displayName: string;
  enabled: boolean;
  endpointPath: string;
  secretConfigured: boolean;
  lastDeliveryAt?: string | null;
  lastDeliveryStatus?: string | null;
}

/** Response of `GET /api/github/webhooks/status`. */
export interface GithubWebhookStatusReport {
  webhooksEnabled: boolean;
  maxBodyBytes: number;
  queued: number;
  connections: GithubWebhookConnectionStatus[];
}

/** The full URL to paste into the GitHub App's "Webhook URL" field; the path is the server's, the origin the browser's. */
export function webhookUrl(origin: string, endpointPath: string): string {
  return `${origin.replace(/\/+$/, '')}${endpointPath.startsWith('/') ? '' : '/'}${endpointPath}`;
}

/** Presentation of one delivery status: label and Bootstrap class. */
export function deliveryStatusBadge(status: string | undefined | null): { label: string; className: string } {
  switch (status) {
    case 'QUEUED':
      return { label: 'Queued', className: 'bg-secondary' };
    case 'PROCESSING':
      return { label: 'Processing', className: 'bg-primary' };
    case 'DONE':
      return { label: 'Done', className: 'bg-success' };
    case 'IGNORED':
      return { label: 'Ignored', className: 'bg-light text-dark border' };
    case 'FAILED':
      return { label: 'Failed', className: 'bg-danger' };
    default:
      return { label: 'Unknown', className: 'bg-light text-dark border' };
  }
}

/** "dependabot_alert / created", or just the event when GitHub sent no action. */
export function eventLabel(delivery: Pick<GithubWebhookDelivery, 'event' | 'action'>): string {
  return delivery.action ? `${delivery.event} / ${delivery.action}` : delivery.event;
}

/** The "secret configured" indicator of a connection: label, Bootstrap class and what to do about it. */
export function secretIndicator(connection: Pick<GithubWebhookConnectionStatus, 'secretConfigured'>): {
  label: string;
  className: string;
  hint: string;
} {
  return connection.secretConfigured
    ? { label: 'Secret configured', className: 'bg-success', hint: 'Deliveries can be verified.' }
    : { label: 'No secret', className: 'bg-warning text-dark', hint: 'Set a webhook secret on the connection; without one every delivery is refused.' };
}

/** One line for the head of the tab: whether the endpoint answers and how many deliveries wait. */
export function endpointSummary(report: Pick<GithubWebhookStatusReport, 'webhooksEnabled' | 'queued'>): string {
  if (!report.webhooksEnabled) {
    return 'Webhooks are switched off on the server (SECMAN_GITHUB_WEBHOOKS_ENABLED); the endpoint answers 404.';
  }
  return report.queued === 0 ? 'Webhooks are on, nothing is waiting.' : `Webhooks are on, ${report.queued} deliveries are waiting for the worker.`;
}

/** The last delivery of a connection for a table cell; "never" when none arrived. */
export function lastDeliverySummary(connection: Pick<GithubWebhookConnectionStatus, 'lastDeliveryAt' | 'lastDeliveryStatus'>): string {
  if (!connection.lastDeliveryAt) return 'never';
  return `${connection.lastDeliveryAt} (${(connection.lastDeliveryStatus ?? 'unknown').toLowerCase()})`;
}

/** A detail from the server for display: control characters flattened, bounded. */
export function visibleDetail(detail: string | null | undefined, limit = 120): string {
  const clean = (detail ?? '').replace(/[\r\n\t]+/g, ' ').trim();
  return clean.length > limit ? `${clean.slice(0, limit)}...` : clean;
}
