export interface FindingFilters {
  source?: string;
  includeHistorical?: boolean;
  scannerId?: number;
  subjectId?: number;
  githubRepositoryId?: number;
  owner?: string;
  severity?: string;
  state?: string;
  search?: string;
  assetId?: number;
  ruleId?: string;
  cwe?: string;
  owasp?: string;
  validation?: string;
  suppressed?: boolean;
  /** Page size; 25 when omitted. */
  size?: number;
}

export function findingQuery(filters: FindingFilters, page = 0): string {
  const params = new URLSearchParams({ page: String(page), size: '25' });
  for (const [key, value] of Object.entries(filters)) {
    if (value !== undefined && value !== '') params.set(key, String(value));
  }
  return params.toString();
}

export function safeEvidenceUrl(value?: string | null): string | null {
  if (!value) return null;
  try {
    const url = new URL(value);
    return ['https:', 'http:'].includes(url.protocol) && !url.username && !url.password ? url.href : null;
  } catch {
    return null;
  }
}

export function coverageLabel(subject: { lastStatus?: string | null; stale: boolean }): string {
  if (!subject.lastStatus) return 'Not scanned';
  if (subject.lastStatus === 'FAILED') return 'Failed';
  if (subject.stale) return 'Stale';
  if (subject.lastStatus === 'PARTIAL') return 'Partial';
  if (subject.lastStatus === 'SKIPPED') return 'Skipped';
  return 'Current';
}

export const SCAN_STATES = ['NEVER', 'OK', 'FAILING', 'OVERDUE', 'SKIPPED'] as const;
export type ScanState = (typeof SCAN_STATES)[number];
export const VALIDATION_STATES = ['DETERMINISTIC', 'CONFIRMED', 'CANDIDATE', 'UNCERTAIN', 'NEEDS_REVIEW'] as const;

const SCAN_STATE_LABELS: Record<string, { label: string; badge: string }> = {
  NEVER: { label: 'Never scanned', badge: 'text-bg-secondary' },
  OK: { label: 'Up to date', badge: 'text-bg-success' },
  FAILING: { label: 'Failing', badge: 'text-bg-danger' },
  OVERDUE: { label: 'Overdue', badge: 'text-bg-warning' },
  SKIPPED: { label: 'Skipped on purpose', badge: 'text-bg-light border' },
};

export function scanStateLabel(state: string): { label: string; badge: string } {
  return SCAN_STATE_LABELS[state] ?? { label: state, badge: 'text-bg-secondary' };
}

/** "NEEDS_REVIEW" becomes "Needs review". */
export function enumLabel(value: string): string {
  const words = value.replaceAll('_', ' ').toLowerCase();
  return words.charAt(0).toUpperCase() + words.slice(1);
}

/** The CWE filter as the server accepts it, '' to clear it, or null while the text is incomplete. */
export function normalizeCwe(input: string): string | null {
  const value = input.trim().toUpperCase();
  if (!value) return '';
  const match = /^(?:CWE-)?(\d{1,6})$/.exec(value);
  return match ? `CWE-${match[1]}` : null;
}

/** The personal-data category filter as the server accepts it, '' to clear it, or null when invalid. */
export function normalizeCategory(input: string): string | null {
  const value = input.trim().toLowerCase();
  return !value || /^[a-z][a-z-]{0,49}$/.test(value) ? value : null;
}

/** The link is built from the validated number only, never from the submitted text. */
export function cweUrl(value?: string | null): string | null {
  const match = /^CWE-(\d{1,6})$/.exec(value ?? '');
  return match ? `https://cwe.mitre.org/data/definitions/${Number(match[1])}.html` : null;
}

export const severityClass = (severity: string): string => {
  if (severity === 'CRITICAL' || severity === 'HIGH') return 'bg-danger';
  return severity === 'MEDIUM' ? 'bg-warning text-dark' : 'bg-secondary';
};
