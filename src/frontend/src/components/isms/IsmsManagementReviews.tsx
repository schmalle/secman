import React, { useEffect, useState } from 'react';
import { ismsApi } from '../../services/ismsService';
import type { ManagementReviewDto, ManagementReviewRequest, ReviewActionRequest } from '../../services/ismsService';
import { Field, Flash, FormFooter, IsmsPage, LoadState, Modal, Pager, StatusBadge, emptyToNull, useAction, useLoad, OwnerSelect } from './IsmsShared';
import { SendEmailModal, ParticipantsPanel } from './IsmsReviewMail';
import { parseReviewParam } from './ismsAiLogic';
import { flattenSnapshot, isDraftReview, safeParseJson } from './ismsLogic';

const SIZE = 25;
const blank: ManagementReviewRequest = { title: '', reviewDate: null, attendees: '', discussion: '', decisions: '' };
const blankAction: ReviewActionRequest = { title: '', description: '', owner: '', dueDate: null };

/** Inputs are rendered as plain text rows; the snapshot is never injected as HTML. */
function Snapshot({ text }: { text: string | null }) {
  const parsed = safeParseJson(text);
  if (parsed === null) return <div className="text-muted small">No inputs snapshot available.</div>;
  const rows = flattenSnapshot(parsed);
  return (
    <table className="table table-sm small mb-0">
      <tbody>{rows.map((row) => <tr key={row.label}><td className="text-muted">{row.label}</td><td>{row.value}</td></tr>)}</tbody>
    </table>
  );
}

/** Editable review fields; every input is disabled once the review is final. */
function ReviewFields({ current, draft, set }: { current: ManagementReviewRequest; draft: boolean; set: (patch: Partial<ManagementReviewRequest>) => void }) {
  return (
    <>
      <div className="row">
        <Field help="Name of the review, or of the follow-up action when you add one." className="col-md-6 mb-3" label="Title"><input className="form-control form-control-sm" disabled={!draft} value={current.title} onChange={(e) => set({ title: e.target.value })} /></Field>
        <Field help="Day the management review takes place." className="col-md-3 mb-3" label="Review date"><input type="date" className="form-control form-control-sm" disabled={!draft} value={current.reviewDate ?? ''} onChange={(e) => set({ reviewDate: emptyToNull(e.target.value) })} /></Field>
        <Field help="Who took part." className="col-md-3 mb-3" label="Attendees"><input className="form-control form-control-sm" disabled={!draft} value={current.attendees} onChange={(e) => set({ attendees: e.target.value })} /></Field>
      </div>
      <Field help="What was discussed about the review inputs." label="Discussion"><textarea className="form-control" rows={4} disabled={!draft} value={current.discussion} onChange={(e) => set({ discussion: e.target.value })} /></Field>
      <Field help="Decisions on improvements, changes to the ISMS and resources. Required before finalising." label="Decisions (required to finalize)"><textarea className="form-control" rows={4} disabled={!draft} value={current.decisions} onChange={(e) => set({ decisions: e.target.value })} /></Field>
    </>
  );
}

/** Form for an improvement action raised from a review; the parent owns the draft and the save call. */
function ReviewActionModal({ action, setAction, error, busy, onSave, onClose }: {
  action: ReviewActionRequest; setAction: (next: ReviewActionRequest) => void; error: string | null; busy: boolean; onSave: () => void; onClose: () => void;
}) {
  return (
    <Modal title="Add improvement action" onClose={onClose}
      footer={<FormFooter onCancel={onClose} onSave={onSave} saving={busy} saveLabel="Create" disabled={!action.title.trim()} />}>
      <Flash error={error} />
      <Field help="Name of the review, or of the follow-up action when you add one." label="Title"><input className="form-control" value={action.title} onChange={(e) => setAction({ ...action, title: e.target.value })} /></Field>
      <Field help="What has to be done." label="Description"><textarea className="form-control" rows={3} value={action.description} onChange={(e) => setAction({ ...action, description: e.target.value })} /></Field>
      <div className="row">
        <Field help="Person responsible for the action." className="col-md-6 mb-3" label="Owner"><OwnerSelect value={action.owner} onChange={(owner) => setAction({ ...action, owner })} /></Field>
        <Field help="When the action must be finished." className="col-md-6 mb-3" label="Due date"><input type="date" className="form-control form-control-sm" value={action.dueDate ?? ''} onChange={(e) => setAction({ ...action, dueDate: emptyToNull(e.target.value) })} /></Field>
      </div>
    </Modal>
  );
}

