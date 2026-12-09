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
}

/** Serialize a query, clamping size to 1-100 and dropping unknown statuses. */
export function buildPqcQuery(query: PqcQuery): string {
  const params = new URLSearchParams();
  const page = Number.isFinite(query.page) ? Math.max(0, Math.floor(query.page as number)) : 0;
  const rawSize = Number.isFinite(query.size) ? Math.floor(query.size as number) : PQC_DEFAULT_PAGE_SIZE;
  const size = Math.min(PQC_MAX_PAGE_SIZE, Math.max(1, rawSize));
  params.set('page', String(page));
  params.set('size', String(size));
  if (isPqcStatus(query.status)) params.set('status', query.status);
  const search = (query.search ?? '').trim().slice(0, 200);
  if (search) params.set('search', search);
  return params.toString();
}

/** host:port, with IPv6 literals in brackets. */
export function formatEndpoint(host: string, port: number | null | undefined): string {
  const bracketed = host.includes(':') && !host.startsWith('[') ? `[${host}]` : host;
  return port == null ? bracketed : `${bracketed}:${port}`;
}
