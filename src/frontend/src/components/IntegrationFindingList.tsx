import React, { useEffect, useState } from 'react';
import { getIntegrationFindings, getIntegrationFinding, downloadIntegrationAttachment, type IntegrationFinding } from '../services/integrationsService';
import { safeEvidenceUrl, cweUrl, enumLabel, normalizeCwe, VALIDATION_STATES, type FindingFilters, severityClass } from '../services/integrationPresentation';
import { choiceParam, idParam, pageParam, patchParams, type ParamPatch } from '../services/integrationsUrlState';
import { formatServerDate } from '../utils/dateUtils';
import Pagination from './Pagination';
import IntegrationFilterInput from './IntegrationFilterInput';
import { useIntegrationLoad } from './useIntegrationLoad';

function EvidenceLink({ value, label }: { value?: string | null; label: string }) {
  const href = safeEvidenceUrl(value);
  return href ? <a href={href} target="_blank" rel="noopener noreferrer">{label}</a> : null;
}

function CweLink({ value }: { value?: string | null }) {
  const href = cweUrl(value);
  if (!href) return <>{value}</>;
  return <a href={href} target="_blank" rel="noopener noreferrer">{value}</a>;
}

export function IntegrationFindingDetail({ finding, onClose }: { finding: IntegrationFinding; onClose: () => void }) {
  const [error, setError] = useState('');
  return <section className="card my-3 border-primary" aria-label="Finding details">
    <div className="card-header d-flex justify-content-between align-items-center">
      <h3 className="h5 mb-0">{finding.title}</h3>
      <button className="btn btn-sm btn-outline-secondary" onClick={onClose}>Close details</button>
    </div>
    <div className="card-body">
      <p>{finding.severity} · {finding.state} · {finding.scannerName} · {finding.excepted ? 'Covered by an exception' : 'No active exception'}</p>
      <p><a href={`/vulnerabilities/system?assetId=${finding.assetId}`}>{finding.subjectName}</a> · Owner: {finding.owner || 'Unassigned'}</p>
      <dl className="row small">
        <dt className="col-sm-3">First observed</dt><dd className="col-sm-9">{formatServerDate(finding.firstSeenAt)}</dd>
        <dt className="col-sm-3">Last observed</dt><dd className="col-sm-9">{formatServerDate(finding.lastSeenAt)}</dd>
        {finding.resolvedAt && <><dt className="col-sm-3">Resolved</dt><dd className="col-sm-9">{formatServerDate(finding.resolvedAt)}</dd></>}
        {finding.filePath && <><dt className="col-sm-3">Location</dt><dd className="col-sm-9 text-break">{finding.filePath} {finding.lineRange}</dd></>}
        {(finding.engine || finding.model) && <><dt className="col-sm-3">Scanner engine / model</dt><dd className="col-sm-9">{finding.engine} {finding.model}</dd></>}
        {finding.ruleId && <><dt className="col-sm-3">Rule</dt><dd className="col-sm-9 text-break">{finding.ruleId}</dd></>}
        {finding.cwe && <><dt className="col-sm-3">CWE</dt><dd className="col-sm-9"><CweLink value={finding.cwe} /></dd></>}
        {finding.owasp && <><dt className="col-sm-3">OWASP</dt><dd className="col-sm-9 text-break">{finding.owasp}</dd></>}
        {finding.validation && <><dt className="col-sm-3">Validation</dt><dd className="col-sm-9">{enumLabel(finding.validation)}</dd></>}
        {finding.suppressed && <><dt className="col-sm-3">Suppressed</dt><dd className="col-sm-9">Yes, by the scanner</dd></>}
        {!!finding.detectedBy?.length && <><dt className="col-sm-3">Detected by</dt><dd className="col-sm-9 text-break">{finding.detectedBy.join(', ')}</dd></>}
        {finding.commitSha && <><dt className="col-sm-3">Commit</dt><dd className="col-sm-9 text-break">{finding.commitSha}</dd></>}
        {finding.confidence != null && <><dt className="col-sm-3">Confidence</dt><dd className="col-sm-9">{Math.round(finding.confidence * 100)}%</dd></>}
      </dl>
      {[['Description', finding.description], ['Recommendation', finding.recommendation], ['Evidence', finding.evidence]].map(([label, value]) => value &&
        <div className="mb-3" key={label}><h4 className="h6">{label}</h4><div className="text-break" style={{ whiteSpace: 'pre-wrap' }}>{value}</div></div>)}
      <div className="d-flex flex-wrap gap-3 mb-3">
        <EvidenceLink value={finding.url} label="Source page" />
        <EvidenceLink value={finding.issueUrl} label="Issue" />
        <EvidenceLink value={finding.fixPrUrl} label="Fix pull request" />
        {finding.vulnerabilityId != null && <a href={`/vulnerabilities/system?assetId=${finding.assetId}`}>Manage vulnerability and request an exception</a>}
      </div>
      {finding.attachments?.length > 0 && <><h4 className="h6">Attachments</h4><ul className="list-unstyled">
        {finding.attachments.map(attachment => <li key={attachment.id} className="mb-1"><button className="btn btn-link p-0" onClick={() => {
          setError('');
          downloadIntegrationAttachment(finding.id, attachment.id, attachment.fileName).catch(err => setError(err instanceof Error ? err.message : 'Download failed.'));
        }}>{attachment.fileName}</button> <span className="text-muted small">{attachment.contentType}</span></li>)}
      </ul></>}
      {error && <p className="text-danger" role="alert">{error}</p>}
    </div>
  </section>;
}

