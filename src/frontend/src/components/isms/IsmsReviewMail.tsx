import React, { useState } from 'react';
import { ismsApi } from '../../services/ismsService';
import type { ReviewDecision, ReviewEmailResult, ReviewParticipantDto } from '../../services/ismsService';
import { getUser } from '../../utils/auth';
import { Field, Flash, FormFooter, LoadState, Modal, StatusBadge, emptyToNull, useAction, useLoad } from './IsmsShared';
import { canRespond, deliveryLabel, mailKindForStatus, toggleId } from './ismsAiLogic';

/** Per-recipient outcome after a send. */
function SendResult({ result }: { result: ReviewEmailResult }) {
  return (
    <div className="mt-3">
      <div className="fw-semibold small">Sent: {result.sent}, failed: {result.failed}</div>
      <ul className="small mb-0">
        {result.recipients.map((r) => <li key={r.userId}>{r.username}: {r.delivered ? 'sent' : <span className="text-danger">failed</span>}</li>)}
      </ul>
    </div>
  );
}

/** Checklist of ISMS managers; an unchecked box removes the person from the send. */
function RecipientList({ recipients, selected, onToggle }: {
  recipients: Array<{ userId: number; username: string; email: string }>; selected: number[]; onToggle: (id: number) => void;
}) {
  return (
    <Field help="ISMS managers who receive the mail." label={`Recipients (${selected.length} of ${recipients.length})`}>
      <div className="border rounded p-2" style={{ maxHeight: '180px', overflow: 'auto' }}>
        {recipients.length === 0 && <div className="small text-muted">No ISMS manager with an email address.</div>}
        {recipients.map((r) => (
          <div className="form-check" key={r.userId}>
            <input className="form-check-input" type="checkbox" id={`rcpt-${r.userId}`} checked={selected.includes(r.userId)} onChange={() => onToggle(r.userId)} />
            <label className="form-check-label small" htmlFor={`rcpt-${r.userId}`}>{r.username} <span className="text-muted">{r.email}</span></label>
          </div>
        ))}
      </div>
    </Field>
  );
}

/** Send-by-email modal: invitation while the review is a DRAFT, minutes once it is FINAL. */
export function SendEmailModal({ reviewId, status, onClose, onSent }: { reviewId: number; status: string; onClose: () => void; onSent: () => void }) {
  const kind = mailKindForStatus(status);
  const recipients = useLoad(() => ismsApi.listReviewRecipients(), []);
  const [chosen, setChosen] = useState<number[] | null>(null);
  const [message, setMessage] = useState('');
  const [due, setDue] = useState('');
  const [result, setResult] = useState<ReviewEmailResult | null>(null);
  const act = useAction(onSent);
  // Default to everyone until the user touches the checklist.
  const selected = chosen ?? (recipients.data ?? []).map((r) => r.userId);

  const send = async () => {
    const ok = await act.run(async () => setResult(await ismsApi.sendReviewEmail(reviewId, {
      kind, recipientUserIds: selected, message: emptyToNull(message) ?? undefined, responseDueDate: kind === 'INVITATION' ? emptyToNull(due) ?? undefined : undefined,
    })));
    return ok;
  };
  return (
    <Modal title={kind === 'INVITATION' ? 'Send invitation by email' : 'Send minutes by email'} onClose={onClose}
      footer={<FormFooter onCancel={onClose} onSave={send} saving={act.busy} saveLabel="Send" disabled={selected.length === 0 || result !== null} />}>
      <Flash error={act.error} />
      <LoadState state={recipients} />
      {recipients.data && <RecipientList recipients={recipients.data} selected={selected} onToggle={(id) => setChosen(toggleId(selected, id))} />}
      <Field help="Text added to the mail." label="Personal message (optional, max 4000 characters)"><textarea className="form-control" rows={3} maxLength={4000} value={message} onChange={(e) => setMessage(e.target.value)} /></Field>
      {kind === 'INVITATION' && <Field help="Date by which recipients are asked to respond." label="Response due date (optional)"><input type="date" className="form-control form-control-sm" value={due} onChange={(e) => setDue(e.target.value)} /></Field>}
      {result && <SendResult result={result} />}
    </Modal>
  );
}

/** Acknowledge / request-changes form; the server re-checks that the caller is an invited manager. */
function ResponseForm({ reviewId, mine, onDone }: { reviewId: number; mine: ReviewParticipantDto | undefined; onDone: () => void }) {
  const [comment, setComment] = useState(mine?.comment ?? '');
  const act = useAction(onDone);
  const answer = (decision: ReviewDecision) => act.run(() => ismsApi.respondToReview(reviewId, decision, emptyToNull(comment) ?? undefined));
  return (
    <div className="border rounded p-2 mb-3">
      <div className="fw-semibold small mb-1">Your response{mine?.decision && <> (current: <StatusBadge value={mine.decision} />)</>}</div>
      <Flash error={act.error} />
      <textarea title="Explain your answer, or say which changes you want." className="form-control form-control-sm mb-2" rows={2} maxLength={2000} placeholder="Comment (optional)" value={comment} onChange={(e) => setComment(e.target.value)} />
      <button className="btn btn-success btn-sm me-2" disabled={act.busy} onClick={() => answer('ACKNOWLEDGED')}>Acknowledge</button>
      <button className="btn btn-outline-warning btn-sm" disabled={act.busy} onClick={() => answer('CHANGES_REQUESTED')}>Request changes</button>
    </div>
  );
}

/** Participant table: delivery status, decision and comment (plain text). */
function ParticipantsTable({ participants }: { participants: ReviewParticipantDto[] }) {
  if (participants.length === 0) return <div className="small text-muted mb-3">Nobody has been invited yet.</div>;
  return (
    <table className="table table-sm small align-middle">
      <thead><tr><th>Participant</th><th>Mail</th><th>Decision</th><th>Comment</th></tr></thead>
      <tbody>
        {participants.map((p) => (
          <tr key={p.userId}>
            <td>{p.username}</td><td>{deliveryLabel(p.delivered, p.lastMailKind)}</td>
            <td>{p.decision ? <StatusBadge value={p.decision} /> : <span className="text-muted">Pending</span>}</td>
            <td style={{ whiteSpace: 'pre-wrap' }}>{p.comment ?? ''}</td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}

/** Participants and, for an invited manager of a DRAFT review, the response form. `refreshKey` reloads after a send. */
export function ParticipantsPanel({ reviewId, status, refreshKey }: { reviewId: number; status: string; refreshKey: number }) {
  const state = useLoad(() => ismsApi.listReviewParticipants(reviewId), [reviewId, refreshKey]);
  const user = getUser();
  const list = state.data ?? [];
  const mine = list.find((p) => p.userId === user?.id);
  return (
    <div className="mt-3">
      <h6>Participants</h6>
      <LoadState state={state} />
      {state.data && <ParticipantsTable participants={list} />}
      {state.data && canRespond(status, list, user?.id, user?.roles) && <ResponseForm reviewId={reviewId} mine={mine} onDone={state.reload} />}
    </div>
  );
}
