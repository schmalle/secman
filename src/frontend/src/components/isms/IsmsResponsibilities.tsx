import React, { useState } from 'react';
import { ismsApi } from '../../services/ismsService';
import type { ResponsibilityDto, ResponsibilityRequest } from '../../services/ismsService';
import { Field, Flash, FormFooter, IsmsPage, LoadState, Modal, RowActions, useAction, useLoad, PersonSelect } from './IsmsShared';
import { missingExampleRoles } from './ismsExampleRoles';

const blank: ResponsibilityRequest = { roleName: '', responsibilities: '', assignee: '', deputy: '' };

type RoleEdit = { id: number | null; form: ResponsibilityRequest };

/** Role list with edit/delete per row. */
function RoleTable({ roles, onEdit, onDelete }: {
  roles: ResponsibilityDto[]; onEdit: (role: ResponsibilityDto) => void; onDelete: (role: ResponsibilityDto) => void;
}) {
  return (
    <div className="table-responsive">
      <table className="table table-sm table-hover align-middle">
        <thead><tr><th>Role</th><th>Responsibilities</th><th>Assignee</th><th>Deputy</th><th></th></tr></thead>
        <tbody>
          {roles.length === 0 && <tr><td colSpan={5} className="text-muted">No roles defined yet.</td></tr>}
          {roles.map((role) => (
            <tr key={role.id}>
              <td className="fw-semibold">{role.roleName}</td>
              <td style={{ whiteSpace: 'pre-wrap' }}>{role.responsibilities}</td>
              <td>{role.assignee}</td>
              <td>{role.deputy}</td>
              <td><RowActions onEdit={() => onEdit(role)} onDelete={() => onDelete(role)} /></td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

/** Add/edit form for a role; the parent owns the draft and the save call. */
function RoleEditModal({ editing, set, error, busy, onSave, onClose }: {
  editing: RoleEdit; set: (patch: Partial<ResponsibilityRequest>) => void; error: string | null; busy: boolean; onSave: () => void; onClose: () => void;
}) {
  return (
    <Modal title={editing.id ? 'Edit role' : 'Add role'} onClose={onClose}
      footer={<FormFooter onCancel={onClose} onSave={onSave} saving={busy} disabled={!editing.form.roleName.trim()} />}>
      <Flash error={error} />
      <Field help="The information security role, for example ISMS manager or asset owner." label="Role name"><input className="form-control" value={editing.form.roleName} onChange={(e) => set({ roleName: e.target.value })} /></Field>
      <Field help="What this role is accountable for and what it may decide." label="Responsibilities"><textarea className="form-control" rows={4} value={editing.form.responsibilities} onChange={(e) => set({ responsibilities: e.target.value })} /></Field>
      <Field help="The person who currently holds the role." label="Assignee"><PersonSelect label="Assignee" value={editing.form.assignee} onChange={(assignee) => set({ assignee })} /></Field>
      <Field help="Who acts when the assignee is unavailable." label="Deputy"><PersonSelect label="Deputy" value={editing.form.deputy} onChange={(deputy) => set({ deputy })} /></Field>
    </Modal>
  );
}

/** Roles and responsibilities page (clause 5.3): list with an add/edit modal. */
const IsmsResponsibilities = ({ embedded }: { embedded?: boolean }) => {
  const state = useLoad(() => ismsApi.listResponsibilities(), []);
  const [editing, setEditing] = useState<RoleEdit | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const act = useAction(state.reload);

  const save = async () => {
    if (!editing) return;
    const { id, form } = editing;
    const saved = await act.run(() => (id ? ismsApi.updateResponsibility(id, form) : ismsApi.createResponsibility(form)));
    if (saved) setEditing(null);
  };
  const remove = async (role: ResponsibilityDto) => {
    if (!window.confirm(`Delete role "${role.roleName}"?`)) return;
    if (await act.run(() => ismsApi.deleteResponsibility(role.id))) setNotice('Role deleted.');
  };
  const missing = state.data ? missingExampleRoles(state.data) : [];
  const addExamples = async () => {
    if (!window.confirm(`Add ${missing.length} example roles? You can edit or delete each one afterwards.`)) return;
    const added = await act.run(async () => {
      // One at a time so the list keeps this order.
      for (const role of missing) await ismsApi.createResponsibility(role);
    });
    if (added) setNotice(`${missing.length} example roles added. Review the wording and name an assignee and deputy.`);
    else state.reload();
  };
  const set = (patch: Partial<ResponsibilityRequest>) => setEditing((current) => (current ? { ...current, form: { ...current.form, ...patch } } : current));
  const edit = (role: ResponsibilityDto) => { act.setError(null); setEditing({ id: role.id, form: { roleName: role.roleName, responsibilities: role.responsibilities, assignee: role.assignee, deputy: role.deputy } }); };

  return (
    <IsmsPage title="Roles & Responsibilities" subtitle="Clause 5.3" embedded={embedded}
      actions={<>
        <button className="btn btn-outline-primary btn-sm" onClick={addExamples} disabled={act.busy || missing.length === 0}
          title="Adds typical ISO 27001 roles with their responsibilities. Roles that already exist by name are skipped."><i className="bi bi-magic me-1"></i>Add example roles</button>
        <button className="btn btn-primary btn-sm" onClick={() => { act.setError(null); setEditing({ id: null, form: blank }); }}><i className="bi bi-plus-lg me-1"></i>Add role</button>
      </>}>
      <LoadState state={state} />
      <Flash error={editing ? null : act.error} success={notice} onClose={() => setNotice(null)} />
      {state.data && <RoleTable roles={state.data} onEdit={edit} onDelete={remove} />}
      {editing && <RoleEditModal editing={editing} set={set} error={act.error} busy={act.busy} onSave={save} onClose={() => setEditing(null)} />}
    </IsmsPage>
  );
};

export default IsmsResponsibilities;
