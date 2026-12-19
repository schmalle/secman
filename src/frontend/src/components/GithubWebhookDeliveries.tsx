import React, { useEffect, useRef, useState } from 'react';
import { formatServerDate } from '../utils/dateUtils';
import { getGithubWebhookDeliveries, getGithubWebhookStatus } from '../services/githubReposService';
import {
  deliveryStatusBadge,
  endpointSummary,
  eventLabel,
  lastDeliverySummary,
  secretIndicator,
  visibleDetail,
  webhookUrl,
  type GithubWebhookDelivery,
  type GithubWebhookStatusReport,
} from '../utils/githubWebhooks';
import { useClientHasRole } from '../utils/useClientAuth';

const PAGE_SIZE = 20;

/**
 * GitHub → "Webhook deliveries" tab (ADMIN): whether the endpoint is on, the URL to paste into each
 * GitHub App with its "secret configured" indicator, and the recent deliveries with the worker's result.
 * The controller is the boundary (`GET /api/github/webhooks/*` is ADMIN only); this check is UX.
 */
const GithubWebhookDeliveries: React.FC = () => {
  const isAdmin = useClientHasRole('ADMIN');
  const [status, setStatus] = useState<GithubWebhookStatusReport | null>(null);
  const [deliveries, setDeliveries] = useState<GithubWebhookDelivery[]>([]);
  const [page, setPage] = useState(0);
  const [totalPages, setTotalPages] = useState(0);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [copiedId, setCopiedId] = useState<number | null>(null);
  const mounted = useRef(true);

  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

  useEffect(() => {
    if (!isAdmin) return;
    setLoading(true);
    Promise.all([getGithubWebhookStatus(), getGithubWebhookDeliveries(page, PAGE_SIZE)])
      .then(([report, data]) => {
        if (!mounted.current) return;
        setStatus(report);
        setDeliveries(data.content);
        setTotalPages(data.totalPages);
        setError(null);
      })
      .catch((err) => mounted.current && setError(err instanceof Error ? err.message : 'Failed to load webhook deliveries'))
      .finally(() => mounted.current && setLoading(false));
  }, [isAdmin, page]);

  const copy = (connectionId: number, url: string) => {
    void navigator.clipboard?.writeText(url).then(() => {
      setCopiedId(connectionId);
      setTimeout(() => mounted.current && setCopiedId(null), 2000);
    });
  };

  if (!isAdmin) {
    return <div className="alert alert-warning m-3">You need the ADMIN role to see webhook deliveries.</div>;
  }

  return (
    <div className="container-fluid pb-4">
      {error && <div className="alert alert-danger">{error}</div>}
      {loading && !status ? (
        <div className="text-center py-4"><span className="spinner-border spinner-border-sm me-2"></span>Loading...</div>
      ) : (
        <>
          {status && (
            <>
              <p className={status.webhooksEnabled ? 'text-muted' : 'text-warning'}>{endpointSummary(status)}</p>
              <div className="table-responsive mb-4">
                <table className="table table-sm align-middle">
                  <thead>
                    <tr>
                      <th>Connection</th>
                      <th>Webhook URL (paste into the GitHub App)</th>
                      <th>Secret</th>
                      <th>Last delivery</th>
                    </tr>
                  </thead>
                  <tbody>
                    {status.connections.length === 0 && (
                      <tr><td colSpan={4} className="text-center text-muted py-3">No GitHub App connection yet.</td></tr>
                    )}
                    {status.connections.map((connection) => {
                      const url = webhookUrl(window.location.origin, connection.endpointPath);
                      const indicator = secretIndicator(connection);
                      return (
                        <tr key={connection.connectionId}>
                          <td>{connection.displayName}{!connection.enabled && <span className="badge bg-secondary ms-1">disabled</span>}</td>
                          <td>
                            <code className="me-2">{url}</code>
                            <button className="btn btn-outline-secondary btn-sm" onClick={() => copy(connection.connectionId, url)}>
                              {copiedId === connection.connectionId ? 'Copied' : 'Copy'}
                            </button>
                          </td>
                          <td><span className={`badge ${indicator.className}`} title={indicator.hint}>{indicator.label}</span></td>
                          <td className="small">{lastDeliverySummary(connection)}</td>
                        </tr>
                      );
                    })}
                  </tbody>
                </table>
              </div>
            </>
          )}
          <div className="table-responsive">
            <table className="table table-sm table-hover align-middle">
              <thead>
                <tr>
                  <th>Received</th>
                  <th>Connection</th>
                  <th>Event</th>
                  <th>Repository id</th>
                  <th>Status</th>
                  <th>Detail</th>
                </tr>
              </thead>
              <tbody>
                {deliveries.length === 0 && (
                  <tr><td colSpan={6} className="text-center text-muted py-3">No delivery has been received yet.</td></tr>
                )}
                {deliveries.map((delivery) => {
                  const badge = deliveryStatusBadge(delivery.status);
                  return (
                    <tr key={delivery.rowId} title={delivery.deliveryId}>
                      <td>{formatServerDate(delivery.receivedAt)}</td>
                      <td>#{delivery.connectionId}</td>
                      <td><code>{eventLabel(delivery)}</code></td>
                      <td>{delivery.repoGithubId ?? ''}</td>
                      <td><span className={`badge ${badge.className}`}>{badge.label}</span></td>
                      <td className="small">{visibleDetail(delivery.detail)}</td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
          {totalPages > 1 && (
            <div className="d-flex justify-content-between align-items-center">
              <button className="btn btn-outline-secondary btn-sm" disabled={page === 0} onClick={() => setPage(page - 1)}>Newer</button>
              <span className="text-muted small">Page {page + 1} of {totalPages}</span>
              <button className="btn btn-outline-secondary btn-sm" disabled={page + 1 >= totalPages} onClick={() => setPage(page + 1)}>Older</button>
            </div>
          )}
        </>
      )}
    </div>
  );
};

export default GithubWebhookDeliveries;
