import React, { useEffect, useRef, useState } from 'react';

import { AWS_IP_IMPORT_TILES, awsIpFileProblem, type AwsIpImportResult } from '../services/awsPublicIp';
import { AwsIpRequestError, importAwsPublicIps } from '../services/awsPublicIpService';

const FAILED = 'Could not import the file. Please try again.';

/** Rejected rows and warnings, so the file can be fixed at the source. */
function Issues({ result }: { result: AwsIpImportResult }) {
  if (!result.issues.length) return null;
  return (
    <>
      <h3 className="h6 mt-4">Errors and warnings</h3>
      {result.issuesTotal > result.issues.length && (
        <p className="small text-secondary">Showing {result.issues.length} of {result.issuesTotal}.</p>
      )}
      <div className="table-responsive">
        <table className="table table-sm table-striped align-middle">
          <thead><tr><th>Level</th><th>Line</th><th>Column</th><th>Problem</th><th>Value</th></tr></thead>
          <tbody>
            {result.issues.map((issue, index) => (
              <tr key={index}>
                <td>
                  <span className={`badge ${issue.level === 'ERROR' ? 'text-bg-danger' : 'text-bg-warning'}`}>
                    {issue.level === 'ERROR' ? 'Error' : 'Warning'}
                  </span>
                </td>
                <td>{issue.line ?? '—'}</td>
                <td>{issue.field || '—'}</td>
                <td>{issue.message}</td>
                <td className="text-break">{issue.value || '—'}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </>
  );
}

/** What the import writes per address. */
function Changes({ result }: { result: AwsIpImportResult }) {
  if (!result.changes.length) return <p className="mt-3">No addresses change.</p>;
  return (
    <>
      <h3 className="h6 mt-4">Changes</h3>
      {result.changesTotal > result.changes.length && (
        <p className="small text-secondary">Showing {result.changes.length} of {result.changesTotal}.</p>
      )}
      <div className="table-responsive">
        <table className="table table-sm table-striped align-middle">
          <thead><tr><th>Change</th><th>Address</th><th>AWS account</th><th>Owner</th><th>Label</th></tr></thead>
          <tbody>
            {result.changes.map((change, index) => (
              <tr key={index}>
                <td>{change.action.charAt(0) + change.action.slice(1).toLowerCase()}</td>
                <td className="text-break">{change.ip}</td>
                <td>
                  {change.accountId}
                  {change.previousAccountId && <div className="small text-secondary">was {change.previousAccountId}</div>}
                </td>
                <td className="text-break">{change.owner || '—'}</td>
                <td className="text-break">
                  {change.label || '—'}
                  {!change.scannable && <div><span className="badge text-bg-secondary">NAT gateway, not scanned</span></div>}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </>
  );
}

/** File size and one tile per outcome. */
function Summary({ result }: { result: AwsIpImportResult }) {
  return (
    <>
      <p className="small text-secondary mb-2">
        {result.rows} rows, {result.accounts} accounts, {result.addresses} addresses.
      </p>
      <div className="row row-cols-2 row-cols-md-4 row-cols-lg-6 g-2">
        {AWS_IP_IMPORT_TILES.map(([key, label]) => (
          <div className="col" key={key}>
            <div className="card h-100">
              <div className="card-body p-2">
                <div className="fs-4 fw-semibold">{result.counts[key] ?? 0}</div>
                <div className="small">{label}</div>
              </div>
            </div>
          </div>
        ))}
      </div>
    </>
  );
}

/** Preview or outcome of one file, with the button that writes it. */
function Outcome({ result, busy, onImport }: {
  result: AwsIpImportResult;
  busy: boolean;
  onImport: (allowMassRetire: boolean) => void;
}) {
  const [confirmed, setConfirmed] = useState(false);
  const heading = useRef<HTMLHeadingElement>(null);
  useEffect(() => {
    setConfirmed(false);
    heading.current?.focus();
  }, [result]);

  return (
    <section className="mt-4" aria-labelledby="aws-ip-result">
      <h2 className="h5" id="aws-ip-result" tabIndex={-1} ref={heading}>
        {result.applied ? 'Import done' : 'Preview, nothing is saved yet'}
      </h2>
      {result.applied && <p><a href="/aws-public-ips">View internet-facing addresses</a></p>}
      <Summary result={result} />
      {!result.applied && result.blocked && (
        <div className="alert alert-warning mt-3">
          <p className="mb-2">
            <strong>Import blocked.</strong> {result.blockReason || 'This file would retire an unusually large share of addresses.'}{' '}
            Check that the file is complete.
          </p>
          <div className="form-check">
            <input className="form-check-input" type="checkbox" id="aws-ip-mass-retire" checked={confirmed}
              onChange={(event) => setConfirmed(event.target.checked)} />
            <label className="form-check-label" htmlFor="aws-ip-mass-retire">
              The file is complete. Retire the missing addresses.
            </label>
          </div>
        </div>
      )}
      {!result.applied && (
        <button type="button" className="btn btn-primary mt-3" disabled={busy || (result.blocked && !confirmed)}
          onClick={() => onImport(result.blocked)}>
          {busy ? 'Working…' : 'Import'}
        </button>
      )}
      <Issues result={result} />
      <Changes result={result} />
    </section>
  );
}

/** Import tab: choose a file, preview it, then write it. */
export default function AwsPublicIpImport() {
  const [file, setFile] = useState<File | null>(null);
  const [result, setResult] = useState<AwsIpImportResult | null>(null);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  const choose = (next: File | null) => {
    const problem = next ? awsIpFileProblem(next) : null;
    setResult(null);
    setError(problem ?? '');
    setFile(problem ? null : next);
  };

  const send = async (dryRun: boolean, allowMassRetire = false) => {
    if (!file) return;
    setBusy(true);
    setError('');
    try {
      setResult(await importAwsPublicIps(file, dryRun, allowMassRetire));
    } catch (reason) {
      // A failed apply leaves the preview stale, so it is dropped.
      setResult(null);
      setError(reason instanceof AwsIpRequestError ? reason.message : FAILED);
    } finally {
      setBusy(false);
    }
  };

  const status = busy ? 'Working…' : result ? (result.applied ? 'Import done.' : result.blocked ? 'Preview ready. Import blocked.' : 'Preview ready.') : '';

  return (
    <div>
      <p>
        CSV with the columns <code>Timestamp</code>, <code>Account ID</code>, <code>Elastic IP</code> and{' '}
        <code>Account Owner</code>. Maximum 5 MB. Addresses of a listed account that are missing from the file are retired.
      </p>
      <label className="form-label" htmlFor="aws-ip-file">CSV file</label>
      <input id="aws-ip-file" type="file" className="form-control" accept=".csv,text/csv" disabled={busy}
        onChange={(event) => choose(event.target.files?.[0] ?? null)} />
      <button type="button" className="btn btn-outline-primary mt-3" disabled={!file || busy} onClick={() => send(true)}>
        Preview
      </button>
      <p className="visually-hidden" aria-live="polite">{status}</p>
      {busy && <p className="mt-2" aria-hidden="true">Working…</p>}
      {error && <div className="alert alert-danger mt-3" role="alert">{error}</div>}
      {result && <Outcome result={result} busy={busy} onImport={(allow) => send(false, allow)} />}
    </div>
  );
}
