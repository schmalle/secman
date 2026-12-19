import React, { useEffect, useRef, useState } from 'react';
import { formatServerDate } from '../utils/dateUtils';
import { getGithubCollectors } from '../services/githubReposService';
import { collectorStatusBadge, collectorSummary, NO_COLLECTORS_HINT, type GithubCollector } from '../utils/githubCollectors';
import { useClientHasRole } from '../utils/useClientAuth';

/** One collector as a table row: bound instance, last submission and run status. */
const CollectorRow: React.FC<{ collector: GithubCollector }> = ({ collector: c }) => {
  const badge = collectorStatusBadge(c.lastRunStatus);
  return (
    <tr>
      <td>{c.name} <span className="text-muted small">#{c.scannerId}</span></td>
      <td><code>{c.githubInstance ?? 'not set'}</code></td>
      <td>{c.enabled ? 'Yes' : 'No'}</td>
      <td>{c.lastSubmissionAt ? formatServerDate(c.lastSubmissionAt) : 'never'}</td>
      <td><span className={`badge ${badge.className}`}>{badge.label}</span></td>
      <td className="small">{collectorSummary(c)}</td>
    </tr>
  );
};

/**
 * GitHub, "Collectors" tab (ADMIN): the registered Dependabot edge collectors with the GitHub instance each is bound to,
 * its last submission and the status of its last run. Read-only; collectors are registered as scanners on the Integrations
 * page. The controller (`GET /api/integrations/v1/dependabot-collectors`, ADMIN) is the boundary; this check is UX.
 */
const GithubCollectors: React.FC = () => {
  const isAdmin = useClientHasRole('ADMIN');
  const [collectors, setCollectors] = useState<GithubCollector[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const mounted = useRef(true);

  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

  useEffect(() => {
    if (!isAdmin) return;
    getGithubCollectors()
      .then((rows) => mounted.current && (setCollectors(rows), setError(null)))
      .catch((err) => mounted.current && setError(err instanceof Error ? err.message : 'Failed to load collectors'))
      .finally(() => mounted.current && setLoading(false));
  }, [isAdmin]);

  if (!isAdmin) {
    return <div className="alert alert-warning m-3">You need the ADMIN role to see collectors.</div>;
  }

  return (
    <div className="container-fluid pb-4">
      {error && <div className="alert alert-danger">{error}</div>}
      {loading ? (
        <div className="text-center py-4"><span className="spinner-border spinner-border-sm me-2"></span>Loading...</div>
      ) : collectors.length === 0 ? (
        <p className="text-muted">{NO_COLLECTORS_HINT}</p>
      ) : (
        <div className="table-responsive">
          <table className="table table-sm align-middle">
            <thead>
              <tr>
                <th>Collector</th>
                <th>GitHub instance</th>
                <th>Enabled</th>
                <th>Last submission</th>
                <th>Last run</th>
                <th>Repositories</th>
              </tr>
            </thead>
            <tbody>
              {collectors.map((c) => <CollectorRow key={c.scannerId} collector={c} />)}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
};

export default GithubCollectors;
