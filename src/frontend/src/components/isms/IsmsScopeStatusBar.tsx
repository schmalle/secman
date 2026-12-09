import React, { useState } from 'react';
import DOMPurify from 'dompurify';
import { ismsApi } from '../../services/ismsService';
import { ismsScopeApi } from '../../services/ismsScopeService';
import type { ScopePreview } from '../../services/ismsScopeService';
import { countFindings } from './ismsScopeConfig';
import { Flash, useAction } from './IsmsShared';

/**
 * Readiness bar of the scope document: runs the check, shows the escaped preview, downloads the
 * draft and approves. Approval is refused by the server while a blocker is open; the button only
 * mirrors that rule for convenience.
 */
export default function IsmsScopeStatusBar({ onApproved }: { onApproved: () => void }) {
  const [preview, setPreview] = useState<ScopePreview | null>(null);
  const [showHtml, setShowHtml] = useState(false);
  const [decision, setDecision] = useState('');
  const [comment, setComment] = useState('');
  const [notice, setNotice] = useState<string | null>(null);
  const act = useAction();
  const check = () => act.run(async () => { setPreview(await ismsScopeApi.preview()); });
  const approve = async () => {
    if (!window.confirm('Approve the scope document? It is filed as ISMS-REC-01 and a new version is stored.')) return;
    if (await act.run(() => ismsApi.approveScope(decision, comment))) {
      setNotice('Scope approved and filed as ISMS-REC-01. If you also made the last edit, another user has to approve the document under Policies & Documents.');
      setPreview(null);
      onApproved();
    }
  };
  const counts = preview ? countFindings(preview.findings) : null;
  return (
    <div className="card mb-3">
      <div className="card-body">
        <div className="d-flex flex-wrap gap-2 align-items-center">
          <button className="btn btn-outline-primary btn-sm" onClick={check} disabled={act.busy} title="Checks the document for open items and shows a preview.">Check and preview</button>
          <button className="btn btn-outline-secondary btn-sm" onClick={() => act.run(() => ismsApi.downloadScopeDraft())} disabled={act.busy} title="Downloads the current state as a Word file marked as a draft.">Download draft (.docx)</button>
          <button className="btn btn-outline-secondary btn-sm" disabled={act.busy} title="Starts the AI review of the filed, approved scope document. The result appears under AI assistance."
            onClick={async () => { if (await act.run(() => ismsScopeApi.reviewFiledDocument())) setNotice('AI review started. Follow it under AI assistance.'); }}>AI review of filed document</button>
          {counts && <span className={`badge ${counts.blockers ? 'text-bg-danger' : 'text-bg-success'}`}>{counts.blockers} blockers</span>}
          {counts && <span className="badge text-bg-warning">{counts.warnings} warnings</span>}
        </div>
        <Flash error={act.error} success={notice} onClose={() => { setNotice(null); act.setError(null); }} />
        {preview && (
          <>
            <ul className="small mt-3 mb-2">
              {preview.findings.map((f, i) => <li key={i}><span className={f.severity === 'BLOCKER' ? 'text-danger fw-semibold' : 'text-muted'}>{f.severity}</span> {f.section}: {f.message}</li>)}
              {preview.findings.length === 0 && <li>No findings.</li>}
            </ul>
            <div className="row g-2 align-items-end mb-2">
              <div className="col-md-4"><input className="form-control form-control-sm" title="Decision text recorded in the version history, for example the board decision." placeholder="Decision (optional)" maxLength={200} value={decision} onChange={(e) => setDecision(e.target.value)} /></div>
              <div className="col-md-5"><input className="form-control form-control-sm" title="Comment recorded in the version history." placeholder="Comment (optional)" maxLength={2000} value={comment} onChange={(e) => setComment(e.target.value)} /></div>
              <div className="col-md-3 d-flex gap-2">
                <button className="btn btn-success btn-sm" onClick={approve} disabled={act.busy || !preview.approvable} title="Blocked while a blocker is open. The approver must not be the last editor for the document to become APPROVED.">Approve</button>
                <button className="btn btn-link btn-sm" onClick={() => setShowHtml((v) => !v)} title="Shows or hides the document preview.">{showHtml ? 'Hide preview' : 'Show preview'}</button>
              </div>
            </div>
            {showHtml && <div className="border rounded p-3 small" dangerouslySetInnerHTML={{ __html: DOMPurify.sanitize(preview.html) }} />}
          </>
        )}
      </div>
    </div>
  );
}
