/**
 * Pure logic of the Dependabot collector view (GitHub page, "Collectors" tab, ADMIN): the response shape of
 * `GET /api/integrations/v1/dependabot-collectors` and the one-line summaries. Free of React so `node:test`
 * covers it. The collectors themselves are registered as scanners of kind DEPENDABOT_COLLECTOR on the
 * Integrations page; this view is read-only.
 */

/** One registered collector as the endpoint returns it; no secret, no evidence. */
export interface GithubCollector {
  scannerId: number;
  name: string;
  githubInstance?: string | null;
  enabled: boolean;
  serviceUserId: number;
  lastSubmissionAt?: string | null;
  lastCollectedAt?: string | null;
  lastRunId?: number | null;
  lastRunStatus?: string | null;
  lastRunRepositories: number;
  repositories: number;
}

/** Presentation of a collector run status: label and Bootstrap class; "no run yet" is its own state. */
export function collectorStatusBadge(status: string | null | undefined): { label: string; className: string } {
  switch (status) {
    case 'SUCCESS':
      return { label: 'Success', className: 'bg-success' };
    case 'PARTIAL':
      return { label: 'Partial', className: 'bg-warning text-dark' };
    case 'FAILURE':
      return { label: 'Failure', className: 'bg-danger' };
    case undefined:
    case null:
      return { label: 'No submission yet', className: 'bg-secondary' };
    default:
      return { label: status, className: 'bg-secondary' };
  }
}

/** "3 active repositories, last run 120 reported" or the empty-state sentence. */
export function collectorSummary(collector: GithubCollector): string {
  if (!collector.lastRunId) return `${collector.repositories} active repositories, nothing submitted yet`;
  return `${collector.repositories} active repositories, last run reported ${collector.lastRunRepositories}`;
}

/** The empty-state hint: how a collector gets registered. */
export const NO_COLLECTORS_HINT =
  'No collector is registered. Register a scanner of kind "Dependabot collector" on the Integrations page, bound to one GitHub instance and assigned to a service user.';
