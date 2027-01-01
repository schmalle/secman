import React from 'react';
import { getIntegrationRuns } from '../services/integrationsService';
import { choiceParam, idParam, pageParam, type ParamPatch } from '../services/integrationsUrlState';
import { enumLabel } from '../services/integrationPresentation';
import { formatServerDate } from '../utils/dateUtils';
import { useIntegrationLoad } from './useIntegrationLoad';
import IntegrationRunEvidence from './IntegrationRunEvidence';
import Pagination from './Pagination';

const STATUSES = ['SUCCESS', 'PARTIAL', 'FAILED', 'SKIPPED'] as const;

export default function IntegrationHistory({ params, onParams, refresh }: { params: URLSearchParams; onParams: (patch: ParamPatch) => void; refresh: number }) {
  const filters = {
    scannerId: idParam(params, 'scannerId'), subjectId: idParam(params, 'subjectId'),
    assetId: idParam(params, 'assetId'), status: choiceParam(params, 'status', STATUSES),
  };
  const page = pageParam(params);
  const runId = idParam(params, 'runId');
  const { data, error, loading } = useIntegrationLoad(() => getIntegrationRuns(filters, page), `${JSON.stringify(filters)}|${page}`, refresh);
  return <section aria-label="Scan history">
    <p className="text-muted small">History includes authorized assets without a recent observation. A historical success does not establish current activity.</p>
    <label className="form-label mb-3">Result<select className="form-select" value={filters.status || ''} onChange={e => onParams({ status: e.target.value })}>
      <option value="">All results</option>{STATUSES.map(value => <option key={value} value={value}>{enumLabel(value)}</option>)}
    </select></label>
    {error && <div className="alert alert-danger" role="alert">{error}</div>}
    {loading && <p role="status">Loading scan history…</p>}
    {data && <>
      <div className="table-responsive"><table className="table table-striped align-middle">
        <thead><tr><th>Scanner / target</th><th>Result</th><th>Coverage</th><th>Completed</th><th>Accepted / resolved</th><th>Evidence</th></tr></thead>
        <tbody>
          {data.content.map(run => <tr key={run.id} className={runId === run.id ? 'table-active' : ''}>
            <td>{run.scannerName}<div className="small text-muted">{run.subjectName}</div></td>
            <td>{enumLabel(run.status)}{!!run.errorCount && <div className="small text-danger">{run.errorCount} {run.errorCount === 1 ? 'error' : 'errors'}</div>}</td>
            <td>{run.completeCoverage ? 'Complete' : 'Incomplete; missing findings retained'}</td>
            <td>{formatServerDate(run.completedAt)}</td><td>{run.accepted} / {run.resolved}</td>
            <td><button className="btn btn-sm btn-outline-secondary" aria-expanded={runId === run.id} onClick={() => onParams({ runId: runId === run.id ? null : run.id })}>Run details</button></td>
          </tr>)}
          {!data.content.length && <tr><td colSpan={6} className="text-muted py-3">No scans have been received for this selection.</td></tr>}
        </tbody>
      </table></div>
      <Pagination currentPage={page} totalPages={data.totalPages} totalElements={data.totalElements} pageSize={25} onPageChange={next => onParams({ page: next })} />
    </>}
    {runId && <div className="card my-3 border-primary">
      <div className="card-header d-flex justify-content-between align-items-center"><h2 className="h5 mb-0">Run {runId}</h2>
        <button className="btn btn-sm btn-outline-secondary" onClick={() => onParams({ runId: null })}>Close details</button></div>
      <div className="card-body"><IntegrationRunEvidence key={runId} id={runId} revision={refresh} /></div>
    </div>}
  </section>;
}