/** Status row with the draft-only buttons: refresh inputs, finalize (needs saved decisions) and add action. */
function ReviewToolbar({ review, busy, onRefresh, onFinalize, onAddAction, onEmail }: {
  review: ManagementReviewDto; busy: boolean; onRefresh: () => void; onFinalize: () => void; onAddAction: () => void; onEmail: () => void;
}) {
  const draft = isDraftReview(review.status);
  const hasDecisions = !!(review.decisions ?? '').trim();
  return (
    <div className="d-flex flex-wrap gap-2 align-items-center mb-3">
      <StatusBadge value={review.status} />
      {review.finalizedBy && <span className="small text-muted">Finalized by {review.finalizedBy} on {review.finalizedAt?.slice(0, 10)}</span>}
      <div className="ms-auto d-flex gap-2">
        {draft && <button className="btn btn-sm btn-outline-secondary" disabled={busy} onClick={onRefresh}>Refresh inputs</button>}
        {draft && <button className="btn btn-sm btn-success" disabled={busy || !hasDecisions} title={hasDecisions ? '' : 'Save decisions first'} onClick={onFinalize}>Finalize</button>}
        <button className="btn btn-sm btn-outline-primary" onClick={onAddAction}>Add action</button>
        <button className="btn btn-sm btn-outline-primary" onClick={onEmail}><i className="bi bi-envelope me-1"></i>Send by email</button>
      </div>
    </div>
  );
}

/** Review detail: frozen inputs, editable record while DRAFT, and the add-action flow. */
function DetailModal({ id, onClose, onChanged }: { id: number; onClose: () => void; onChanged: () => void }) {
  const state = useLoad(() => ismsApi.getManagementReview(id), [id]);
  const refresh = () => { state.reload(); onChanged(); };
  const act = useAction(refresh);
  const [notice, setNotice] = useState<string | null>(null);
  const [form, setForm] = useState<ManagementReviewRequest | null>(null);
  const [action, setAction] = useState<ReviewActionRequest | null>(null);
  const [emailing, setEmailing] = useState(false);
  const [mailKey, setMailKey] = useState(0);
  const review = state.data;
  const draft = !!review && isDraftReview(review.status);
  const current = form ?? (review ? { title: review.title, reviewDate: review.reviewDate, attendees: review.attendees ?? '', discussion: review.discussion ?? '', decisions: review.decisions ?? '' } : null);
  const set = (patch: Partial<ManagementReviewRequest>) => current && setForm({ ...current, ...patch });

  const save = async () => { if (current && await act.run(() => ismsApi.updateManagementReview(id, current))) { setForm(null); setNotice('Saved.'); } };
  const addAction = async () => {
    if (action && await act.run(() => ismsApi.addReviewAction(id, action))) { setAction(null); setNotice('Improvement action created in the corrective action register.'); }
  };
  const finalize = () => { if (window.confirm('Finalize this review? It becomes read-only.')) act.run(() => ismsApi.finalizeReview(id)); };

  return (
    <Modal size="xl" title={review ? review.title : 'Management review'} onClose={onClose}>
      <LoadState state={state} />
      <Flash error={action ? null : act.error} success={notice} onClose={() => { setNotice(null); act.setError(null); }} />
      {review && current && (
        <>
          <ReviewToolbar review={review} busy={act.busy} onRefresh={() => act.run(() => ismsApi.refreshReviewInputs(id))} onFinalize={finalize}
            onAddAction={() => { act.setError(null); setAction(blankAction); }} onEmail={() => setEmailing(true)} />
          <h6>Inputs (frozen snapshot)</h6>
          <div className="border rounded p-2 mb-3" style={{ maxHeight: '220px', overflow: 'auto' }}><Snapshot text={review.inputsSnapshot} /></div>
          <ReviewFields current={current} draft={draft} set={set} />
          {draft && <button className="btn btn-primary btn-sm" onClick={save} disabled={act.busy || form === null}>Save changes</button>}
          <ParticipantsPanel reviewId={id} status={review.status} refreshKey={mailKey} />
        </>
      )}
      {emailing && review && <SendEmailModal reviewId={id} status={review.status} onClose={() => setEmailing(false)} onSent={() => setMailKey((k) => k + 1)} />}
      {action && <ReviewActionModal action={action} setAction={setAction} error={act.error} busy={act.busy} onSave={addAction} onClose={() => setAction(null)} />}
    </Modal>
  );
}

