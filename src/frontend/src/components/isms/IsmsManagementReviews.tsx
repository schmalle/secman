import React, { useState } from 'react';
import { ismsApi } from '../../services/ismsService';
import type { ManagementReviewDto, ManagementReviewRequest, ReviewActionRequest } from '../../services/ismsService';
import { Field, Flash, FormFooter, IsmsPage, LoadState, Modal, Pager, StatusBadge, emptyToNull, useAction, useLoad } from './IsmsShared';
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
      <tbody>{rows.map((r) => <tr key={r.label}><td className="text-muted">{r.label}</td><td>{r.value}</td></tr>)}</tbody>
    </table>
  );
}

function DetailModal({ id, onClose, onChanged }: { id: number; onClose: () => void; onChanged: () => void }) {
  const state = useLoad(() => ismsApi.getManagementReview(id), [id]);
  const refresh = () => { state.reload(); onChanged(); };
  const act = useAction(refresh);
  const [notice, setNotice] = useState<string | null>(null);
  const [form, setForm] = useState<ManagementReviewRequest | null>(null);
  const [action, setAction] = useState<ReviewActionRequest | null>(null);
  const r = state.data;
  const draft = !!r && isDraftReview(r.status);
  const current = form ?? (r ? { title: r.title, reviewDate: r.reviewDate, attendees: r.attendees ?? '', discussion: r.discussion ?? '', decisions: r.decisions ?? '' } : null);
  const set = (patch: Partial<ManagementReviewRequest>) => current && setForm({ ...current, ...patch });

  const save = async () => { if (current && await act.run(() => ismsApi.updateManagementReview(id, current))) { setForm(null); setNotice('Saved.'); } };
  const addAction = async () => {
    if (action && await act.run(() => ismsApi.addReviewAction(id, action))) { setAction(null); setNotice('Improvement action created in the corrective action register.'); }
  };

  return (
    <Modal size="xl" title={r ? r.title : 'Management review'} onClose={onClose}>
      <LoadState state={state} />
      <Flash error={action ? null : act.error} success={notice} onClose={() => { setNotice(null); act.setError(null); }} />
      {r && current && (
        <>
          <div className="d-flex flex-wrap gap-2 align-items-center mb-3">
            <StatusBadge value={r.status} />
            {r.finalizedBy && <span className="small text-muted">Finalized by {r.finalizedBy} on {r.finalizedAt?.slice(0, 10)}</span>}
            <div className="ms-auto d-flex gap-2">
              {draft && <button className="btn btn-sm btn-outline-secondary" disabled={act.busy} onClick={() => act.run(() => ismsApi.refreshReviewInputs(id))}>Refresh inputs</button>}
              {draft && <button className="btn btn-sm btn-success" disabled={act.busy || !(r.decisions ?? '').trim()} title={(r.decisions ?? '').trim() ? '' : 'Save decisions first'} onClick={() => { if (window.confirm('Finalize this review? It becomes read-only.')) act.run(() => ismsApi.finalizeReview(id)); }}>Finalize</button>}
              <button className="btn btn-sm btn-outline-primary" onClick={() => { act.setError(null); setAction(blankAction); }}>Add action</button>
            </div>
          </div>
          <h6>Inputs (frozen snapshot)</h6>
          <div className="border rounded p-2 mb-3" style={{ maxHeight: '220px', overflow: 'auto' }}><Snapshot text={r.inputsSnapshot} /></div>
          <div className="row">
            <Field className="col-md-6 mb-3" label="Title"><input className="form-control form-control-sm" disabled={!draft} value={current.title} onChange={(e) => set({ title: e.target.value })} /></Field>
            <Field className="col-md-3 mb-3" label="Review date"><input type="date" className="form-control form-control-sm" disabled={!draft} value={current.reviewDate ?? ''} onChange={(e) => set({ reviewDate: emptyToNull(e.target.value) })} /></Field>
            <Field className="col-md-3 mb-3" label="Attendees"><input className="form-control form-control-sm" disabled={!draft} value={current.attendees} onChange={(e) => set({ attendees: e.target.value })} /></Field>
          </div>
          <Field label="Discussion"><textarea className="form-control" rows={4} disabled={!draft} value={current.discussion} onChange={(e) => set({ discussion: e.target.value })} /></Field>
          <Field label="Decisions (required to finalize)"><textarea className="form-control" rows={4} disabled={!draft} value={current.decisions} onChange={(e) => set({ decisions: e.target.value })} /></Field>
          {draft && <button className="btn btn-primary btn-sm" onClick={save} disabled={act.busy || form === null}>Save changes</button>}
        </>
      )}
      {action && (
        <Modal title="Add improvement action" onClose={() => setAction(null)}
          footer={<FormFooter onCancel={() => setAction(null)} onSave={addAction} saving={act.busy} saveLabel="Create" disabled={!action.title.trim()} />}>
          <Flash error={act.error} />
          <Field label="Title"><input className="form-control" value={action.title} onChange={(e) => setAction({ ...action, title: e.target.value })} /></Field>
          <Field label="Description"><textarea className="form-control" rows={3} value={action.description} onChange={(e) => setAction({ ...action, description: e.target.value })} /></Field>
          <div className="row">
            <Field className="col-md-6 mb-3" label="Owner"><input className="form-control form-control-sm" value={action.owner} onChange={(e) => setAction({ ...action, owner: e.target.value })} /></Field>
            <Field className="col-md-6 mb-3" label="Due date"><input type="date" className="form-control form-control-sm" value={action.dueDate ?? ''} onChange={(e) => setAction({ ...action, dueDate: emptyToNull(e.target.value) })} /></Field>
          </div>
        </Modal>
      )}
    </Modal>
  );
}

