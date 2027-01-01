import React, { useEffect, useState } from 'react';

import { getPqcObservations, type PqcObservation, type PqcPage, type PqcSummary } from '../services/pqcService';
import { formatServerDateTime } from '../utils/dateUtils';
import {
  PQC_DEFAULT_PAGE_SIZE,
  PQC_STATUS,
  PQC_STATUSES,
  formatEndpoint,
  statusBadgeClass,
  statusLabel,
} from '../utils/pqcReadiness';
import Pagination from './Pagination';
import { describeError, type PqcLoadError } from './pqcErrors';
import { useDebouncedSearch } from './useDebouncedSearch';

const yesNo = (value: boolean | null | undefined) => (value == null ? '—' : value ? 'Yes' : 'No');

/** The observation table; every value renders as React text. */
function PqcTable({ rows }: { rows: PqcObservation[] }) {
  return (
        <div className="table-responsive">
          <table className="table table-striped align-middle">
            <thead>
              <tr>
                <th>Asset</th><th>Endpoint</th><th>Status</th><th>Negotiated / preferred group</th><th>PQ group</th>
                <th>TLS 1.3</th><th>Draft Kyber</th><th>Certificate</th><th>Reason</th><th>Observed</th>
              </tr>
            </thead>
            <tbody>
              {rows.map((row) => (
                <tr key={row.id}>
                  <td><a href={`/vulnerabilities/system?assetId=${row.assetId}`}>{row.assetName}</a></td>
                  <td><code>{formatEndpoint(row.host, row.port)}</code></td>
                  <td><span className={`badge ${statusBadgeClass(row.status)}`}>{statusLabel(row.status)}</span></td>
                  <td>{row.preferredGroup || '—'}</td>
                  <td>{row.pqGroup || '—'}</td>
                  <td>{yesNo(row.tls13)}</td>
                  <td>{yesNo(row.draftKyber)}</td>
                  <td>
                    {row.certificateKey || '—'}
                    {row.certificateSignature && <div className="small text-secondary">{row.certificateSignature}</div>}
                    {row.certificateQuantumVulnerable && <span className="badge bg-danger">quantum-vulnerable</span>}
                  </td>
                  <td className="small">{row.reason || '—'}</td>
                  <td>{formatServerDateTime(row.observedAt)}</td>
                </tr>
              ))}
              {!rows.length && <tr><td colSpan={10}>No PQC observations are available in your asset scope.</td></tr>}
            </tbody>
          </table>
        </div>
  );
}

/** Summary cards: total, one per status, and quantum-vulnerable certificates. */
function PqcCards({ summary }: { summary: PqcSummary }) {
  const cards: [string, number][] = [
    ['Total endpoints', summary.total],
    ...PQC_STATUSES.map((key): [string, number] => [PQC_STATUS[key].label, summary.byStatus?.[key] ?? 0]),
    ['Quantum-vulnerable certificates', summary.quantumVulnerableCertificates],
  ];
  return (
    <div className="row g-3 mb-2">
      {cards.map(([label, value]) => (
        <div className="col-6 col-md-4 col-xl-3" key={label}>
          <div className="card h-100"><div className="card-body">
            <div className="fs-3 fw-semibold">{value}</div>
            <div className="small text-secondary">{label}</div>
          </div></div>
        </div>
      ))}
    </div>
  );
}

/** Status dropdown and host/asset search box. */
function PqcFilters({ status, searchInput, onStatus, onSearch }: {
  status: string;
  searchInput: string;
  onStatus: (value: string) => void;
  onSearch: (value: string) => void;
}) {
  return (
  <div className="d-flex flex-wrap gap-2 mb-2">
    <label className="form-label mb-0">Status
      <select className="form-select form-select-sm" value={status} onChange={(event) => onStatus(event.target.value)}>
        <option value="">All</option>
        {PQC_STATUSES.map((key) => <option key={key} value={key}>{PQC_STATUS[key].label}</option>)}
      </select>
    </label>
    <label className="form-label mb-0">Host or asset
      <input className="form-control form-control-sm" value={searchInput} maxLength={200} onChange={(event) => onSearch(event.target.value)} />
    </label>
  </div>
  );
}

/** Today's endpoint view: summary cards, filters and the paged observation table. */
export default function PqcEndpointsTab({ summary, summaryError, refresh, assetId }: {
  summary: PqcSummary | null;
  summaryError: PqcLoadError | null;
  refresh: number;
  assetId: number | null;
}) {
  const [result, setResult] = useState<PqcPage | null>(null);
  const [page, setPage] = useState(0);
  const [status, setStatus] = useState('');
  const { searchInput, setSearchInput, search } = useDebouncedSearch(() => setPage(0));
  const [listError, setError] = useState<PqcLoadError | null>(null);
  const error = listError ?? summaryError;

  useEffect(() => {
    let active = true;
    setResult(null);
    setError(null);
    getPqcObservations({ page, size: PQC_DEFAULT_PAGE_SIZE, status, search, assetId })
      .then((value) => { if (active) setResult(value); })
      .catch((reason) => { if (active) setError(describeError(reason)); });
    return () => { active = false; };
  }, [page, status, search, assetId, refresh]);

  return (
    <>
      <details className="mb-3">
        <summary>What do the statuses mean?</summary>
        <ul className="small mt-2">
          {PQC_STATUSES.map((key) => (
            <li key={key}><strong>{PQC_STATUS[key].label}</strong> ({key}): {PQC_STATUS[key].description}</li>
          ))}
        </ul>
        <p className="small text-secondary">
          Results come from <code>secman-web-check</code> (<code>--pqc-only</code> or security scans) uploaded via direct import.
        </p>
      </details>

      {error && <div className="alert alert-danger" role="alert">{error.message}</div>}

      {summary && (
        <>
          <PqcCards summary={summary} />
          <p className="small text-secondary">Last observed: {formatServerDateTime(summary.lastObservedAt, undefined, 'Never')}</p>
        </>
      )}

      {!error?.forbidden && (
        <>
          <PqcFilters status={status} searchInput={searchInput} onStatus={(value) => { setStatus(value); setPage(0); }} onSearch={setSearchInput} />

          {!result && !error ? <p role="status">Loading PQC observations…</p> : result && (
            <>
              <PqcTable rows={result.content} />
              <Pagination currentPage={page} totalPages={result.totalPages} totalElements={result.totalElements} pageSize={PQC_DEFAULT_PAGE_SIZE} onPageChange={setPage} />
            </>
          )}
        </>
      )}
    </>
  );
}
