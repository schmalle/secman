import React, { useState } from 'react';
import { ismsApi } from '../../services/ismsService';
import type { KpiSource, ObjectiveDto, ObjectiveRequest } from '../../services/ismsService';
import { Field, Flash, FormFooter, IsmsPage, LoadState, Modal, Pager, RowActions, SelectInput, StatusBadge, emptyToNull, numOrNull, useAction, useLoad } from './IsmsShared';

const SOURCES: KpiSource[] = ['MANUAL', 'EDR_COVERAGE', 'AWS_CLEAN_SERVER'];
const blank: ObjectiveRequest = { title: '', description: '', metric: '', targetValue: 0, currentValue: null, unit: '', direction: 'AT_LEAST', kpiSource: 'MANUAL', owner: '', dueDate: null };
const SIZE = 50;

const IsmsObjectives = () => {
  const [page, setPage] = useState(0);
  const state = useLoad(() => ismsApi.listObjectives({ page, size: SIZE }), [page]);
  const [editing, setEditing] = useState<{ id: number | null; form: ObjectiveRequest } | null>(null);
  const act = useAction(state.reload);
  const set = (patch: Partial<ObjectiveRequest>) => setEditing((e) => (e ? { ...e, form: { ...e.form, ...patch } } : e));

  const open = (o?: ObjectiveDto) => {
    act.setError(null);
    setEditing(o ? { id: o.id, form: { title: o.title, description: o.description ?? '', metric: o.metric ?? '', targetValue: o.targetValue, currentValue: o.currentValue, unit: o.unit ?? '', direction: o.direction, kpiSource: o.kpiSource, owner: o.owner ?? '', dueDate: o.dueDate } } : { id: null, form: blank });
  };
  const save = async () => {
    if (!editing) return;
    const { id, form } = editing;
    const body = form.kpiSource === 'MANUAL' ? form : { ...form, currentValue: null };
    if (await act.run(() => (id ? ismsApi.updateObjective(id, body) : ismsApi.createObjective(body)))) setEditing(null);
  };
  const remove = async (o: ObjectiveDto) => {
    if (window.confirm(`Delete objective "${o.title}"?`)) await act.run(() => ismsApi.deleteObjective(o.id));
  };

  return (
    <IsmsPage title="Security Objectives" subtitle="Clause 6.2"
      actions={<button className="btn btn-primary btn-sm" onClick={() => open()}><i className="bi bi-plus-lg me-1"></i>Add objective</button>}>
      <LoadState state={state} />
      <Flash error={editing ? null : act.error} />
      {state.data && (
        <>
          <div className="table-responsive">
            <table className="table table-sm table-hover align-middle">
              <thead><tr><th>Objective</th><th>Metric</th><th>Target</th><th>Measured</th><th>Source</th><th>Owner</th><th>Due</th><th>Status</th><th></th></tr></thead>
              <tbody>
                {state.data.items.length === 0 && <tr><td colSpan={9} className="text-muted">No objectives yet.</td></tr>}
                {state.data.items.map((o) => (
                  <tr key={o.id}>
                    <td>{o.title}</td>
                    <td>{o.metric}</td>
                    <td>{o.direction === 'AT_LEAST' ? '>=' : '<='} {o.targetValue} {o.unit}</td>
                    <td>{o.measuredValue ?? '-'} {o.measuredValue !== null && o.unit}</td>
                    <td>{o.kpiSource.replace(/_/g, ' ').toLowerCase()}</td>
                    <td>{o.owner}</td>
                    <td>{o.dueDate}</td>
                    <td><StatusBadge value={o.trackStatus} /></td>
                    <td><RowActions onEdit={() => open(o)} onDelete={() => remove(o)} /></td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <Pager page={page} size={SIZE} total={state.data.total} onPage={setPage} />
        </>
      )}
      {editing && (
        <Modal title={editing.id ? 'Edit objective' : 'Add objective'} onClose={() => setEditing(null)}
          footer={<FormFooter onCancel={() => setEditing(null)} onSave={save} saving={act.busy} disabled={!editing.form.title.trim()} />}>
          <Flash error={act.error} />
          <Field label="Title"><input className="form-control" value={editing.form.title} onChange={(e) => set({ title: e.target.value })} /></Field>
          <Field label="Description"><textarea className="form-control" rows={2} value={editing.form.description} onChange={(e) => set({ description: e.target.value })} /></Field>
          <Field label="Metric"><input className="form-control" value={editing.form.metric} onChange={(e) => set({ metric: e.target.value })} /></Field>
          <div className="row">
            <Field className="col-md-4 mb-3" label="Direction">
              <select className="form-select form-select-sm" value={editing.form.direction} onChange={(e) => set({ direction: e.target.value as ObjectiveRequest['direction'] })}>
                <option value="AT_LEAST">At least</option><option value="AT_MOST">At most</option>
              </select>
            </Field>
            <Field className="col-md-4 mb-3" label="Target"><input type="number" step="any" className="form-control form-control-sm" value={editing.form.targetValue} onChange={(e) => set({ targetValue: Number(e.target.value) })} /></Field>
            <Field className="col-md-4 mb-3" label="Unit"><input className="form-control form-control-sm" value={editing.form.unit} onChange={(e) => set({ unit: e.target.value })} /></Field>
            <Field className="col-md-6 mb-3" label="KPI source"><SelectInput value={editing.form.kpiSource} options={SOURCES} onChange={(v) => v && set({ kpiSource: v })} /></Field>
            <Field className="col-md-6 mb-3" label="Current value" hint={editing.form.kpiSource === 'MANUAL' ? undefined : 'Read from the KPI cache'}>
              <input type="number" step="any" className="form-control form-control-sm" disabled={editing.form.kpiSource !== 'MANUAL'}
                value={editing.form.kpiSource === 'MANUAL' ? (editing.form.currentValue ?? '') : ''} onChange={(e) => set({ currentValue: numOrNull(e.target.value) })} />
            </Field>
            <Field className="col-md-6 mb-3" label="Owner"><input className="form-control form-control-sm" value={editing.form.owner} onChange={(e) => set({ owner: e.target.value })} /></Field>
            <Field className="col-md-6 mb-3" label="Due date"><input type="date" className="form-control form-control-sm" value={editing.form.dueDate ?? ''} onChange={(e) => set({ dueDate: emptyToNull(e.target.value) })} /></Field>
          </div>
        </Modal>
      )}
    </IsmsPage>
  );
};

export default IsmsObjectives;
