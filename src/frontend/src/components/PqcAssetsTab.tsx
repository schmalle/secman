import React, { useEffect, useState } from 'react';

import { exportPqcAssets, getPqcAssets, type PqcAsset, type PqcAssetPage, type PqcSummary } from '../services/pqcService';
import { formatServerDateTime } from '../utils/dateUtils';
import {
  PQC_DEFAULT_PAGE_SIZE,
  PQC_VERDICT,
  PQC_VERDICTS,
  ownerLabel,
  verdictBadgeClass,
  verdictLabel,
} from '../utils/pqcReadiness';
import Pagination from './Pagination';
import PqcNotifyOwners from './PqcNotifyOwners';
import { describeError, type PqcLoadError } from './pqcErrors';
import { useDebouncedSearch } from './useDebouncedSearch';

/** One tile per verdict; pressing it filters the table, pressing again clears the filter. */
function VerdictTiles({ counts, selected, onSelect }: {
  counts: Record<string, number>;
  selected: string;
  onSelect: (verdict: string) => void;
}) {
  return (
    <div className="row g-3 mb-3">
      {PQC_VERDICTS.map((key) => (
        <div className="col-6 col-md-3" key={key}>
          <button
            type="button"
            className={`card h-100 w-100 text-start ${selected === key ? 'border-primary border-2' : ''}`}
            aria-pressed={selected === key}
            onClick={() => onSelect(selected === key ? '' : key)}
          >
            <span className="card-body d-block">
              <span className="d-block fs-3 fw-semibold">{counts[key] ?? 0}</span>
              <span className={`badge ${PQC_VERDICT[key].badgeClass}`}>{PQC_VERDICT[key].label}</span>
            </span>
          </button>
        </div>
      ))}
    </div>
  );
}

/** The asset table; an asset outside the 24-hour inventory has no detail page, so no link. */
function AssetTable({ rows }: { rows: PqcAsset[] }) {
  return (
    <div className="table-responsive">
      <table className="table table-striped align-middle">
        <thead>
          <tr>
            <th>Asset</th><th>Owner</th><th>AWS account</th><th>Verdict</th>
            <th>Affected / total endpoints</th><th>Last observed</th>
          </tr>
        </thead>
        <tbody>
          {rows.map((row) => (
            <tr key={row.assetId}>
              <td>
                {row.current
                  ? <a href={`/assets/${row.assetId}`}>{row.assetName}</a>
                  : <>{row.assetName}<div className="small text-secondary">not seen in the last 24 h</div></>}
              </td>
              <td>{ownerLabel(row.owner)}</td>
              <td>{row.cloudAccountId || '—'}</td>
              <td><span className={`badge ${verdictBadgeClass(row.verdict)}`}>{verdictLabel(row.verdict)}</span></td>
              <td>{row.affectedEndpointCount} / {row.endpointCount}</td>
              <td>{formatServerDateTime(row.lastObservedAt)}</td>
            </tr>
          ))}
          {!rows.length && <tr><td colSpan={6}>No scanned assets match in your asset scope.</td></tr>}
        </tbody>
      </table>
    </div>
  );
}

/** Excel download of all rows matching the current filters. */
function ExportButton({ verdict, search }: { verdict: string; search: string }) {
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState(false);
  const run = () => {
    setBusy(true);
    setFailed(false);
    exportPqcAssets({ verdict, search })
      .catch(() => setFailed(true))
      .finally(() => setBusy(false));
  };
  return (
    <>
      <button type="button" className="btn btn-outline-success btn-sm" disabled={busy} onClick={run}>
        {busy ? 'Exporting…' : 'Export to Excel'}
      </button>
      {failed && <span className="text-danger small" role="alert">Export failed. Please try again.</span>}
    </>
  );
}

/** Verdict per scanned asset: tiles, search, export and the paged table. */
export default function PqcAssetsTab({ summary, summaryError, refresh, isAdmin }: {
  summary: PqcSummary | null;
  summaryError: PqcLoadError | null;
  refresh: number;
  isAdmin: boolean;
}) {
  const [result, setResult] = useState<PqcAssetPage | null>(null);
  const [page, setPage] = useState(0);
  const [verdict, setVerdict] = useState('');
  const { searchInput, setSearchInput, search } = useDebouncedSearch(() => setPage(0));
  const [listError, setError] = useState<PqcLoadError | null>(null);
  const error = listError ?? summaryError;

  useEffect(() => {
    let active = true;
    setResult(null);
    setError(null);
    getPqcAssets({ page, size: PQC_DEFAULT_PAGE_SIZE, verdict, search })
      .then((value) => { if (active) setResult(value); })
      .catch((reason) => { if (active) setError(describeError(reason)); });
    return () => { active = false; };
  }, [page, verdict, search, refresh]);

  return (
    <>
      <p className="small text-secondary">
        The verdict covers the TLS key exchange only, not certificates, SSH, stored data or the application.
        Assets that were never scanned are not listed and are not counted as ready.
      </p>
      {error && <div className="alert alert-danger" role="alert">{error.message}</div>}
      {summary && (
        <VerdictTiles counts={summary.assetsByVerdict ?? {}} selected={verdict} onSelect={(value) => { setVerdict(value); setPage(0); }} />
      )}
      {!error?.forbidden && (
        <>
          <div className="d-flex flex-wrap justify-content-between align-items-end gap-2 mb-2">
            <label className="form-label mb-0">Asset name
              <input className="form-control form-control-sm" value={searchInput} maxLength={200} onChange={(event) => setSearchInput(event.target.value)} />
            </label>
            <div className="d-flex flex-wrap align-items-center gap-2">
              <ExportButton verdict={verdict} search={search} />
              {isAdmin && <PqcNotifyOwners />}
            </div>
          </div>
          {!result && !error ? <p role="status">Loading assets…</p> : result && (
            <>
              <AssetTable rows={result.content} />
              <Pagination currentPage={page} totalPages={result.totalPages} totalElements={result.totalElements} pageSize={PQC_DEFAULT_PAGE_SIZE} onPageChange={setPage} />
            </>
          )}
        </>
      )}
    </>
  );
}
