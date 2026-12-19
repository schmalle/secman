import React, { useEffect, useRef, useState } from 'react';
import { formatServerDate } from '../utils/dateUtils';
import { getGithubImportRuns } from '../services/githubReposService';
import {
  POLL_INTERVAL_MS,
  formatDuration,
  hasRunningRun,
  runDurationSeconds,
  runStatusBadge,
  visibleErrors,
  type GithubImportRun,
} from '../utils/githubImportRuns';
import { useClientHasVulnAccess } from '../utils/useClientAuth';

const PAGE_SIZE = 20;

/** One history row plus, when expanded, the run's error list. */
const ImportRunRow: React.FC<{ run: GithubImportRun; expanded: boolean; onToggle: () => void }> = ({ run, expanded, onToggle }) => {
  const badge = runStatusBadge(run.status);
  const { shown, hidden } = visibleErrors(run);
  return (
    <>
      <tr>
        <td>#{run.id}</td>
        <td>
          <span className={`badge ${badge.className}`}>{badge.label}</span>
          {run.rateLimited && <span className="badge bg-warning text-dark ms-1" title="Stopped early at the GitHub API rate limit">rate limited</span>}
        </td>
        <td title={run.actor ?? ''}>{run.trigger}{run.actor ? ` (${run.actor})` : ''}</td>
        <td>{formatServerDate(run.startedAt)}</td>
        <td>{formatDuration(runDurationSeconds(run))}</td>
        <td className="text-end">{run.reposSeen}</td>
        <td className="text-end">{run.reposFailed}</td>
        <td className="text-end">{run.reposRemoved}</td>
        <td className="text-end">{run.alertsOpen}</td>
        <td>
          {run.errors.length > 0 ? (
            <button className="btn btn-link btn-sm p-0" onClick={onToggle}>
              {run.errors.length} {expanded ? '(hide)' : '(show)'}
            </button>
          ) : (
            <span className="text-muted">0</span>
          )}
        </td>
      </tr>
      {expanded && (
        <tr>
          <td colSpan={10} className="bg-light">
            <ul className="mb-0 small">
              {shown.map((line, index) => <li key={index}>{line}</li>)}
            </ul>
            {hidden > 0 && <div className="small text-muted">... {hidden} more, see the CLI: github-import-runs --id {run.id} --verbose</div>}
          </td>
        </tr>
      )}
    </>
  );
};

/**
 * Vulnerability Management → GitHub → "Import runs" tab: the history of the scheduled, UI, CLI and MCP
 * imports with status, trigger, counts and an expandable error list. A running import refreshes the
 * list every few seconds. Read access mirrors `GET /api/github/import/runs` (ADMIN, VULN, SECCHAMPION).
 */
const GithubImportRuns: React.FC = () => {
  const hasAccess = useClientHasVulnAccess();
  const [runs, setRuns] = useState<GithubImportRun[]>([]);
  const [page, setPage] = useState(0);
  const [totalPages, setTotalPages] = useState(0);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [expanded, setExpanded] = useState<number | null>(null);
  const mounted = useRef(true);

  const load = (target: number) => {
    getGithubImportRuns(target, PAGE_SIZE)
      .then((data) => {
        if (!mounted.current) return;
        setRuns(data.content);
        setTotalPages(data.totalPages);
        setError(null);
      })
      .catch((err) => mounted.current && setError(err instanceof Error ? err.message : 'Failed to load import runs'))
      .finally(() => mounted.current && setLoading(false));
  };

  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

  useEffect(() => {
    if (hasAccess) load(page);
  }, [hasAccess, page]);

  const running = hasRunningRun(runs);
  useEffect(() => {
    if (!hasAccess || !running) return;
    const timer = setInterval(() => load(page), POLL_INTERVAL_MS);
    return () => clearInterval(timer);
  }, [hasAccess, running, page]);

  if (!hasAccess) {
    return <div className="alert alert-warning m-3">You need the ADMIN, VULN or SECCHAMPION role to see import runs.</div>;
  }

  return (
    <div className="container-fluid pb-4">
      <p className="text-muted">
        Every import is recorded here, whether the scheduler, a user in the UI, the CLI or an MCP client started it.
        A <strong>Partial</strong> run read some repositories and hit errors or the GitHub API rate limit.
      </p>
      {error && <div className="alert alert-danger">{error}</div>}
      {loading ? (
        <div className="text-center py-4"><span className="spinner-border spinner-border-sm me-2"></span>Loading...</div>
      ) : (
        <div className="table-responsive">
          <table className="table table-sm table-hover align-middle">
            <thead>
              <tr>
                <th>Run</th>
                <th>Status</th>
                <th>Trigger</th>
                <th>Started</th>
                <th>Duration</th>
                <th className="text-end">Repos</th>
                <th className="text-end">Failed</th>
                <th className="text-end">Removed</th>
                <th className="text-end">Open alerts</th>
                <th>Errors</th>
              </tr>
            </thead>
            <tbody>
              {runs.length === 0 && (
                <tr><td colSpan={10} className="text-center text-muted py-3">No import has run yet.</td></tr>
              )}
              {runs.map((run) => (
                <ImportRunRow
                  key={run.id}
                  run={run}
                  expanded={expanded === run.id}
                  onToggle={() => setExpanded(expanded === run.id ? null : run.id)}
                />
              ))}
            </tbody>
          </table>
        </div>
      )}
      {totalPages > 1 && (
        <div className="d-flex justify-content-between align-items-center">
          <button className="btn btn-outline-secondary btn-sm" disabled={page === 0} onClick={() => setPage(page - 1)}>Newer</button>
          <span className="text-muted small">Page {page + 1} of {totalPages}</span>
          <button className="btn btn-outline-secondary btn-sm" disabled={page + 1 >= totalPages} onClick={() => setPage(page + 1)}>Older</button>
        </div>
      )}
    </div>
  );
};

export default GithubImportRuns;
