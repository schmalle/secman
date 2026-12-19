import React, { useEffect, useState } from 'react';
import { formatServerDate } from '../utils/dateUtils';
import { getGithubNotifications, previewGithubNotifications, sendGithubNotifications } from '../services/githubReposService';
import {
  DEFAULT_FORM,
  POLICIES,
  SEVERITIES,
  buildRequest,
  canSendNotifications,
  confirmMessage,
  oversightCount,
  oversightWarning,
  resultSummary,
  statusBadge,
  type NotificationForm,
  type NotificationLogEntry,
  type NotificationPolicy,
  type NotificationResult,
} from '../utils/githubNotifications';
import { useClientHasVulnAccess, useClientRoles } from '../utils/useClientAuth';

const LOG_PAGE_SIZE = 20;

/** The owner mails and the oversight content a preview or a send returned. */
const ResultPanel: React.FC<{ result: NotificationResult }> = ({ result }) => {
  const warning = oversightWarning(result);
  return (
    <div className="card mb-3">
      <div className="card-body">
        <h6 className="card-title">
          <span className={`badge ${statusBadge(result.status).className} me-2`}>{statusBadge(result.status).label}</span>
          {resultSummary(result)} <span className="text-muted small">(period {result.period}, minimum severity {result.minSeverity})</span>
        </h6>
        {warning && <div className="alert alert-warning py-1">{warning}</div>}
        {result.rejectedByDomain.length > 0 && (
          <div className="small mb-2"><strong>All recipients rejected by the domain filter:</strong> {result.rejectedByDomain.join(', ')}</div>
        )}
        {result.exceptedRepos.length > 0 && (
          <div className="small mb-2"><strong>Excepted (skipped):</strong> {result.exceptedRepos.join(', ')}</div>
        )}
        {oversightCount(result) > 0 && (
          <div className="mb-2">
            <strong>Oversight mail</strong> to {result.oversightRecipients.length > 0 ? result.oversightRecipients.join(', ') : 'nobody'}
            {Object.entries(result.oversight).map(([title, lines]) => (
              <div key={title} className="small mt-1">
                <em>{title} ({lines.length})</em>
                <ul className="mb-0">{lines.slice(0, 25).map((line, index) => <li key={index}>{line}</li>)}</ul>
                {lines.length > 25 && <span className="text-muted">... {lines.length - 25} more in the mail</span>}
              </div>
            ))}
          </div>
        )}
        {result.mails.length > 0 && (
          <div className="table-responsive">
            <table className="table table-sm mb-0">
              <thead><tr><th>Status</th><th>Kind</th><th>Recipient</th><th>Repositories</th></tr></thead>
              <tbody>
                {result.mails.slice(0, 100).map((mail, index) => (
                  <tr key={index}>
                    <td><span className={`badge ${statusBadge(mail.status).className}`}>{statusBadge(mail.status).label}</span></td>
                    <td>{mail.kind}</td>
                    <td>{mail.recipient}</td>
                    <td className="small">{mail.repositories.join(', ')}</td>
                  </tr>
                ))}
              </tbody>
            </table>
            {result.mails.length > 100 && <div className="small text-muted">... {result.mails.length - 100} more</div>}
          </div>
        )}
      </div>
    </div>
  );
};

/** The policy, severity, domain and repository inputs plus the policy help line. */
const NotificationFormFields: React.FC<{ form: NotificationForm; update: (patch: Partial<NotificationForm>) => void }> = ({ form, update }) => {
  const policy = POLICIES.find((p) => p.value === form.policy);
  return (
    <>
      <div className="row g-2 mb-3">
        <div className="col-md-3">
          <label className="form-label small mb-0" htmlFor="gh-notify-policy">Policy</label>
          <select id="gh-notify-policy" className="form-select form-select-sm" value={form.policy}
            onChange={(e) => update({ policy: e.target.value as NotificationPolicy })}>
            {POLICIES.map((p) => <option key={p.value} value={p.value}>{p.label}</option>)}
          </select>
        </div>
        <div className="col-md-2">
          <label className="form-label small mb-0" htmlFor="gh-notify-severity">Minimum severity</label>
          <select id="gh-notify-severity" className="form-select form-select-sm" value={form.minSeverity} disabled={form.policy !== 'digest'}
            onChange={(e) => update({ minSeverity: e.target.value as NotificationForm['minSeverity'] })}>
            {SEVERITIES.map((s) => <option key={s} value={s}>{s}</option>)}
          </select>
        </div>
        <div className="col-md-4">
          <label className="form-label small mb-0" htmlFor="gh-notify-domains">Allowed recipient domains</label>
          <input id="gh-notify-domains" className="form-control form-control-sm" placeholder="corp.example, other.example (blank = no restriction)"
            value={form.domains} onChange={(e) => update({ domains: e.target.value })} />
        </div>
        <div className="col-md-3">
          <label className="form-label small mb-0" htmlFor="gh-notify-repo">Only repository id</label>
          <input id="gh-notify-repo" className="form-control form-control-sm" placeholder="optional" value={form.repositoryId}
            onChange={(e) => update({ repositoryId: e.target.value })} />
        </div>
      </div>
      {form.policy === 'non-decrease' && (
        <div className="form-check mb-2">
          <input id="gh-notify-force" type="checkbox" className="form-check-input" checked={form.force} onChange={(e) => update({ force: e.target.checked })} />
          <label className="form-check-label small" htmlFor="gh-notify-force">Force: mail every owner with open high or critical alerts regardless of the trend</label>
        </div>
      )}
      {policy && <p className="small text-muted">{policy.help} Exact domains only; subdomains are not implied.</p>}
    </>
  );
};

