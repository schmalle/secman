import { authenticatedGet } from '../utils/auth';
import { buildPqcQuery, type PqcQuery } from '../utils/pqcReadiness';

/** Aggregate counts from GET /api/pqc/summary. */
export interface PqcSummary {
  total: number;
  byStatus: Record<string, number>;
  quantumVulnerableCertificates: number;
  lastObservedAt: string | null;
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
