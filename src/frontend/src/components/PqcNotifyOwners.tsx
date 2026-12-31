import React, { useEffect, useRef, useState } from 'react';

import { PqcRequestError, sendPqcNotifications, type PqcSendResult } from '../services/pqcService';
import { notifyErrorMessage } from '../utils/pqcReadiness';

/** Preview or outcome of a run. */
function SendSummary({ result }: { result: PqcSendResult }) {
  return (
    <>
      {result.dryRun
        ? <p>{result.recipients.length ? 'Preview. Nothing has been sent yet.' : 'Nothing is due, so no mail would be sent.'}</p>
        : <p role="status">{result.status === 'SUCCESS' ? 'Done.' : 'Finished with failures.'} Sent: {result.emailsSent}, failed: {result.emailsFailed}.</p>}
      {result.recipients.length > 0 && (
        <table className="table table-sm">
          <thead><tr><th>Recipient</th><th>Assets</th>{!result.dryRun && <th>Result</th>}</tr></thead>
          <tbody>
            {result.recipients.map((recipient) => (
              <tr key={recipient.email}>
                <td>{recipient.email}</td>
                <td>{recipient.assetCount}</td>
                {!result.dryRun && <td>{recipient.sent ? 'Sent' : recipient.failureReason || 'Failed'}</td>}
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {result.unmappedAssets.length > 0 && (
        <>
          <h6>Assets without a recipient (at most 50 shown)</h6>
          <ul className="small">{result.unmappedAssets.map((name, index) => <li key={index}>{name}</li>)}</ul>
        </>
      )}
    </>
  );
}

/** Modal shell around the preview, the send button and the result. */
function NotifyDialog({ busy, error, result, onSend, onClose }: {
  busy: boolean;
  error: string;
  result: PqcSendResult | null;
  onSend: () => void;
  onClose: () => void;
}) {
  const dialog = useRef<HTMLDivElement>(null);
  useEffect(() => { dialog.current?.focus(); }, [busy]);
  return (
    <div
      ref={dialog}
      className="modal show d-block"
      role="dialog"
      aria-modal="true"
      aria-labelledby="pqc-notify-title"
      tabIndex={-1}
      style={{ backgroundColor: 'var(--scand-overlay)' }}
      onKeyDown={(event) => { if (event.key === 'Escape' && !busy) onClose(); }}
    >
      <div className="modal-dialog modal-dialog-scrollable">
        <div className="modal-content">
          <div className="modal-header">
            <h5 className="modal-title" id="pqc-notify-title">Notify owners</h5>
            <button type="button" className="btn-close" aria-label="Close" disabled={busy} onClick={onClose}></button>
          </div>
          <div className="modal-body">
            {busy && <p role="status">Working…</p>}
            {error && <div className="alert alert-danger" role="alert">{error}</div>}
            {result && <SendSummary result={result} />}
          </div>
          <div className="modal-footer">
            <button type="button" className="btn btn-secondary" disabled={busy} onClick={onClose}>Close</button>
            {result?.dryRun && result.recipients.length > 0 && (
              <button type="button" className="btn btn-primary" disabled={busy} onClick={onSend}>Send mail</button>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}

/** ADMIN action: preview first (dry run), then a separate click sends. */
export default function PqcNotifyOwners() {
  const [open, setOpen] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [result, setResult] = useState<PqcSendResult | null>(null);

  const run = (dryRun: boolean) => {
    setOpen(true);
    setBusy(true);
    setError('');
    if (dryRun) setResult(null);
    sendPqcNotifications(dryRun)
      .then(setResult)
      .catch((reason) => {
        setResult(null);
        setError(notifyErrorMessage(reason instanceof PqcRequestError ? reason.status : undefined, !dryRun));
      })
      .finally(() => setBusy(false));
  };

  return (
    <>
      <button type="button" className="btn btn-outline-primary btn-sm" disabled={busy} onClick={() => run(true)}>
        Notify owners
      </button>
      {open && <NotifyDialog busy={busy} error={error} result={result} onSend={() => run(false)} onClose={() => setOpen(false)} />}
    </>
  );
}
