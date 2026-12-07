import React, { useState } from 'react';
import { ismsApi } from '../../services/ismsService';
import type { ResponsibilityDto, ResponsibilityRequest } from '../../services/ismsService';
import { Field, Flash, FormFooter, IsmsPage, LoadState, Modal, RowActions, useAction, useLoad } from './IsmsShared';

const blank: ResponsibilityRequest = { roleName: '', responsibilities: '', assignee: '', deputy: '' };

const IsmsResponsibilities = () => {
  const state = useLoad(() => ismsApi.listResponsibilities(), []);
  const [editing, setEditing] = useState<{ id: number | null; form: ResponsibilityRequest } | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const act = useAction(state.reload);

  const save = async () => {
    if (!editing) return;
    const { id, form } = editing;
    const ok = await act.run(() => (id ? ismsApi.updateResponsibility(id, form) : ismsApi.createResponsibility(form)));
    if (ok) setEditing(null);
  };
  const remove = async (r: ResponsibilityDto) => {
    if (!window.confirm(`Delete role "${r.roleName}"?`)) return;
    if (await act.run(() => ismsApi.deleteResponsibility(r.id))) setNotice('Role deleted.');
  };
  const set = (patch: Partial<ResponsibilityRequest>) => setEditing((e) => (e ? { ...e, form: { ...e.form, ...patch } } : e));

  return (
    <IsmsPage title="Roles & Responsibilities" subtitle="Clause 5.3"
      actions={<button className="btn btn-primary btn-sm" onClick={() => { act.setError(null); setEditing({ id: null, form: blank }); }}><i className="bi bi-plus-lg me-1"></i>Add role</button>}>
      <LoadState state={state} />
      <Flash error={editing ? null : act.error} success={notice} onClose={() => setNotice(null)} />
      {state.data && (
        <div className="table-responsive">
          <table className="table table-sm table-hover align-middle">
            <thead><tr><th>Role</th><th>Responsibilities</th><th>Assignee</th><th>Deputy</th><th></th></tr></thead>
            <tbody>
              {state.data.length === 0 && <tr><td colSpan={5} className="text-muted">No roles defined yet.</td></tr>}
              {state.data.map((r) => (
                <tr key={r.id}>
                  <td className="fw-semibold">{r.roleName}</td>
                  <td style={{ whiteSpace: 'pre-wrap' }}>{r.responsibilities}</td>
                  <td>{r.assignee}</td>
                  <td>{r.deputy}</td>
                  <td><RowActions onEdit={() => { act.setError(null); setEditing({ id: r.id, form: { roleName: r.roleName, responsibilities: r.responsibilities, assignee: r.assignee, deputy: r.deputy } }); }} onDelete={() => remove(r)} /></td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {editing && (
        <Modal title={editing.id ? 'Edit role' : 'Add role'} onClose={() => setEditing(null)}
          footer={<FormFooter onCancel={() => setEditing(null)} onSave={save} saving={act.busy} disabled={!editing.form.roleName.trim()} />}>
          <Flash error={act.error} />
          <Field label="Role name"><input className="form-control" value={editing.form.roleName} onChange={(e) => set({ roleName: e.target.value })} /></Field>
          <Field label="Responsibilities"><textarea className="form-control" rows={4} value={editing.form.responsibilities} onChange={(e) => set({ responsibilities: e.target.value })} /></Field>
          <Field label="Assignee"><input className="form-control" value={editing.form.assignee} onChange={(e) => set({ assignee: e.target.value })} /></Field>
          <Field label="Deputy"><input className="form-control" value={editing.form.deputy} onChange={(e) => set({ deputy: e.target.value })} /></Field>
        </Modal>
      )}
    </IsmsPage>
  );
};

export default IsmsResponsibilities;
