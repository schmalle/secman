import React, { useState } from 'react';
import { ismsApi } from '../../services/ismsService';
import type { AwarenessDto, AwarenessKind, AwarenessRequest } from '../../services/ismsService';
import { Field, Flash, FormFooter, IsmsPage, LoadState, Modal, Pager, RowActions, SelectInput, StatusBadge, emptyToNull, useAction, useLoad } from './IsmsShared';
import { clampPercent, formatPercent } from './ismsLogic';

const KINDS: AwarenessKind[] = ['TRAINING', 'CAMPAIGN', 'PHISHING_SIMULATION', 'BRIEFING'];
const blank: AwarenessRequest = { title: '', kind: 'TRAINING', audience: '', mandatory: false, plannedOn: null, completedOn: null, participantsTarget: 0, participantsCompleted: 0, notes: '' };
const SIZE = 50;

type AwarenessEdit = { id: number | null; form: AwarenessRequest };

/** Activity list with a completion bar per row; `onEdit`/`onDelete` act on one activity. */
function AwarenessTable({ activities, onEdit, onDelete }: {
  activities: AwarenessDto[]; onEdit: (activity: AwarenessDto) => void; onDelete: (activity: AwarenessDto) => void;
}) {
  return (
    <div className="table-responsive">
      <table className="table table-sm table-hover align-middle">
        <thead><tr><th>Title</th><th>Kind</th><th>Audience</th><th>Planned</th><th>Completed</th><th style={{ minWidth: '160px' }}>Completion</th><th></th></tr></thead>
        <tbody>
          {activities.length === 0 && <tr><td colSpan={7} className="text-muted">No activities yet.</td></tr>}
          {activities.map((a) => (
            <tr key={a.id}>
              <td>{a.title} {a.mandatory && <StatusBadge value="MAJOR" className="ms-1" />}</td>
              <td>{a.kind.replace(/_/g, ' ').toLowerCase()}</td>
              <td>{a.audience}</td>
              <td>{a.plannedOn}</td>
              <td>{a.completedOn}</td>
              <td>
                <div className="progress" style={{ height: '14px' }} title={`${a.participantsCompleted} / ${a.participantsTarget}`}>
                  <div className="progress-bar" style={{ width: `${clampPercent(a.completionPercent)}%` }}>{formatPercent(a.completionPercent, 0)}</div>
                </div>
              </td>
              <td><RowActions onEdit={() => onEdit(a)} onDelete={() => onDelete(a)} /></td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

/** Add/edit form for one awareness activity; the parent owns the draft and the cross-field validation. */
function AwarenessEditModal({ editing, set, error, busy, onSave, onClose }: {
  editing: AwarenessEdit; set: (patch: Partial<AwarenessRequest>) => void; error: string | null; busy: boolean; onSave: () => void; onClose: () => void;
}) {
  return (
    <Modal title={editing.id ? 'Edit activity' : 'Add activity'} onClose={onClose}
      footer={<FormFooter onCancel={onClose} onSave={onSave} saving={busy} disabled={!editing.form.title.trim()} />}>
      <Flash error={error} />
      <Field help="Name of the activity." label="Title"><input className="form-control" value={editing.form.title} onChange={(e) => set({ title: e.target.value })} /></Field>
      <div className="row">
        <Field help="Training, campaign, phishing simulation or briefing." className="col-md-6 mb-3" label="Kind"><SelectInput value={editing.form.kind} options={KINDS} onChange={(v) => v && set({ kind: v })} /></Field>
        <Field help="Who the activity is for." className="col-md-6 mb-3" label="Audience"><input className="form-control form-control-sm" value={editing.form.audience} onChange={(e) => set({ audience: e.target.value })} /></Field>
      </div>
      <div className="form-check mb-3">
        <input title="Tick if attendance is compulsory for the audience." id="aw-mand" type="checkbox" className="form-check-input" checked={editing.form.mandatory} onChange={(e) => set({ mandatory: e.target.checked })} />
        <label htmlFor="aw-mand" className="form-check-label">Mandatory</label>
      </div>
      <div className="row">
        <Field help="Date the activity is scheduled." className="col-md-6 mb-3" label="Planned on"><input type="date" className="form-control form-control-sm" value={editing.form.plannedOn ?? ''} onChange={(e) => set({ plannedOn: emptyToNull(e.target.value) })} /></Field>
        <Field help="Date it was finished. Leave empty while it is still running." className="col-md-6 mb-3" label="Completed on"><input type="date" className="form-control form-control-sm" value={editing.form.completedOn ?? ''} onChange={(e) => set({ completedOn: emptyToNull(e.target.value) })} /></Field>
        <Field help="How many people should take part." className="col-md-6 mb-3" label="Participants target"><input type="number" min={0} className="form-control form-control-sm" value={editing.form.participantsTarget} onChange={(e) => set({ participantsTarget: Math.max(0, Number(e.target.value) || 0) })} /></Field>
        <Field help="How many people have taken part so far." className="col-md-6 mb-3" label="Participants completed"><input type="number" min={0} className="form-control form-control-sm" value={editing.form.participantsCompleted} onChange={(e) => set({ participantsCompleted: Math.max(0, Number(e.target.value) || 0) })} /></Field>
      </div>
      <Field help="Anything worth keeping as evidence, such as results or material used." label="Notes"><textarea className="form-control" rows={3} value={editing.form.notes} onChange={(e) => set({ notes: e.target.value })} /></Field>
    </Modal>
  );
}

/** Competence and awareness page: paged activity list with an add/edit modal. */
const IsmsAwareness = () => {
  const [page, setPage] = useState(0);
  const state = useLoad(() => ismsApi.listAwareness({ page, size: SIZE }), [page]);
  const [editing, setEditing] = useState<AwarenessEdit | null>(null);
  const act = useAction(state.reload);
  const set = (patch: Partial<AwarenessRequest>) => setEditing((current) => (current ? { ...current, form: { ...current.form, ...patch } } : current));

  const open = (a?: AwarenessDto) => {
    act.setError(null);
    setEditing(a ? { id: a.id, form: { title: a.title, kind: a.kind, audience: a.audience, mandatory: a.mandatory, plannedOn: a.plannedOn, completedOn: a.completedOn, participantsTarget: a.participantsTarget, participantsCompleted: a.participantsCompleted, notes: a.notes ?? '' } } : { id: null, form: blank });
  };
  const save = async () => {
    if (!editing) return;
    const { id, form } = editing;
    if (form.participantsCompleted > form.participantsTarget) { act.setError('Completed participants cannot exceed the target.'); return; }
    if (await act.run(() => (id ? ismsApi.updateAwareness(id, form) : ismsApi.createAwareness(form)))) setEditing(null);
  };
  const remove = async (a: AwarenessDto) => {
    if (window.confirm(`Delete "${a.title}"?`)) await act.run(() => ismsApi.deleteAwareness(a.id));
  };

  return (
    <IsmsPage title="Competence & Awareness" subtitle="Clauses 7.2 and 7.3"
      actions={<button className="btn btn-primary btn-sm" onClick={() => open()}><i className="bi bi-plus-lg me-1"></i>Add activity</button>}>
      <LoadState state={state} />
      <Flash error={editing ? null : act.error} />
      {state.data && (
        <>
          <AwarenessTable activities={state.data.items} onEdit={open} onDelete={remove} />
          <Pager page={page} size={SIZE} total={state.data.total} onPage={setPage} />
        </>
      )}
      {editing && <AwarenessEditModal editing={editing} set={set} error={act.error} busy={act.busy} onSave={save} onClose={() => setEditing(null)} />}
    </IsmsPage>
  );
};

export default IsmsAwareness;
