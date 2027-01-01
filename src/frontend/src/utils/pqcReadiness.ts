/** Server-side status values, as defined by the PQC read API. */
export type PqcStatus = 'NO_TLS13' | 'CLASSICAL_ONLY' | 'INCONCLUSIVE' | 'PQ_SUPPORTED' | 'PQ_PREFERRED';

interface StatusInfo {
  label: string;
  badgeClass: string;
  rank: number;
  description: string;
}

// Rank follows the backend sort: most severe first.
export const PQC_STATUS: Record<PqcStatus, StatusInfo> = {
  NO_TLS13: {
    label: 'No TLS 1.3',
    badgeClass: 'bg-danger',
    rank: 0,
    description: 'TLS 1.3 not offered, so no standard PQ key exchange is possible.',
  },
  CLASSICAL_ONLY: {
    label: 'Classical only',
    badgeClass: 'bg-warning text-dark',
    rank: 1,
    description: 'TLS 1.3 without hybrid ML-KEM ("harvest now, decrypt later" exposure).',
  },
  INCONCLUSIVE: {
    label: 'Inconclusive',
    badgeClass: 'bg-secondary',
    rank: 2,
    description: 'Probe could not decide; never treated as proof either way.',
  },
  PQ_SUPPORTED: {
    label: 'PQ supported',
    badgeClass: 'bg-info text-dark',
    rank: 3,
    description: 'Server accepts hybrid ML-KEM when it is the only offer but prefers classical.',
  },
  PQ_PREFERRED: {
    label: 'PQ preferred',
    badgeClass: 'bg-success',
    rank: 4,
    description: 'Server selects a hybrid ML-KEM group even when classical groups are offered.',
  },
};

export const PQC_STATUSES = (Object.keys(PQC_STATUS) as PqcStatus[]).sort(
  (a, b) => PQC_STATUS[a].rank - PQC_STATUS[b].rank,
);

export const PQC_MAX_PAGE_SIZE = 100;
export const PQC_DEFAULT_PAGE_SIZE = 50;

export function isPqcStatus(value: unknown): value is PqcStatus {
  return typeof value === 'string' && Object.prototype.hasOwnProperty.call(PQC_STATUS, value);
}

export function statusLabel(status: string): string {
  return isPqcStatus(status) ? PQC_STATUS[status].label : status;
}

export function statusBadgeClass(status: string): string {
  return isPqcStatus(status) ? PQC_STATUS[status].badgeClass : 'bg-secondary';
}

/** Filters accepted by GET /api/pqc/observations. */
export interface PqcQuery {
  page?: number;
  size?: number;
  status?: string;
  search?: string;
  assetId?: number | null;
}

/** Page and size, clamped to what the API accepts. */
function pageParams(query: { page?: number; size?: number }): URLSearchParams {
  const params = new URLSearchParams();
  const page = Number.isFinite(query.page) ? Math.max(0, Math.floor(query.page as number)) : 0;
  const rawSize = Number.isFinite(query.size) ? Math.floor(query.size as number) : PQC_DEFAULT_PAGE_SIZE;
  const size = Math.min(PQC_MAX_PAGE_SIZE, Math.max(1, rawSize));
  params.set('page', String(page));
  params.set('size', String(size));
  return params;
}

/** Trimmed and capped at the 200 characters the API accepts. */
function addSearch(params: URLSearchParams, value: string | undefined): void {
  const search = (value ?? '').trim().slice(0, 200);
  if (search) params.set('search', search);
}

/** Serialize a query, clamping size to 1-100 and dropping unknown statuses. */
export function buildPqcQuery(query: PqcQuery): string {
  const params = pageParams(query);
  if (isPqcStatus(query.status)) params.set('status', query.status);
  addSearch(params, query.search);
  if (query.assetId != null) params.set('assetId', String(query.assetId));
  return params.toString();
}

/** host:port, with IPv6 literals in brackets. */
export function formatEndpoint(host: string, port: number | null | undefined): string {
  const bracketed = host.includes(':') && !host.startsWith('[') ? `[${host}]` : host;
  return port == null ? bracketed : `${bracketed}:${port}`;
}

/** Per-asset verdicts, in the order the API sorts them. */
export type PqcVerdict = 'NOT_READY' | 'PARTIAL' | 'UNKNOWN' | 'READY';

export const PQC_VERDICT: Record<PqcVerdict, { label: string; badgeClass: string }> = {
  NOT_READY: { label: 'Not ready', badgeClass: 'bg-danger' },
  PARTIAL: { label: 'Partly ready', badgeClass: 'bg-warning text-dark' },
  UNKNOWN: { label: 'Unknown', badgeClass: 'bg-secondary' },
  READY: { label: 'Ready', badgeClass: 'bg-success' },
};

/** Tile order: best to worst, then undecided. */
export const PQC_VERDICTS: PqcVerdict[] = ['READY', 'PARTIAL', 'NOT_READY', 'UNKNOWN'];

export function isPqcVerdict(value: unknown): value is PqcVerdict {
  return typeof value === 'string' && Object.prototype.hasOwnProperty.call(PQC_VERDICT, value);
}

export function verdictLabel(verdict: string): string {
  return isPqcVerdict(verdict) ? PQC_VERDICT[verdict].label : verdict;
}

export function verdictBadgeClass(verdict: string): string {
  return isPqcVerdict(verdict) ? PQC_VERDICT[verdict].badgeClass : 'bg-secondary';
}

/** Filters shared by the asset list and its Excel export. */
export interface PqcAssetQuery {
  page?: number;
  size?: number;
  verdict?: string;
  search?: string;
}

/** Unknown verdicts are dropped rather than sent to the API. */
function addAssetFilters(params: URLSearchParams, query: PqcAssetQuery): string {
  if (isPqcVerdict(query.verdict)) params.set('verdict', query.verdict);
  addSearch(params, query.search);
  return params.toString();
}

export function buildPqcAssetQuery(query: PqcAssetQuery): string {
  return addAssetFilters(pageParams(query), query);
}

/** The export covers all pages, so it carries the filters only. */
export function buildPqcExportPath(query: PqcAssetQuery): string {
  const params = addAssetFilters(new URLSearchParams(), query);
  return params ? `/api/pqc/assets/export?${params}` : '/api/pqc/assets/export';
}

/** CLI-IMPORT is the placeholder of an import that named no owner. */
export function ownerLabel(owner: string | null | undefined): string {
  return !owner || owner === 'CLI-IMPORT' ? 'No owner set' : owner;
}

/** A failed real send may still have mailed someone, so it must not suggest a blind retry. */
export function notifyErrorMessage(status: number | undefined, sending: boolean): string {
  if (status === 409) return 'A notification run is already in progress. Try again in a few minutes.';
  if (status === 403) return 'Only administrators can notify owners.';
  return sending
    ? 'The result of the send is unknown. Check the notification logs before trying again.'
    : 'Could not prepare the preview. Please try again.';
}
