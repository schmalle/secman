import React, { useState } from 'react';
import { ismsApi } from '../../services/ismsService';
import type { KpiSource, ObjectiveDto, ObjectiveRequest } from '../../services/ismsService';
import { Field, Flash, FormFooter, IsmsPage, LoadState, Modal, Pager, RowActions, SelectInput, StatusBadge, emptyToNull, numOrNull, useAction, useLoad, PersonSelect } from './IsmsShared';

const SOURCES: KpiSource[] = ['MANUAL', 'EDR_COVERAGE', 'AWS_CLEAN_SERVER'];
const blank: ObjectiveRequest = { title: '', description: '', metric: '', targetValue: null, currentValue: null, unit: '', direction: 'AT_LEAST', kpiSource: 'MANUAL', owner: '', dueDate: null };
const SIZE = 50;

type ObjectiveEdit = { id: number | null; form: ObjectiveRequest };

/** Objective list with target, measured value and track status. */
function ObjectiveTable({ objectives, onEdit, onDelete }: {
  objectives: ObjectiveDto[]; onEdit: (objective: ObjectiveDto) => void; onDelete: (objective: ObjectiveDto) => void;
}) {
  return (
    <div className="table-responsive">
      <table className="table table-sm table-hover align-middle">
        <thead><tr><th>Objective</th><th>Metric</th><th>Target</th><th>Measured</th><th>Source</th><th>Owner</th><th>Due</th><th>Status</th><th></th></tr></thead>
        <tbody>
          {objectives.length === 0 && <tr><td colSpan={9} className="text-muted">No objectives yet.</td></tr>}
          {objectives.map((objective) => (
            <tr key={objective.id}>
              <td>{objective.title}</td>
              <td>{objective.metric}</td>
              <td>{objective.targetValue === null ? <span className="text-muted">Target pending</span> : <>{objective.direction === 'AT_LEAST' ? '>=' : '<='} {objective.targetValue} {objective.unit}</>}</td>
              <td>{objective.measuredValue ?? '-'} {objective.measuredValue !== null && objective.unit}</td>
              <td>{objective.kpiSource.replace(/_/g, ' ').toLowerCase()}</td>
              <td>{objective.owner}</td>
              <td>{objective.dueDate}</td>
              <td><StatusBadge value={objective.trackStatus} /></td>
              <td><RowActions onEdit={() => onEdit(objective)} onDelete={() => onDelete(objective)} /></td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

/** Add/edit form; the current value is editable only for MANUAL objectives, other sources read the KPI cache. */
function ObjectiveEditModal({ editing, set, error, busy, onSave, onClose }: {
  editing: ObjectiveEdit; set: (patch: Partial<ObjectiveRequest>) => void; error: string | null; busy: boolean; onSave: () => void; onClose: () => void;
}) {
  const manual = editing.form.kpiSource === 'MANUAL';
  return (
    <Modal title={editing.id ? 'Edit objective' : 'Add objective'} onClose={onClose}
      footer={<FormFooter onCancel={onClose} onSave={onSave} saving={busy} disabled={!editing.form.title.trim()} />}>
      <Flash error={error} />
      <Field help="Short name of the security objective." label="Title"><input className="form-control" value={editing.form.title} onChange={(e) => set({ title: e.target.value })} /></Field>
      <Field help="What you want to achieve and why." label="Description"><textarea className="form-control" rows={2} value={editing.form.description} onChange={(e) => set({ description: e.target.value })} /></Field>
      <Field help="What exactly is measured." label="Metric"><input className="form-control" value={editing.form.metric} onChange={(e) => set({ metric: e.target.value })} /></Field>
      <div className="row">
        <Field help="Whether the measured value must be at least or at most the target." className="col-md-4 mb-3" label="Direction">
          <select className="form-select form-select-sm" value={editing.form.direction} onChange={(e) => set({ direction: e.target.value as ObjectiveRequest['direction'] })}>
            <option value="AT_LEAST">At least</option><option value="AT_MOST">At most</option>
          </select>
        </Field>
        <Field help="The value that counts as success. Leave empty while the approving body has not decided it: the scope document then shows the target as pending." className="col-md-4 mb-3" label="Target"><input type="number" step="any" className="form-control form-control-sm" value={editing.form.targetValue ?? ''} onChange={(e) => set({ targetValue: numOrNull(e.target.value) })} /></Field>
        <Field help="Unit of the target and measured values, for example % or days." className="col-md-4 mb-3" label="Unit"><input className="form-control form-control-sm" value={editing.form.unit} onChange={(e) => set({ unit: e.target.value })} /></Field>
        <Field help="Manual: you enter the value. Otherwise SecMan reads it from its own measurements." className="col-md-6 mb-3" label="KPI source"><SelectInput value={editing.form.kpiSource} options={SOURCES} onChange={(v) => v && set({ kpiSource: v })} /></Field>
        <Field help="Latest measurement. Only editable for the manual source." className="col-md-6 mb-3" label="Current value" hint={manual ? undefined : 'Read from the KPI cache'}>
          <input type="number" step="any" className="form-control form-control-sm" disabled={!manual}
            value={manual ? (editing.form.currentValue ?? '') : ''} onChange={(e) => set({ currentValue: numOrNull(e.target.value) })} />
        </Field>
        <Field help="Person accountable for reaching the objective." className="col-md-6 mb-3" label="Owner"><PersonSelect label="Owner" value={editing.form.owner} onChange={(owner) => set({ owner })} /></Field>
        <Field help="When the target should be reached." className="col-md-6 mb-3" label="Due date"><input type="date" className="form-control form-control-sm" value={editing.form.dueDate ?? ''} onChange={(e) => set({ dueDate: emptyToNull(e.target.value) })} /></Field>
      </div>
    </Modal>
  );
}

/** Security objectives page (clause 6.2): paged list with an add/edit modal. */
const IsmsObjectives = ({ embedded }: { embedded?: boolean }) => {
  const [page, setPage] = useState(0);
  const state = useLoad(() => ismsApi.listObjectives({ page, size: SIZE }), [page]);
  const [editing, setEditing] = useState<ObjectiveEdit | null>(null);
  const act = useAction(state.reload);
  const set = (patch: Partial<ObjectiveRequest>) => setEditing((current) => (current ? { ...current, form: { ...current.form, ...patch } } : current));

  const open = (objective?: ObjectiveDto) => {
    act.setError(null);
    setEditing(objective ? { id: objective.id, form: { title: objective.title, description: objective.description ?? '', metric: objective.metric ?? '', targetValue: objective.targetValue, currentValue: objective.currentValue, unit: objective.unit ?? '', direction: objective.direction, kpiSource: objective.kpiSource, owner: objective.owner ?? '', dueDate: objective.dueDate } } : { id: null, form: blank });
  };
  const save = async () => {
    if (!editing) return;
    const { id, form } = editing;
    const body = form.kpiSource === 'MANUAL' ? form : { ...form, currentValue: null };
    if (await act.run(() => (id ? ismsApi.updateObjective(id, body) : ismsApi.createObjective(body)))) setEditing(null);
  };
  const remove = async (objective: ObjectiveDto) => {
    if (window.confirm(`Delete objective "${objective.title}"?`)) await act.run(() => ismsApi.deleteObjective(objective.id));
  };

  return (
    <IsmsPage title="Security Objectives" subtitle="Clause 6.2" embedded={embedded}
      actions={<button className="btn btn-primary btn-sm" onClick={() => open()}><i className="bi bi-plus-lg me-1"></i>Add objective</button>}>
      <LoadState state={state} />
      <Flash error={editing ? null : act.error} />
      {state.data && (
        <>
          <ObjectiveTable objectives={state.data.items} onEdit={open} onDelete={remove} />
          <Pager page={page} size={SIZE} total={state.data.total} onPage={setPage} />
        </>
      )}
      {editing && <ObjectiveEditModal editing={editing} set={set} error={act.error} busy={act.busy} onSave={save} onClose={() => setEditing(null)} />}
    </IsmsPage>
  );
};

export default IsmsObjectives;
