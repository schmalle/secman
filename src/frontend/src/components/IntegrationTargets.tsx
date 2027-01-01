import React from 'react';
import { getIntegrationSubjects } from '../services/integrationsService';
import { coverageLabel } from '../services/integrationPresentation';
import { pageParam, idParam, type ParamPatch } from '../services/integrationsUrlState';
import { formatServerDate } from '../utils/dateUtils';
import { useIntegrationLoad } from './useIntegrationLoad';
import Pagination from './Pagination';

export default function IntegrationTargets({ params, onParams, refresh, admin }: { params: URLSearchParams; onParams: (patch: ParamPatch) => void; refresh: number; admin: boolean }) {
  const scannerId = idParam(params, 'scannerId');
  const page = pageParam(params);
  const { data, error, loading } = useIntegrationLoad(
    () => scannerId ? getIntegrationSubjects(scannerId, page) : Promise.resolve(null), `${scannerId}|${page}`, refresh);
  if (!scannerId) return <p className="text-muted">Select a scanner to review its registered targets.</p>;
  return <section aria-label="Registered targets">
    {error && <div className="alert alert-danger" role="alert">{error}</div>}
    {loading && <p role="status">Loading targets…</p>}
    {data && <>
      <div className="table-responsive"><table className="table table-striped align-middle">
        <thead><tr><th>Target</th><th>Owner</th><th>Coverage</th><th>Last scan</th><th>Last success</th><th>Open findings</th></tr></thead>
        <tbody>
          {data.content.map(subject => <tr key={subject.id}>
            <td><a href={`/vulnerabilities/system?assetId=${subject.assetId}`}>{subject.name}</a></td>
            <td>{subject.owner || 'Unassigned'}</td><td>{coverageLabel(subject)}</td>
            <td>{formatServerDate(subject.lastScanAt, undefined, 'Never')}</td>
            <td>{formatServerDate(subject.lastSuccessfulScanAt, undefined, 'Never')}</td>
            <td>{subject.openFindings}</td>
          </tr>)}
          {!data.content.length && <tr><td colSpan={6} className="text-muted py-3">No registered targets. {admin && 'Register targets in scanner settings.'}</td></tr>}
        </tbody>
      </table></div>
      <Pagination currentPage={page} totalPages={data.totalPages} totalElements={data.totalElements} pageSize={25} onPageChange={next => onParams({ page: next })} />
    </>}
  </section>;
}
