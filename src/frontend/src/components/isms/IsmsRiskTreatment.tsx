import React, { useEffect, useState } from 'react';
import { ismsApi } from '../../services/ismsService';
import type { RiskLevel, RiskPickerDto, RiskTreatmentDto, RiskTreatmentRequest, TreatmentOption, TreatmentStatus } from '../../services/ismsService';
import { Field, Flash, FormFooter, IsmsPage, LoadState, Modal, MultiPicker, OverdueBadge, Pager, RowActions, SelectInput, StatusBadge, emptyToNull, useAction, useLoad } from './IsmsShared';

const OPTIONS: TreatmentOption[] = ['MITIGATE', 'ACCEPT', 'TRANSFER', 'AVOID'];
const STATUSES: TreatmentStatus[] = ['PLANNED', 'IN_PROGRESS', 'COMPLETED', 'CANCELLED'];
const LEVELS: RiskLevel[] = ['LOW', 'MEDIUM', 'HIGH', 'CRITICAL'];
const SIZE = 50;
const blank: RiskTreatmentRequest = { riskId: 0, option: 'MITIGATE', description: '', owner: '', dueDate: null, status: 'PLANNED', residualRiskLevel: null, controlIds: [] };

function RiskPicker({ value, onChange }: { value: number; onChange: (id: number) => void }) {
  const [q, setQ] = useState('');
  const [items, setItems] = useState<RiskPickerDto[]>([]);
  useEffect(() => {
    const t = setTimeout(() => { ismsApi.listRisks({ search: q, size: 20 }).then((p) => setItems(p.items)).catch(() => setItems([])); }, 250);
    return () => clearTimeout(t);
  }, [q]);
  return (
    <Field label="Risk">
      <input className="form-control form-control-sm mb-1" placeholder="Search risks" value={q} onChange={(e) => setQ(e.target.value)} />
      <select className="form-select form-select-sm" size={4} value={value || ''} onChange={(e) => onChange(Number(e.target.value))}>
        {value > 0 && !items.some((i) => i.id === value) && <option value={value}>Risk #{value}</option>}
        {items.map((r) => <option key={r.id} value={r.id}>{r.name} ({r.riskLevel ?? 'n/a'})</option>)}
      </select>
    </Field>
  );
}

const IsmsRiskTreatment = () => {
  const [page, setPage] = useState(0);
  const [status, setStatus] = useState<TreatmentStatus | ''>('');
  const state = useLoad(() => ismsApi.listRiskTreatments({ page, size: SIZE, status }), [page, status]);
  const controls = useLoad(() => ismsApi.listSoa({}), []);
  const [editing, setEditing] = useState<{ id: number | null; form: RiskTreatmentRequest } | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const act = useAction(state.reload);
  const set = (patch: Partial<RiskTreatmentRequest>) => setEditing((e) => (e ? { ...e, form: { ...e.form, ...patch } } : e));
  const controlOptions = (controls.data ?? []).map((c) => ({ id: c.id, label: `${c.controlRef} ${c.title}` }));

  const open = (t?: RiskTreatmentDto) => {
    act.setError(null);
    setEditing(t ? { id: t.id, form: { riskId: t.riskId, option: t.option, description: t.description ?? '', owner: t.owner ?? '', dueDate: t.dueDate, status: t.status, residualRiskLevel: t.residualRiskLevel, controlIds: t.controlIds ?? [] } } : { id: null, form: blank });
  };
  const save = async () => {
    if (!editing) return;
    const { id, form } = editing;
    if (await act.run(() => (id ? ismsApi.updateRiskTreatment(id, form) : ismsApi.createRiskTreatment(form)))) setEditing(null);
  };
  const accept = async (t: RiskTreatmentDto) => {
    if (window.confirm(`Record your acceptance of the residual risk "${t.riskName}"?`) && await act.run(() => ismsApi.acceptRiskTreatment(t.id))) setNotice('Acceptance recorded.');
  };

  return (
    <IsmsPage title="Risk Treatment" subtitle="Clauses 6.1.3 and 8.3"
      actions={<button className="btn btn-primary btn-sm" onClick={() => open()}><i className="bi bi-plus-lg me-1"></i>Add treatment</button>}>
      <div className="d-flex gap-2 mb-2" style={{ maxWidth: '260px' }}>
        <SelectInput value={status} options={STATUSES} allowEmpty emptyLabel="All statuses" onChange={(v) => { setStatus(v); setPage(0); }} />
      </div>
      <LoadState state={state} />
      <Flash error={editing ? null : act.error} success={notice} onClose={() => setNotice(null)} />
      {state.data && (
        <>
          <div className="table-responsive">
            <table className="table table-sm table-hover align-middle">
              <thead><tr><th>Risk</th><th>Option</th><th>Owner</th><th>Due</th><th>Status</th><th>Residual</th><th>Acceptance</th><th></th></tr></thead>
              <tbody>
                {state.data.items.length === 0 && <tr><td colSpan={8} className="text-muted">No treatment plans.</td></tr>}
                {state.data.items.map((t) => (
                  <tr key={t.id}>
                    <td><div>{t.riskName}</div><div className="small text-muted">Level: {t.riskLevel ?? 'n/a'}; {t.controlIds?.length ?? 0} control(s)</div></td>
                    <td>{t.option.toLowerCase()}</td>
                    <td>{t.owner}</td>
                    <td>{t.dueDate}{t.overdue && <OverdueBadge />}</td>
                    <td><StatusBadge value={t.status} /></td>
                    <td>{t.residualRiskLevel?.toLowerCase() ?? '-'}</td>
                    <td className="small">{t.acceptedBy ? `${t.acceptedBy}, ${t.acceptedAt?.slice(0, 10)}` : t.option === 'ACCEPT' ? <span className="text-warning">Pending</span> : '-'}</td>
                    <td>
                      <RowActions onEdit={() => open(t)} onDelete={() => { if (window.confirm('Delete this treatment plan?')) act.run(() => ismsApi.deleteRiskTreatment(t.id)); }}
                        extra={t.option === 'ACCEPT' && !t.acceptedBy ? <button className="btn btn-outline-success" onClick={() => accept(t)}>Accept</button> : undefined} />
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <Pager page={page} size={SIZE} total={state.data.total} onPage={setPage} />
        </>
      )}
      {editing && (
        <Modal size="lg" title={editing.id ? 'Edit treatment' : 'Add treatment'} onClose={() => setEditing(null)}
          footer={<FormFooter onCancel={() => setEditing(null)} onSave={save} saving={act.busy} disabled={editing.form.riskId <= 0} />}>
          <Flash error={act.error} />
          <RiskPicker value={editing.form.riskId} onChange={(riskId) => set({ riskId })} />
          <div className="row">
            <Field className="col-md-4 mb-3" label="Option"><SelectInput value={editing.form.option} options={OPTIONS} onChange={(v) => v && set({ option: v })} /></Field>
            <Field className="col-md-4 mb-3" label="Status"><SelectInput value={editing.form.status} options={STATUSES} onChange={(v) => v && set({ status: v })} /></Field>
            <Field className="col-md-4 mb-3" label="Residual risk level"><SelectInput value={editing.form.residualRiskLevel ?? ''} options={LEVELS} allowEmpty emptyLabel="Not assessed" onChange={(v) => set({ residualRiskLevel: v || null })} /></Field>
            <Field className="col-md-6 mb-3" label="Owner"><input className="form-control form-control-sm" value={editing.form.owner} onChange={(e) => set({ owner: e.target.value })} /></Field>
            <Field className="col-md-6 mb-3" label="Due date"><input type="date" className="form-control form-control-sm" value={editing.form.dueDate ?? ''} onChange={(e) => set({ dueDate: emptyToNull(e.target.value) })} /></Field>
          </div>
          {editing.form.option === 'ACCEPT' && editing.form.status === 'COMPLETED' && !editing.id && (
            <div className="alert alert-info py-1 small">Completing an ACCEPT plan needs a recorded acceptance; save first, then use Accept.</div>
          )}
          <Field label="Description"><textarea className="form-control" rows={3} value={editing.form.description} onChange={(e) => set({ description: e.target.value })} /></Field>
          <MultiPicker label="Controls (Annex A)" options={controlOptions} selected={editing.form.controlIds} onChange={(controlIds) => set({ controlIds })} loading={controls.loading} />
        </Modal>
      )}
    </IsmsPage>
  );
};

export default IsmsRiskTreatment;
