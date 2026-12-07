import React, { useState } from 'react';
import { ismsApi } from '../../services/ismsService';
import type { AiReviewDto, DocumentVersionDto } from '../../services/ismsService';
import { Field, Flash, FormFooter, LoadState, Modal, useAction, useLoad } from './IsmsShared';
import { aiUsable, canRaiseGapAction, severityBadge, verdictBadge } from './ismsAiLogic';
import { humanize } from './ismsLogic';

/** Modal that starts an AI review of one version; the job runs in the background, results show in the reviews panel. */
export function AiReviewStartModal({ documentId, version, onClose, onStarted }: {
  documentId: number; version: DocumentVersionDto; onClose: () => void; onStarted: () => void;
}) {
  const status = useLoad(() => ismsApi.aiStatus(), []);
  const [focus, setFocus] = useState('');
  const act = useAction();
  const usable = aiUsable(status.data);
  const start = async () => {
    if (await act.run(() => ismsApi.aiReviewVersion(documentId, version.id, focus.trim() || undefined))) { onStarted(); onClose(); }
  };
  return (
    <Modal title={`AI review of version ${version.versionLabel}`} onClose={onClose}
      footer={<FormFooter onCancel={onClose} onSave={start} saving={act.busy} saveLabel="Start review" disabled={!usable} />}>
      <Flash error={act.error} />
      {status.data && !usable && <div className="alert alert-secondary small">AI assistance is not enabled or configured (SECMAN_ISMS_AI_ENABLED, OPENROUTER_API_KEY).</div>}
      <div className="small text-muted mb-2">The file content is sent to an external AI provider. The result is advisory and needs human judgement.</div>
      <Field help="Aspects the AI review should pay special attention to." label="Focus (optional, max 2000 characters)">
        <textarea className="form-control" rows={3} maxLength={2000} value={focus} onChange={(e) => setFocus(e.target.value)} />
      </Field>
    </Modal>
  );
}

/** Gap table of one review; all text is rendered as plain text, never as HTML. */
function GapsTable({ review, busy, onRaise }: { review: AiReviewDto; busy: boolean; onRaise: (index: number) => void }) {
  if (review.gaps.length === 0) return <div className="small text-muted">No gaps reported.</div>;
  return (
    <table className="table table-sm small align-middle">
      <thead><tr><th>Severity</th><th>Clause</th><th>Finding</th><th>Recommendation</th><th></th></tr></thead>
      <tbody>
        {review.gaps.map((gap, index) => (
          <tr key={index}>
            <td><span className={`badge ${severityBadge(gap.severity)}`}>{humanize(gap.severity)}</span></td>
            <td>{gap.clause ?? '-'}</td><td>{gap.finding}</td><td>{gap.recommendation}</td>
            <td>{canRaiseGapAction(gap)
              ? <button className="btn btn-outline-primary btn-sm text-nowrap" disabled={busy} onClick={() => onRaise(index)}>Raise corrective action</button>
              : <span className="text-muted text-nowrap">CAPA #{gap.correctiveActionId}</span>}</td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}

/** One review: score, verdict, summary, strengths and gaps. */
function ReviewCard({ review, busy, onRaise }: { review: AiReviewDto; busy: boolean; onRaise: (index: number) => void }) {
  return (
    <div className="border rounded p-2 mb-2">
      <div className="d-flex flex-wrap gap-2 align-items-center mb-1">
        <strong>Version {review.versionLabel ?? `#${review.versionId}`}</strong>
        <span className="badge bg-dark">{review.score} / 100</span>
        <span className={`badge ${verdictBadge(review.verdict)}`}>{humanize(review.verdict)}</span>
        <span className="small text-muted ms-auto">{review.createdAt.slice(0, 10)} by {review.requestedBy ?? '-'}, {review.model ?? 'model unknown'}</span>
      </div>
      <p className="small mb-1" style={{ whiteSpace: 'pre-wrap' }}>{review.summary}</p>
      {review.strengths.length > 0 && <ul className="small mb-2">{review.strengths.map((s, i) => <li key={i}>{s}</li>)}</ul>}
      <GapsTable review={review} busy={busy} onRaise={onRaise} />
    </div>
  );
}

/** AI reviews of every version of a document, newest first; `refreshKey` reloads after a new job was started. */
export function AiReviewsPanel({ documentId, refreshKey }: { documentId: number; refreshKey: number }) {
  const state = useLoad(() => ismsApi.aiDocumentReviews(documentId), [documentId, refreshKey]);
  const [notice, setNotice] = useState<string | null>(null);
  const act = useAction(state.reload);
  const raise = async (review: AiReviewDto, index: number) => {
    if (await act.run(() => ismsApi.aiRaiseGapAction(review.id, index))) setNotice('Corrective action raised.');
  };
  return (
    <div className="mt-3">
      <h6>AI reviews <span className="badge bg-warning text-dark ms-1">advisory</span></h6>
      <LoadState state={state} />
      <Flash error={act.error} success={notice} onClose={() => { act.setError(null); setNotice(null); }} />
      {state.data && state.data.length === 0 && <div className="small text-muted">No AI review yet. Start one from a version above. Jobs finish in the background; reopen this panel to see the result.</div>}
      {state.data?.map((review) => <ReviewCard key={review.id} review={review} busy={act.busy} onRaise={(index) => raise(review, index)} />)}
      <button className="btn btn-link btn-sm p-0" onClick={state.reload}>Refresh</button>
    </div>
  );
}
