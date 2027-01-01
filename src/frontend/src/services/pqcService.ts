import { authenticatedGet, authenticatedPost } from '../utils/auth';
import { downloadResponse } from '../utils/download';
import {
  buildPqcAssetQuery,
  buildPqcExportPath,
  buildPqcQuery,
  type PqcAssetQuery,
  type PqcQuery,
} from '../utils/pqcReadiness';
import {
  buildPqcTrendQuery,
  toTrendRows,
  type PqcTrendPoint,
  type PqcTrendRow,
  type PqcTrendWeeks,
} from '../utils/pqcTrend';

/** Aggregate counts from GET /api/pqc/summary. */
export interface PqcSummary {
  total: number;
  byStatus: Record<string, number>;
  quantumVulnerableCertificates: number;
  lastObservedAt: string | null;
  assetsByVerdict?: Record<string, number>;
}

/** One asset row from GET /api/pqc/assets. */
export interface PqcAsset {
  assetId: number;
  assetName: string;
  owner: string | null;
  cloudAccountId: string | null;
  verdict: string;
  endpointCount: number;
  affectedEndpointCount: number;
  lastObservedAt: string | null;
  current: boolean;
}

/** One page of assets. */
export interface PqcAssetPage {
  content: PqcAsset[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

/** Result of POST /api/pqc/notifications/send, preview or real. */
export interface PqcSendResult {
  status: 'SUCCESS' | 'PARTIAL';
  dryRun: boolean;
  assetsConsidered: number;
  recipientsResolved: number;
  emailsSent: number;
  emailsFailed: number;
  unmappedAssets: string[];
  recipients: { email: string; assetCount: number; sent: boolean; failureReason?: string | null }[];
}

/** One probed TLS endpoint from GET /api/pqc/observations. */
export interface PqcObservation {
  id: number;
  assetId: number;
  assetName: string;
  host: string;
  port: number;
  status: string;
  ip: string | null;
  tls13: boolean | null;
  pqGroup: string | null;
  preferredGroup: string | null;
  draftKyber: boolean | null;
  reason: string | null;
  certificateKey: string | null;
  certificateSignature: string | null;
  certificateQuantumVulnerable: boolean | null;
  firstSeenAt: string | null;
  observedAt: string | null;
}

/** One page of observations. */
export interface PqcPage {
  content: PqcObservation[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

/** Carries the HTTP status so callers can tell 403 from other failures. */
export class PqcRequestError extends Error {
  readonly status: number;
  /** Keeps the message generic; the status is exposed separately. */
  constructor(status: number) {
    super(`Could not load PQC readiness (${status}).`);
    this.status = status;
  }
}

/** GET a JSON body, throwing PqcRequestError on any non-2xx status. */
async function getJson<T>(path: string): Promise<T> {
  const response = await authenticatedGet(path);
  if (!response.ok) throw new PqcRequestError(response.status);
  return response.json();
}

export function getPqcSummary(): Promise<PqcSummary> {
  return getJson<PqcSummary>('/api/pqc/summary');
}

/** Fetch one filtered page; the query builder clamps size and drops unknown statuses. */
export async function getPqcObservations(query: PqcQuery): Promise<PqcPage> {
  const page = await getJson<PqcPage>(`/api/pqc/observations?${buildPqcQuery(query)}`);
  return { ...page, content: page.content ?? [] };
}

/** Weekly verdict counts, oldest first. */
export async function getPqcTrend(weeks: PqcTrendWeeks, assetId: number | null): Promise<PqcTrendRow[]> {
  const trend = await getJson<{ weeks?: PqcTrendPoint[] }>(`/api/pqc/trend?${buildPqcTrendQuery(weeks, assetId)}`);
  return toTrendRows(trend.weeks);
}

/** Fetch one page; an empty list may be missing from the JSON. */
export async function getPqcAssets(query: PqcAssetQuery): Promise<PqcAssetPage> {
  const page = await getJson<PqcAssetPage>(`/api/pqc/assets?${buildPqcAssetQuery(query)}`);
  return { ...page, content: page.content ?? [] };
}

/** Checks the status first so that an error body is never saved as a workbook. */
export async function exportPqcAssets(query: PqcAssetQuery): Promise<void> {
  const response = await authenticatedGet(buildPqcExportPath(query));
  if (!response.ok) throw new PqcRequestError(response.status);
  await downloadResponse(response, 'pqc-assets.xlsx');
}

/** dryRun only previews; empty lists may be missing from the JSON, so they are defaulted. */
export async function sendPqcNotifications(dryRun: boolean): Promise<PqcSendResult> {
  const response = await authenticatedPost('/api/pqc/notifications/send', { dryRun });
  if (!response.ok) throw new PqcRequestError(response.status);
  const result: PqcSendResult = await response.json();
  return { ...result, recipients: result.recipients ?? [], unmappedAssets: result.unmappedAssets ?? [] };
}
