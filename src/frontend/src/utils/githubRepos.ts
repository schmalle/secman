/** Pure helpers of the GitHub repositories view: server filters, status badges, severity totals. */

export type AlertsStatus = 'OK' | 'DISABLED' | 'FORBIDDEN' | 'ERROR' | 'UNKNOWN';

export const ALERTS_STATUSES: AlertsStatus[] = ['OK', 'DISABLED', 'FORBIDDEN', 'ERROR', 'UNKNOWN'];

export const MIN_SEVERITIES = ['critical', 'high', 'medium', 'low'] as const;
/** Severity words the `minSeverity` filter accepts. */
export type MinSeverity = (typeof MIN_SEVERITIES)[number];

/** Filter state of the repository list; empty strings mean "any". */
export interface RepoFilters {
  /** GitHub instance web host; empty = all. */
  instance: string;
  /** Alerts status; empty = all. */
  status: string;
  unowned: boolean;
  /** Empty = no severity filter. */
  minSeverity: string;
  search: string;
}

export const emptyRepoFilters: RepoFilters = { instance: '', status: '', unowned: false, minSeverity: '', search: '' };

/** Query string of `GET /api/github/repositories`; empty filters are left out. */
export function buildRepoQuery(page: number, size: number, filters: RepoFilters): string {
  const params = new URLSearchParams({ page: String(page), size: String(size) });
  if (filters.search.trim()) params.set('q', filters.search.trim());
  if (filters.instance.trim()) params.set('instance', filters.instance.trim());
  if (ALERTS_STATUSES.includes(filters.status as AlertsStatus)) params.set('status', filters.status);
  if (filters.unowned) params.set('unowned', 'true');
  if ((MIN_SEVERITIES as readonly string[]).includes(filters.minSeverity)) params.set('minSeverity', filters.minSeverity);
  return params.toString();
}

export function hasActiveFilters(filters: RepoFilters): boolean {
  return !!(filters.instance || filters.status || filters.unowned || filters.minSeverity || filters.search.trim());
}

/** Presentation of one alerts status: label, CSS class and tooltip. */
export interface StatusBadge {
  label: string;
  className: string;
  title: string;
}

/** Badge for the alerts status column; a stored error text becomes the tooltip. */
export function statusBadge(status: string | undefined | null, lastError?: string | null): StatusBadge {
  switch (status) {
    case 'OK':
      return { label: 'OK', className: 'bg-success', title: 'Alerts read successfully' };
    case 'DISABLED':
      return { label: 'Disabled', className: 'bg-secondary', title: 'Dependabot alerts are switched off for this repository' };
    case 'FORBIDDEN':
      return {
        label: 'No access',
        className: 'bg-danger',
        title: lastError || 'The GitHub App lacks the Dependabot alerts permission for this repository',
      };
    case 'ERROR':
      return { label: 'Error', className: 'bg-danger', title: lastError || 'The last read failed' };
    default:
      return { label: 'Unknown', className: 'bg-light text-dark border', title: 'Not read yet' };
  }
}

/** Counts shown are only trustworthy for OK; any other status means "as of the last OK read". */
export function countsAreCurrent(status: string | undefined | null): boolean {
  return status === 'OK';
}

/** The per-severity counts a repository row carries; medium and low are absent in older payloads. */
export interface SeverityCounts {
  criticalCount: number;
  highCount: number;
  mediumCount?: number;
  lowCount?: number;
}

export function totalOpenAlerts(c: SeverityCounts): number {
  return c.criticalCount + c.highCount + (c.mediumCount ?? 0) + (c.lowCount ?? 0);
}

/** Distinct instances of a result page, sorted, for the instance filter's options. */
export function instanceOptions(repos: { githubInstance?: string }[], current: string): string[] {
  const set = new Set<string>(repos.map((r) => r.githubInstance).filter((v): v is string => !!v));
  if (current) set.add(current);
  return [...set].sort();
}
