import React, { useEffect, useState } from 'react';

import {
  AWS_IP_PAGE_SIZE,
  AWS_IP_STATES,
  buildAwsIpSearch,
  hasAwsIpFilters,
  isAwsAccountId,
  parseAwsIpLocation,
  type AwsIpCounts,
  type AwsIpLocation,
  type AwsPublicIpPage,
  type AwsPublicIpRow,
} from '../services/awsPublicIp';
import { AwsIpRequestError, exportAwsPublicIps, getAwsPublicIps } from '../services/awsPublicIpService';
import { scanStateLabel } from '../services/integrationPresentation';
import { isAdmin } from '../utils/auth';
import { formatServerDate, formatServerDateTime } from '../utils/dateUtils';
import { verdictBadgeClass, verdictLabel } from '../utils/pqcReadiness';
import Pagination from './Pagination';

const TILES: ReadonlyArray<readonly [keyof AwsIpCounts, string]> = [
  ['active', 'Active'], ['scannable', 'Scanned'], ['notScannable', 'NAT gateway, not scanned'], ['retired', 'Retired'],
];

type Patch = (patch: Partial<AwsIpLocation>) => void;

/** Filters live in the query string; the URL is read after mount to keep hydration stable. */
function useAwsIpLocation() {
  const [location, setLocation] = useState<AwsIpLocation | null>(null);
  useEffect(() => {
    const read = () => setLocation(parseAwsIpLocation(window.location.search));
    read();
    window.addEventListener('popstate', read);
    return () => window.removeEventListener('popstate', read);
  }, []);
  const patch: Patch = (change) => setLocation((current) => {
    if (!current) return current;
    const next = { ...current, page: 0, ...change };
    window.history.replaceState(null, '', `${window.location.pathname}${buildAwsIpSearch(next)}`);
    return next;
  });
  return { location, patch };
}

/** A text filter that applies 300 ms after typing and follows back/forward navigation. */
function TextFilter({ label, value, maxLength, accepts, onApply, hint }: {
  label: string;
  value: string;
  maxLength: number;
  accepts?: (text: string) => boolean;
  onApply: (text: string) => void;
  hint?: string;
}) {
  const [draft, setDraft] = useState(value);
  useEffect(() => setDraft(value), [value]);
  useEffect(() => {
    const text = draft.trim();
    if (text === value || (text && accepts && !accepts(text))) return;
    const timer = setTimeout(() => onApply(text), 300);
    return () => clearTimeout(timer);
  }, [draft]);
  return (
    <label className="form-label mb-0">{label}
      <input className="form-control form-control-sm" value={draft} maxLength={maxLength} placeholder={hint}
        onChange={(event) => setDraft(event.target.value)} />
    </label>
  );
}

/** The four filters kept in the URL. */
function Filters({ location, patch }: { location: AwsIpLocation; patch: Patch }) {
  return (
    <>
      <label className="form-label mb-0">State
        <select className="form-select form-select-sm" value={location.state}
          onChange={(event) => patch({ state: event.target.value as AwsIpLocation['state'] })}>
          {AWS_IP_STATES.map(([key, label]) => <option key={key} value={key}>{label}</option>)}
        </select>
      </label>
      <label className="form-label mb-0">Scanning
        <select className="form-select form-select-sm" value={location.scannable}
          onChange={(event) => patch({ scannable: event.target.value as AwsIpLocation['scannable'] })}>
          <option value="">All</option>
          <option value="true">Scanned</option>
          <option value="false">NAT gateway, not scanned</option>
        </select>
      </label>
      <TextFilter label="AWS account" value={location.accountId} maxLength={12} hint="12 digits"
        accepts={isAwsAccountId} onApply={(accountId) => patch({ accountId })} />
      <TextFilter label="Search" value={location.search} maxLength={200} hint="Address, owner or account"
        onApply={(search) => patch({ search })} />
    </>
  );
}

/** Excel download of all rows matching the filters. */
function ExportButton({ location }: { location: AwsIpLocation }) {
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState(false);
  const run = () => {
    setBusy(true);
    setFailed(false);
    exportAwsPublicIps(location)
      .catch(() => setFailed(true))
      .finally(() => setBusy(false));
  };
  return (
    <div className="d-flex flex-wrap align-items-center gap-2">
      <button type="button" className="btn btn-outline-success btn-sm" disabled={busy} onClick={run}>
        {busy ? 'Exporting…' : 'Export to Excel'}
      </button>
      {failed && <span className="text-danger small" role="alert">Export failed. Please try again.</span>}
    </div>
  );
}

/** Why an address is not scanned, or how its recurring scan stands. */
function ScanCell({ row }: { row: AwsPublicIpRow }) {
  if (row.retiredAt) return <span className="badge text-bg-dark">Retired {formatServerDate(row.retiredAt)}</span>;
  if (!row.scannable) return <span className="badge text-bg-secondary">NAT gateway, not scanned</span>;
  const state = row.scanState ? scanStateLabel(row.scanState) : null;
  return (
    <>
      {state ? <span className={`badge ${state.badge}`}>{state.label}</span> : '—'}
      {row.lastScanAt && <div className="small text-secondary">{formatServerDateTime(row.lastScanAt)}</div>}
    </>
  );
}

