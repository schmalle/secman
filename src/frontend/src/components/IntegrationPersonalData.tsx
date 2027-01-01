import React from 'react';
import { getPrivacySummaries, type IntegrationRunDetail } from '../services/integrationsService';
import { choiceParam, idParam, pageParam, type ParamPatch } from '../services/integrationsUrlState';
import { formatServerDate } from '../utils/dateUtils';
import { useIntegrationLoad } from './useIntegrationLoad';
import Pagination from './Pagination';
import IntegrationFilterInput from './IntegrationFilterInput';
import { normalizeCategory } from '../services/integrationPresentation';

type Summary = NonNullable<IntegrationRunDetail['personalData']>;

export function PersonalDataFacts({ summary }: { summary: Summary }) {
  const categories = Object.entries(summary.categories ?? {});
  return <>
    <div>{summary.potentialProcessing ? 'Possible processing of personal data' : 'No sign of processing'} · {summary.traces} traces · {summary.tableCount} tables</div>
    <div className="d-flex flex-wrap gap-1 my-1">
      {categories.map(([name, files]) => <span className="badge text-bg-secondary" key={name}>{name}: {files} {files === 1 ? 'file' : 'files'}</span>)}
    </div>
    <div className="small text-muted">
      {[summary.specialCategories && 'Special categories', summary.lifecycleEvidence && 'Lifecycle handling found',
        summary.dataInRepository && 'Data stored in repository', summary.revision && `Revision ${summary.revision}`].filter(Boolean).join(' · ')}
    </div>
  </>;
}

export default function IntegrationPersonalData({ params, onParams, refresh }: { params: URLSearchParams; onParams: (patch: ParamPatch, replace?: boolean) => void; refresh: number }) {
  const potential = choiceParam(params, 'potential', ['true', 'false']);
  const filters = {
    category: params.get('category') || undefined, assetId: idParam(params, 'assetId'),
    potential: potential === undefined ? undefined : potential === 'true',
  };
  const page = pageParam(params);
  const { data, error, loading } = useIntegrationLoad(() => getPrivacySummaries(filters, page), `${JSON.stringify(filters)}|${page}`, refresh);
  return <section aria-label="Personal data">
    <p className="text-muted small">Latest source-code inventory per target. SecMan stores counts and categories only, never table names or file locations.</p>
    <div className="row g-2 mb-3">
      <div className="col-md-4"><label className="form-label small w-100">Category<IntegrationFilterInput value={filters.category || ''} normalize={normalizeCategory} onCommit={value => onParams({ category: value }, true)} placeholder="Exact category, for example email" /></label></div>
      <div className="col-md-4"><label className="form-label small w-100">Processing<select className="form-select form-select-sm" value={potential || ''} onChange={e => onParams({ potential: e.target.value })}>
        <option value="">All</option><option value="true">Possible processing</option><option value="false">No sign of processing</option>
      </select></label></div>
    </div>
    {error && <div className="alert alert-danger" role="alert">{error}</div>}
    {loading && <p role="status">Loading personal-data summaries…</p>}
    {data && <>
      <div className="table-responsive"><table className="table table-striped align-middle">
        <thead><tr><th>Target / owner</th><th>Inventory</th><th>Reported</th><th>Run</th></tr></thead>
        <tbody>
          {data.content.map(row => <tr key={row.subjectId}>
            <td><a href={`/vulnerabilities/system?assetId=${row.assetId}`}>{row.assetName}</a><div className="small text-muted">{row.owner || 'Unassigned'}</div></td>
            <td><PersonalDataFacts summary={row} /></td><td>{formatServerDate(row.observedAt)}</td>
            <td><a href={`/integrations?tab=history&runId=${row.runId}`}>Run {row.runId}</a></td>
          </tr>)}
          {!data.content.length && <tr><td colSpan={4} className="text-muted py-3">No personal-data summaries for this selection. They come from source-code reviews.</td></tr>}
        </tbody>
      </table></div>
      <Pagination currentPage={page} totalPages={data.totalPages} totalElements={data.totalElements} pageSize={25} onPageChange={next => onParams({ page: next })} />
    </>}
  </section>;
}