/** The outbox log rows of the current page. */
const OutboxTable: React.FC<{ log: NotificationLogEntry[] }> = ({ log }) => (
  <>
      <h6>Outbox</h6>
      <div className="table-responsive">
        <table className="table table-sm table-hover align-middle">
          <thead><tr><th>Status</th><th>Policy</th><th>Period</th><th>Kind</th><th>Recipient</th><th className="text-end">Repos</th><th className="text-end">Attempts</th><th>Sent</th><th>By</th></tr></thead>
          <tbody>
            {log.length === 0 && <tr><td colSpan={9} className="text-center text-muted py-3">No notification has been sent yet.</td></tr>}
            {log.map((entry) => (
              <tr key={entry.id}>
                <td><span className={`badge ${statusBadge(entry.status).className}`} title={entry.detail ?? ''}>{statusBadge(entry.status).label}</span></td>
                <td>{entry.policy}</td>
                <td>{entry.period.length > 20 ? entry.period.slice(0, 8) : entry.period}</td>
                <td>{entry.kind}</td>
                <td>{entry.recipient}</td>
                <td className="text-end">{entry.repoCount}</td>
                <td className="text-end">{entry.attempts}</td>
                <td>{entry.sentAt ? formatServerDate(entry.sentAt) : ''}</td>
                <td>{entry.actor ?? ''}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
  </>
);

/**
 * Vulnerability Management → GitHub → "Notifications" tab: the manual owner notification. Pick a policy,
 * optionally limit the recipient domains, preview exactly what a send would mail (owner mails, the
 * oversight content, rejected domains), then send. There is no schedule; nothing is mailed until a
 * button here, the CLI or an MCP tool is used. Preview is open to ADMIN, VULN and SECCHAMPION; sending,
 * retrying failed mails and the confirm dialog are ADMIN and SECCHAMPION only (the controller enforces it).
 */
const GithubNotifications: React.FC = () => {
  const hasAccess = useClientHasVulnAccess();
  const roles = useClientRoles();
  const maySend = canSendNotifications(roles);
  const [form, setForm] = useState<NotificationForm>(DEFAULT_FORM);
  const [result, setResult] = useState<NotificationResult | null>(null);
  const [lastPreview, setLastPreview] = useState<NotificationResult | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [log, setLog] = useState<NotificationLogEntry[]>([]);
  const [logPage, setLogPage] = useState(0);
  const [logTotal, setLogTotal] = useState(0);

  const loadLog = (page: number) =>
    getGithubNotifications(page, LOG_PAGE_SIZE)
      .then((data) => { setLog(data.content); setLogTotal(data.totalElements); })
      .catch((err) => setError(err instanceof Error ? err.message : 'Failed to load the notification log'));

  useEffect(() => {
    if (hasAccess) loadLog(logPage);
  }, [hasAccess, logPage]);

  if (!hasAccess) {
    return <div className="alert alert-warning m-3">You need the ADMIN, VULN or SECCHAMPION role to use notifications.</div>;
  }

  const update = (patch: Partial<NotificationForm>) => { setForm({ ...form, ...patch }); setLastPreview(null); };

  const run = async (kind: 'preview' | 'send' | 'retry') => {
    const { request, error: problem } = buildRequest(form, kind === 'retry');
    if (!request) { setError(problem); return; }
    if (kind !== 'preview' && !window.confirm(confirmMessage(request, lastPreview))) return;
    setBusy(true);
    setError(null);
    try {
      const data = kind === 'preview' ? await previewGithubNotifications(request) : await sendGithubNotifications(request);
      setResult(data);
      if (kind === 'preview') setLastPreview(data);
      await loadLog(0);
      setLogPage(0);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'The request failed');
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="container-fluid pb-4">
      <p className="text-muted">
        Mails go out only when you press Send here, run <code>notify-github-repo-owners</code> or call the MCP tool; nothing is scheduled.
        Every send also mails an oversight message (unowned repositories, rejected domains, repositories whose alerts cannot be read)
        to the enabled ADMIN and SECCHAMPION users. An identical second send in the same period mails nobody again.
      </p>
      {error && <div className="alert alert-danger">{error}</div>}
      <NotificationFormFields form={form} update={update} />
      <div className="mb-3">
        <button className="btn btn-outline-primary btn-sm me-2" disabled={busy} onClick={() => run('preview')}>Preview</button>
        {maySend && <button className="btn btn-primary btn-sm me-2" disabled={busy} onClick={() => run('send')}>Send</button>}
        {maySend && <button className="btn btn-outline-secondary btn-sm" disabled={busy} onClick={() => run('retry')}>Retry failed</button>}
        {!maySend && <span className="small text-muted ms-2">Sending needs the ADMIN or SECCHAMPION role.</span>}
        {busy && <span className="spinner-border spinner-border-sm ms-2"></span>}
      </div>
      {result && <ResultPanel result={result} />}
      <OutboxTable log={log} />
      {logTotal > LOG_PAGE_SIZE && (
        <div className="d-flex justify-content-between align-items-center">
          <button className="btn btn-outline-secondary btn-sm" disabled={logPage === 0} onClick={() => setLogPage(logPage - 1)}>Newer</button>
          <span className="text-muted small">Page {logPage + 1} of {Math.ceil(logTotal / LOG_PAGE_SIZE)}</span>
          <button className="btn btn-outline-secondary btn-sm" disabled={(logPage + 1) * LOG_PAGE_SIZE >= logTotal} onClick={() => setLogPage(logPage + 1)}>Older</button>
        </div>
      )}
    </div>
  );
};

export default GithubNotifications;