const IsmsManagementReviews = () => {
  const [page, setPage] = useState(0);
  const state = useLoad(() => ismsApi.listManagementReviews({ page, size: SIZE }), [page]);
  const [creating, setCreating] = useState<ManagementReviewRequest | null>(null);
  const [detailId, setDetailId] = useState<number | null>(null);
  const act = useAction(state.reload);

  const create = async () => { if (creating && await act.run(() => ismsApi.createManagementReview(creating))) setCreating(null); };
  const remove = async (r: ManagementReviewDto) => { if (window.confirm(`Delete review "${r.title}"?`)) await act.run(() => ismsApi.deleteManagementReview(r.id)); };

  return (
    <IsmsPage title="Management Review" subtitle="Clause 9.3"
      actions={<button className="btn btn-primary btn-sm" onClick={() => { act.setError(null); setCreating(blank); }}><i className="bi bi-plus-lg me-1"></i>New review</button>}>
      <LoadState state={state} />
      <Flash error={creating ? null : act.error} onClose={() => act.setError(null)} />
      {state.data && (
        <>
          <table className="table table-sm table-hover align-middle">
            <thead><tr><th>Title</th><th>Date</th><th>Attendees</th><th>Status</th><th></th></tr></thead>
            <tbody>
              {state.data.items.length === 0 && <tr><td colSpan={5} className="text-muted">No management reviews yet.</td></tr>}
              {state.data.items.map((r) => (
                <tr key={r.id}>
                  <td><button className="btn btn-link p-0 text-start" onClick={() => setDetailId(r.id)}>{r.title}</button></td>
                  <td>{r.reviewDate}</td><td>{r.attendees}</td><td><StatusBadge value={r.status} /></td>
                  <td>
                    <div className="btn-group btn-group-sm">
                      <button className="btn btn-outline-primary" aria-label="Open" onClick={() => setDetailId(r.id)}><i className="bi bi-folder2-open"></i></button>
                      {isDraftReview(r.status) && <button className="btn btn-outline-danger" aria-label="Delete" onClick={() => remove(r)}><i className="bi bi-trash"></i></button>}
                    </div>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
          <Pager page={page} size={SIZE} total={state.data.total} onPage={setPage} />
        </>
      )}
      {detailId !== null && <DetailModal id={detailId} onClose={() => setDetailId(null)} onChanged={state.reload} />}
      {creating && (
        <Modal title="New management review" onClose={() => setCreating(null)}
          footer={<FormFooter onCancel={() => setCreating(null)} onSave={create} saving={act.busy} saveLabel="Create" disabled={!creating.title.trim()} />}>
          <Flash error={act.error} />
          <div className="small text-muted mb-2">The current ISMS dashboard is frozen as the review input.</div>
          <Field label="Title"><input className="form-control" value={creating.title} onChange={(e) => setCreating({ ...creating, title: e.target.value })} /></Field>
          <Field label="Review date"><input type="date" className="form-control form-control-sm" value={creating.reviewDate ?? ''} onChange={(e) => setCreating({ ...creating, reviewDate: emptyToNull(e.target.value) })} /></Field>
          <Field label="Attendees"><input className="form-control" value={creating.attendees} onChange={(e) => setCreating({ ...creating, attendees: e.target.value })} /></Field>
          <Field label="Discussion"><textarea className="form-control" rows={3} value={creating.discussion} onChange={(e) => setCreating({ ...creating, discussion: e.target.value })} /></Field>
          <Field label="Decisions"><textarea className="form-control" rows={3} value={creating.decisions} onChange={(e) => setCreating({ ...creating, decisions: e.target.value })} /></Field>
        </Modal>
      )}
    </IsmsPage>
  );
};

export default IsmsManagementReviews;