/** Review list; delete is offered only for drafts. */
function ReviewTable({ reviews, onOpen, onDelete }: {
  reviews: ManagementReviewDto[]; onOpen: (review: ManagementReviewDto) => void; onDelete: (review: ManagementReviewDto) => void;
}) {
  return (
    <table className="table table-sm table-hover align-middle">
      <thead><tr><th>Title</th><th>Date</th><th>Attendees</th><th>Status</th><th></th></tr></thead>
      <tbody>
        {reviews.length === 0 && <tr><td colSpan={5} className="text-muted">No management reviews yet.</td></tr>}
        {reviews.map((review) => (
          <tr key={review.id}>
            <td><button className="btn btn-link p-0 text-start" onClick={() => onOpen(review)}>{review.title}</button></td>
            <td>{review.reviewDate}</td><td>{review.attendees}</td><td><StatusBadge value={review.status} /></td>
            <td>
              <div className="btn-group btn-group-sm">
                <button className="btn btn-outline-primary" aria-label="Open" onClick={() => onOpen(review)}><i className="bi bi-folder2-open"></i></button>
                {isDraftReview(review.status) && <button className="btn btn-outline-danger" aria-label="Delete" onClick={() => onDelete(review)}><i className="bi bi-trash"></i></button>}
              </div>
            </td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}

/** Creation form; the dashboard snapshot is taken by the backend, not entered here. */
function NewReviewModal({ creating, setCreating, error, busy, onSave, onClose }: {
  creating: ManagementReviewRequest; setCreating: (next: ManagementReviewRequest) => void; error: string | null; busy: boolean; onSave: () => void; onClose: () => void;
}) {
  return (
    <Modal title="New management review" onClose={onClose}
      footer={<FormFooter onCancel={onClose} onSave={onSave} saving={busy} saveLabel="Create" disabled={!creating.title.trim()} />}>
      <Flash error={error} />
      <div className="small text-muted mb-2">The current ISMS dashboard is frozen as the review input.</div>
      <Field help="Name of the review, or of the follow-up action when you add one." label="Title"><input className="form-control" value={creating.title} onChange={(e) => setCreating({ ...creating, title: e.target.value })} /></Field>
      <Field help="Day the management review takes place." label="Review date"><input type="date" className="form-control form-control-sm" value={creating.reviewDate ?? ''} onChange={(e) => setCreating({ ...creating, reviewDate: emptyToNull(e.target.value) })} /></Field>
      <Field help="Who took part." label="Attendees"><input className="form-control" value={creating.attendees} onChange={(e) => setCreating({ ...creating, attendees: e.target.value })} /></Field>
      <Field help="What was discussed about the review inputs." label="Discussion"><textarea className="form-control" rows={3} value={creating.discussion} onChange={(e) => setCreating({ ...creating, discussion: e.target.value })} /></Field>
      <Field help="Decisions on improvements, changes to the ISMS and resources. Required before finalising." label="Decisions"><textarea className="form-control" rows={3} value={creating.decisions} onChange={(e) => setCreating({ ...creating, decisions: e.target.value })} /></Field>
    </Modal>
  );
}

/** Management review page (clause 9.3): paged list, creation modal and the detail modal. */
const IsmsManagementReviews = () => {
  const [page, setPage] = useState(0);
  const state = useLoad(() => ismsApi.listManagementReviews({ page, size: SIZE }), [page]);
  const [creating, setCreating] = useState<ManagementReviewRequest | null>(null);
  const [detailId, setDetailId] = useState<number | null>(null);
  const act = useAction(state.reload);
  // The invitation mail links here with ?review=<id>; open that review once on load.
  useEffect(() => { setDetailId(parseReviewParam(window.location.search)); }, []);

  const create = async () => { if (creating && await act.run(() => ismsApi.createManagementReview(creating))) setCreating(null); };
  const remove = async (review: ManagementReviewDto) => { if (window.confirm(`Delete review "${review.title}"?`)) await act.run(() => ismsApi.deleteManagementReview(review.id)); };

  return (
    <IsmsPage title="Management Review" subtitle="Clause 9.3"
      actions={<button className="btn btn-primary btn-sm" onClick={() => { act.setError(null); setCreating(blank); }}><i className="bi bi-plus-lg me-1"></i>New review</button>}>
      <LoadState state={state} />
      <Flash error={creating ? null : act.error} onClose={() => act.setError(null)} />
      {state.data && (
        <>
          <ReviewTable reviews={state.data.items} onOpen={(review) => setDetailId(review.id)} onDelete={remove} />
          <Pager page={page} size={SIZE} total={state.data.total} onPage={setPage} />
        </>
      )}
      {detailId !== null && <DetailModal id={detailId} onClose={() => setDetailId(null)} onChanged={state.reload} />}
      {creating && <NewReviewModal creating={creating} setCreating={setCreating} error={act.error} busy={act.busy} onSave={create} onClose={() => setCreating(null)} />}
    </IsmsPage>
  );
};

export default IsmsManagementReviews;