/** The other asset with this address, linked only while its page exists. */
function ServerCell({ row }: { row: AwsPublicIpRow }) {
  if (!row.serverAssetId) return <>—</>;
  const name = row.serverName || `Asset ${row.serverAssetId}`;
  return row.serverCurrent ? <a href={`/assets/${row.serverAssetId}`}>{name}</a> : <>{name}</>;
}

/** One row per address. */
function AddressTable({ rows }: { rows: AwsPublicIpRow[] }) {
  return (
    <div className="table-responsive">
      <table className="table table-striped align-middle">
        <thead>
          <tr>
            <th>Address</th><th>AWS account</th><th>Owner</th><th>Scan</th><th>PQC verdict</th>
            <th>Matching server</th><th>Last imported</th>
          </tr>
        </thead>
        <tbody>
          {rows.map((row) => (
            <tr key={row.id}>
              <td className="text-break">
                {row.assetCurrent ? <a href={`/assets/${row.assetId}`}>{row.ip}</a> : row.ip}
                {row.label && <div className="small text-secondary">{row.label}</div>}
              </td>
              <td>{row.accountId}</td>
              <td className="text-break">{row.owner || '—'}</td>
              <td><ScanCell row={row} /></td>
              <td>
                {row.pqcVerdict
                  ? <span className={`badge ${verdictBadgeClass(row.pqcVerdict)}`}>{verdictLabel(row.pqcVerdict)}</span>
                  : '—'}
              </td>
              <td className="text-break">
                <ServerCell row={row} />
              </td>
              <td>{formatServerDateTime(row.lastImportedAt)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

/** Tells filtered-out apart from nothing imported. */
function EmptyState({ filtered, admin }: { filtered: boolean; admin: boolean }) {
  if (filtered) return <div className="alert alert-info">No addresses match these filters.</div>;
  return (
    <div className="alert alert-info">
      No active addresses in your asset scope.{' '}
      {admin && <a href="/import?type=aws-public-ips">Import AWS public IPs</a>}
    </div>
  );
}

function Results({ data, location, patch, admin }: {
  data: AwsPublicIpPage;
  location: AwsIpLocation;
  patch: Patch;
  admin: boolean;
}) {
  if (!data.content.length) {
    return (
      <>
        <EmptyState filtered={hasAwsIpFilters(location)} admin={admin} />
        {location.page > 0 && (
          <button type="button" className="btn btn-sm btn-outline-secondary" onClick={() => patch({ page: 0 })}>First page</button>
        )}
      </>
    );
  }
  return (
    <>
      <AddressTable rows={data.content} />
      <Pagination currentPage={location.page} totalPages={data.totalPages} totalElements={data.totalElements}
        pageSize={AWS_IP_PAGE_SIZE} onPageChange={(page) => patch({ page })} />
    </>
  );
}

/** The register of imported AWS public IPs. */
export default function AwsPublicIps() {
  const { location, patch } = useAwsIpLocation();
  const [data, setData] = useState<AwsPublicIpPage | null>(null);
  const [error, setError] = useState<{ message: string; forbidden: boolean } | null>(null);
  const [loading, setLoading] = useState(true);
  const [admin, setAdmin] = useState(false);
  useEffect(() => setAdmin(isAdmin()), []);

  useEffect(() => {
    if (!location) return;
    let active = true;
    setLoading(true);
    setError(null);
    getAwsPublicIps(location)
      .then((value) => { if (active) setData(value); })
      .catch((reason) => {
        if (!active) return;
        setData(null);
        setError(reason instanceof AwsIpRequestError
          ? { message: reason.message, forbidden: reason.status === 403 }
          : { message: 'Could not load the addresses. Please try again.', forbidden: false });
      })
      .finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  }, [location]);

  return (
    <div className="container-fluid py-3">
      <h1 className="h3">Internet-facing addresses</h1>
      <p className="text-secondary">
        AWS public IPs from imported files. This is a register, not proof that an address answered.
        Links open only for assets seen in the last 24 hours.
      </p>
      {error && <div className="alert alert-danger" role="alert">{error.message}</div>}
      {!error?.forbidden && location && (
        <>
          {data && (
            <div className="row row-cols-2 row-cols-md-4 g-3 mb-3">
              {TILES.map(([key, label]) => (
                <div className="col" key={key}>
                  <div className="card h-100">
                    <div className="card-body">
                      <div className="fs-3 fw-semibold">{data.counts[key] ?? 0}</div>
                      <div className="small">{label}</div>
                    </div>
                  </div>
                </div>
              ))}
            </div>
          )}
          <div className="d-flex flex-wrap justify-content-between align-items-end gap-2 mb-2">
            <div className="d-flex flex-wrap align-items-end gap-2"><Filters location={location} patch={patch} /></div>
            <ExportButton location={location} />
          </div>
        </>
      )}
      {loading && !error && <p role="status">Loading addresses…</p>}
      {!loading && data && location && <Results data={data} location={location} patch={patch} admin={admin} />}
    </div>
  );
}