interface UrlView { params: URLSearchParams; onParams: (patch: ParamPatch, replace?: boolean) => void }

/** Filters live in the page URL when [view] is given, otherwise in the component (repository page). */
function useFindingView(view?: UrlView): UrlView {
  const [local, setLocal] = useState('');
  return view ?? { params: new URLSearchParams(local), onParams: patch => setLocal(previous => patchParams(previous, patch)) };
}

export default function IntegrationFindingList({ githubRepositoryId, view, refresh = 0 }: { githubRepositoryId?: number; view?: UrlView; refresh?: number }) {
  const { params, onParams } = useFindingView(view);
  const state = params.get('state') ?? 'OPEN';
  const suppressed = choiceParam(params, 'suppressed', ['true', 'false']);
  const text = (key: string) => params.get(key) || undefined;
  const filters: FindingFilters = {
    scannerId: idParam(params, 'scannerId'), subjectId: idParam(params, 'subjectId'), assetId: idParam(params, 'assetId'),
    source: text('source'), owner: text('owner'), severity: text('severity'), search: text('search'),
    state: state === 'ALL' ? undefined : state, includeHistorical: params.get('historical') === 'true',
    ruleId: text('ruleId'), cwe: text('cwe'), owasp: text('owasp'), validation: choiceParam(params, 'validation', VALIDATION_STATES),
    suppressed: suppressed === undefined ? undefined : suppressed === 'true',
  };
  const page = pageParam(params);
  const selectedId = idParam(params, 'findingId') ?? null;
  const [selected, setSelected] = useState<IntegrationFinding | null>(null);
  const [detailError, setDetailError] = useState('');
  const [detailLoading, setDetailLoading] = useState(false);
  const query = JSON.stringify({ ...filters, githubRepositoryId });
  const { data, error: listError, loading } = useIntegrationLoad(
    () => getIntegrationFindings(JSON.parse(query), page), `${query}|${page}`, refresh);
  const error = listError || detailError;

  const update = (key: string, value: string, replace = false) => onParams({ [key]: value, findingId: null, page: null }, replace);
  const select = (id: number | null) => onParams({ findingId: id });
  useEffect(() => {
    let active = true;
    setSelected(null);
    setDetailError('');
    if (selectedId == null) { setDetailLoading(false); return; }
    setDetailLoading(true);
    getIntegrationFinding(selectedId).then(value => { if (active) setSelected(value); })
      .catch(err => { if (active) setDetailError(err instanceof Error ? err.message : 'Could not load finding.'); })
      .finally(() => { if (active) setDetailLoading(false); });
    return () => { active = false; };
  }, [selectedId]);

  return <section aria-label={githubRepositoryId ? 'AI repository findings' : 'Integration findings'}>
    <h2 className="h5">{githubRepositoryId ? 'AI scanner findings' : 'Findings'} {data && <span className="text-muted">({data.totalElements})</span>}</h2>
    {githubRepositoryId && <p className="small text-muted">Scanner observations are shown separately from Dependabot alerts.</p>}
    <div className="row g-2 mb-3">
      <div className="col-md"><label className="form-label small" htmlFor={`finding-search-${githubRepositoryId || 'all'}`}>Search</label><IntegrationFilterInput id={`finding-search-${githubRepositoryId || 'all'}`} value={filters.search || ''} onCommit={value => update('search', value, true)} placeholder="Title or subject" /></div>
      {!githubRepositoryId && <div className="col-md"><label className="form-label small">Source<select className="form-select form-select-sm" value={filters.source || ''} onChange={e => update('source', e.target.value)}><option value="">All sources</option><option value="SOURCE_CODE">Source code review</option><option value="VISUAL">Visual scanner</option><option value="WEB_SECURITY">Web security scanner</option><option value="GITHUB_AI">GitHub AI (retired)</option></select></label></div>}
      <div className="col-md"><label className="form-label small">Owner<IntegrationFilterInput value={filters.owner || ''} onCommit={value => update('owner', value, true)} placeholder="Owner name" /></label></div>
      <div className="col-md"><label className="form-label small">Severity<select className="form-select form-select-sm" value={filters.severity || ''} onChange={e => update('severity', e.target.value)}><option value="">All severities</option>{['CRITICAL', 'HIGH', 'MEDIUM', 'LOW', 'INFO'].map(value => <option key={value}>{value}</option>)}</select></label></div>
      <div className="col-md"><label className="form-label small">State<select className="form-select form-select-sm" value={state} onChange={e => update('state', e.target.value)}><option value="ALL">All states</option><option>OPEN</option><option>RESOLVED</option></select></label></div>
    </div>
    <div className="row g-2 mb-3">
      {([['ruleId', 'Rule', 'Exact rule ID'], ['cwe', 'CWE', 'CWE-79'], ['owasp', 'OWASP', 'Exact category']] as const).map(([key, label, hint]) =>
        <div className="col-md" key={key}><label className="form-label small w-100">{label}<IntegrationFilterInput value={filters[key] || ''} normalize={key === 'cwe' ? normalizeCwe : undefined} onCommit={value => update(key, value, true)} placeholder={hint} /></label></div>)}
      <div className="col-md"><label className="form-label small w-100">Validation<select className="form-select form-select-sm" value={filters.validation || ''} onChange={e => update('validation', e.target.value)}><option value="">Any validation</option>{VALIDATION_STATES.map(value => <option key={value} value={value}>{enumLabel(value)}</option>)}</select></label></div>
      <div className="col-md"><label className="form-label small w-100">Suppressed<select className="form-select form-select-sm" value={suppressed || ''} onChange={e => update('suppressed', e.target.value)}><option value="">Include both</option><option value="false">Not suppressed</option><option value="true">Suppressed only</option></select></label></div>
    </div>
    <label className="form-check mb-3"><input className="form-check-input" type="checkbox" checked={filters.includeHistorical ?? false} onChange={e => update('historical', e.target.checked ? 'true' : '')} />Include findings for assets without a recent observation</label>
    {filters.includeHistorical && <p className="text-muted small">Historical observations may describe assets that are no longer current. Last observed is the finding timestamp, not proof of current asset activity.</p>}
    {error && <div className="alert alert-danger" role="alert">{error}</div>}
    {loading && <p role="status">Loading findings…</p>}
    {data && <>
      <div className="table-responsive"><table className="table table-striped align-middle"><thead><tr><th>Finding</th><th>Subject / owner</th><th>Rule / CWE / OWASP</th><th>Validation / engines</th><th>Severity</th><th>State</th><th>Last observed</th></tr></thead><tbody>
        {data?.content.map(finding => <tr key={finding.id}>
          <td><button className="btn btn-link p-0 text-start" disabled={detailLoading} onClick={() => select(finding.id)}>{finding.title}</button><div className="text-muted small">{finding.scannerName}</div></td>
          <td><a href={`/vulnerabilities/system?assetId=${finding.assetId}`}>{finding.subjectName}</a><div className="small text-muted">{finding.owner || 'Unassigned'}</div></td>
          <td className="small text-break">{finding.ruleId || '—'}<div><CweLink value={finding.cwe} /></div><div className="text-muted">{finding.owasp}</div></td>
          <td className="small text-break">{finding.validation ? enumLabel(finding.validation) : '—'}{finding.suppressed && <span className="badge text-bg-light border ms-1">Suppressed</span>}<div className="text-muted">{finding.detectedBy?.join(', ') || finding.engine}</div></td>
          <td><span className={`badge ${severityClass(finding.severity)}`}>{finding.severity}</span></td>
          <td>{finding.state}{finding.excepted && <div className="small text-muted">Excepted</div>}</td><td>{formatServerDate(finding.lastSeenAt)}</td>
        </tr>)}
        {!data?.content.length && <tr><td colSpan={7} className="text-muted py-3">No findings match these filters. Check scan coverage before interpreting this as a clean result.</td></tr>}
      </tbody></table></div>
      {data && <Pagination currentPage={page} totalPages={data.totalPages} totalElements={data.totalElements} pageSize={25} onPageChange={next => onParams({ page: next, findingId: null })} />}
    </>}
    {detailLoading && <p role="status">Loading evidence…</p>}
    {selected && <IntegrationFindingDetail finding={selected} onClose={() => select(null)} />}
  </section>;
}
