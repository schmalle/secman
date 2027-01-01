import React from 'react';
import { getScanTargets } from '../services/integrationsService';
import { SCAN_STATES, scanStateLabel, safeEvidenceUrl } from '../services/integrationPresentation';
import { SCAN_MODES, choiceParam, pageParam, type ParamPatch } from '../services/integrationsUrlState';
import { formatServerDate } from '../utils/dateUtils';
import { useIntegrationLoad } from './useIntegrationLoad';
import Pagination from './Pagination';

const MODE_LABELS = { pqc: 'Post-quantum TLS', security: 'Web security', 'security-extended': 'Web security, extended', visual: 'Visual' };
// No choice sends nothing: the server then includes AWS addresses for post-quantum TLS only.
const AWS_IP_CHOICES = { include: 'Web assets and AWS public IPs', exclude: 'Web assets only', only: 'AWS public IPs only' };

export default function IntegrationScanHealth({ params, onParams, refresh }: { params: URLSearchParams; onParams: (patch: ParamPatch) => void; refresh: number }) {
  const mode = choiceParam(params, 'mode', SCAN_MODES) ?? 'pqc';
  const state = choiceParam(params, 'state', SCAN_STATES);
  const page = pageParam(params);
  const awsIps = choiceParam(params, 'awsIps', ['include', 'exclude', 'only'] as const);
  const { data, error, loading } = useIntegrationLoad(() => getScanTargets(mode, state, page, awsIps ?? undefined), `${mode}|${state}|${page}|${awsIps}`, refresh);
  const total = data ? SCAN_STATES.reduce((sum, key) => sum + (data.counts[key] ?? 0), 0) : 0;
  const neverScanned = !!data && total > 0 && (data.counts.NEVER ?? 0) === total;

  return <section aria-label="Scan health">
    <p className="text-muted small">Every accessible asset with a web address, and whether its recurring check runs on time.</p>
    <label className="form-label mb-3 me-3">Check<select className="form-select" value={mode} onChange={e => onParams({ mode: e.target.value, state: null })}>
      {SCAN_MODES.map(value => <option key={value} value={value}>{MODE_LABELS[value]}</option>)}
    </select></label>
    <label className="form-label mb-3">Targets<select className="form-select" value={awsIps ?? ''} onChange={e => onParams({ awsIps: e.target.value || null, state: null })}>
      <option value="">Default for this check</option>
      {Object.entries(AWS_IP_CHOICES).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
    </select></label>
    {error && <div className="alert alert-danger" role="alert">{error}</div>}
    {loading && <p role="status">Loading scan health…</p>}
    {data && <>
      <div className="row row-cols-2 row-cols-md-5 g-2 mb-3" role="group" aria-label="Filter by scan state">
        {SCAN_STATES.map(key => <div className="col" key={key}>
          <button type="button" className={`btn w-100 h-100 text-start ${state === key ? 'btn-primary' : 'btn-outline-secondary'}`} aria-pressed={state === key}
            onClick={() => onParams({ state: state === key ? null : key })}>
            <span className="d-block fs-3 fw-semibold">{data.counts[key] ?? 0}</span>
            <span className="small">{scanStateLabel(key).label}</span>
          </button>
        </div>)}
      </div>
      {neverScanned && <div className="alert alert-info">Nothing has been scanned yet. Recurring scans run outside SecMan: schedule secman_web_check with <code>--targets-from-secman-assets</code> on a host that can reach these addresses, as described in <code>docs/PQC_READINESS.md</code>.</div>}
      {total === 0 ? <div className="alert alert-info">No scan targets for this selection. Add an http or https URL to an asset to make it a scan target.</div> : <>
        <div className="table-responsive"><table className="table table-striped align-middle">
          <thead><tr><th>Asset</th><th>State</th><th>Last scan</th><th>Last success</th><th>Due</th><th>Last error</th></tr></thead>
          <tbody>
            {data.content.map(target => {
              const href = safeEvidenceUrl(target.url);
              return <tr key={target.assetId}>
                <td className="text-break"><a href={`/vulnerabilities/system?assetId=${target.assetId}`}>{target.assetName}</a>
                  {target.kind === 'AWS_IP' && <span className="badge text-bg-info ms-2">AWS public IP</span>}
                  <div className="small">{href ? <a className="text-muted" href={href} target="_blank" rel="noopener noreferrer">{target.url}</a> : <span className="text-muted">{target.url}</span>}</div></td>
                <td><span className={`badge ${scanStateLabel(target.state).badge}`}>{scanStateLabel(target.state).label}</span></td>
                <td>{formatServerDate(target.lastScanAt, undefined, 'Never')}</td>
                <td>{formatServerDate(target.lastSuccessfulScanAt, undefined, 'Never')}</td>
                <td>{formatServerDate(target.dueAt, undefined, '—')}</td>
                <td className="small text-break">{target.lastError || '—'}</td>
              </tr>;
            })}
            {!data.content.length && <tr><td colSpan={6} className="text-muted py-3">No targets in this state.</td></tr>}
          </tbody>
        </table></div>
        <Pagination currentPage={page} totalPages={data.totalPages} totalElements={data.totalElements} pageSize={25} onPageChange={next => onParams({ page: next })} />
      </>}
    </>}
  </section>;
}
