/**
 * Pure logic of the GitHub "Import runs" tab and the "Import now" button: run shape, status badges,
 * the one-line summary and the polling decision. Kept free of React so `node:test` can cover it.
 */

export type ImportRunStatus = 'RUNNING' | 'SUCCESS' | 'PARTIAL' | 'FAILURE';

/** A run as `GET /api/github/import/runs` returns it. */
export interface GithubImportRun {
  id: number;
  trigger: string;
  actor?: string | null;
  startedAt: string;
  finishedAt?: string | null;
  status: ImportRunStatus | string;
  reposSeen: number;
  reposOk: number;
  reposFailed: number;
  reposRemoved: number;
  alertsOpen: number;
  rateLimited: boolean;
  errors: string[];
}

/** Paged envelope of the run list. */
export interface PagedImportRuns {
  content: GithubImportRun[];
  totalElements: number;
  totalPages: number;
  size: number;
  number: number;
}

/** How often a running import is re-read, and how long the button waits before giving up on it. */
export const POLL_INTERVAL_MS = 4000;
export const MAX_WAIT_MS = 60 * 60 * 1000;

export function isRunning(run: Pick<GithubImportRun, 'status'> | null | undefined): boolean {
  return run?.status === 'RUNNING';
}

/** Presentation of one run status: label and Bootstrap class. */
export function runStatusBadge(status: string | undefined | null): { label: string; className: string } {
  switch (status) {
    case 'RUNNING':
      return { label: 'Running', className: 'bg-primary' };
    case 'SUCCESS':
      return { label: 'Success', className: 'bg-success' };
    case 'PARTIAL':
      return { label: 'Partial', className: 'bg-warning text-dark' };
    case 'FAILURE':
      return { label: 'Failed', className: 'bg-danger' };
    default:
      return { label: 'Unknown', className: 'bg-light text-dark border' };
  }
}

/** True while the page should keep reading the list: any run on it is still running. */
export function hasRunningRun(runs: GithubImportRun[]): boolean {
  return runs.some(isRunning);
}

/** Whole seconds a run took, or null while it runs or when the times do not parse. */
export function runDurationSeconds(run: Pick<GithubImportRun, 'startedAt' | 'finishedAt'>): number | null {
  if (!run.finishedAt) return null;
  const start = Date.parse(run.startedAt);
  const end = Date.parse(run.finishedAt);
  if (Number.isNaN(start) || Number.isNaN(end) || end < start) return null;
  return Math.round((end - start) / 1000);
}

/** "45 s", "3 min 5 s" or "1 h 2 min"; "-" when unknown. */
export function formatDuration(seconds: number | null): string {
  if (seconds === null) return '-';
  if (seconds < 60) return `${seconds} s`;
  const minutes = Math.floor(seconds / 60);
  if (minutes < 60) return seconds % 60 === 0 ? `${minutes} min` : `${minutes} min ${seconds % 60} s`;
  return `${Math.floor(minutes / 60)} h ${minutes % 60} min`;
}

/** The message under the "Import now" button once a run has ended. */
export function importSummary(run: GithubImportRun): string {
  const base = `Import run ${run.id} ${run.status.toLowerCase()}: ${run.reposSeen} repositories, ` +
    `${run.reposFailed} failed, ${run.alertsOpen} open alerts` +
    (run.reposRemoved ? `, ${run.reposRemoved} no longer listed` : '');
  const flags = run.rateLimited ? ' — stopped early at the GitHub API rate limit' : '';
  const errors = run.errors.length > 0 ? ` — ${run.errors.length} errors (see Import runs)` : '';
  return base + flags + errors;
}

/** Whether the button should stop waiting for a run, after [elapsedMs] of polling. */
export function shouldStopPolling(run: GithubImportRun | null, elapsedMs: number): boolean {
  return !isRunning(run) || elapsedMs >= MAX_WAIT_MS;
}

/** Error list of a run for display: control characters flattened, at most [limit] shown plus a remainder. */
export function visibleErrors(run: Pick<GithubImportRun, 'errors'>, limit = 50): { shown: string[]; hidden: number } {
  const clean = run.errors.map((line) => line.replace(/[\r\n\t]+/g, ' '));
  return { shown: clean.slice(0, limit), hidden: Math.max(0, clean.length - limit) };
}

/** Collaborators of [pollRun], injectable so the loop is testable without timers. */
export interface PollDeps {
  fetchRun: () => Promise<GithubImportRun>;
  sleep: (ms: number) => Promise<void>;
  now: () => number;
  /** Return false to stop polling (the page was left); the result is then null. */
  active: () => boolean;
}

/**
 * Reads a run until it ends or [MAX_WAIT_MS] pass; null when the page was left meanwhile.
 * The reads are sequential on purpose: each one decides whether another is needed.
 */
export async function pollRun(deps: PollDeps): Promise<GithubImportRun | null> {
  const startedAt = deps.now();
  while (deps.active()) {
    const run = await deps.fetchRun();
    if (shouldStopPolling(run, deps.now() - startedAt)) return run;
    await deps.sleep(POLL_INTERVAL_MS);
  }
  return null;
}
