import React, { useEffect, useState } from 'react';
import { ismsApi } from '../../services/ismsService';
import type { RiskLevel, RiskPickerDto, RiskTreatmentDto, RiskTreatmentRequest, TreatmentOption, TreatmentStatus } from '../../services/ismsService';
import { Field, Flash, FormFooter, IsmsPage, LoadState, Modal, MultiPicker, OverdueBadge, Pager, RowActions, SelectInput, StatusBadge, emptyToNull, useAction, useLoad, PersonSelect } from './IsmsShared';
import { useClientHasRole } from '../../utils/useClientAuth';

const OPTIONS: TreatmentOption[] = ['MITIGATE', 'ACCEPT', 'TRANSFER', 'AVOID'];
const STATUSES: TreatmentStatus[] = ['PLANNED', 'IN_PROGRESS', 'COMPLETED', 'CANCELLED'];
const LEVELS: RiskLevel[] = ['LOW', 'MEDIUM', 'HIGH', 'CRITICAL'];
const SIZE = 50;
const blank: RiskTreatmentRequest = { riskId: 0, option: 'MITIGATE', description: '', owner: '', dueDate: null, status: 'PLANNED', residualRiskLevel: null, controlIds: [] };

/** Debounced (250 ms) risk search; keeps an unresolved current id selectable as "Risk #id" so editing never drops the link. */
function RiskPicker({ value, onChange }: { value: number; onChange: (id: number) => void }) {
  const [query, setQuery] = useState('');
  const [items, setItems] = useState<RiskPickerDto[]>([]);
  useEffect(() => {
    const timer = setTimeout(() => { ismsApi.listRisks({ search: query, size: 20 }).then((page) => setItems(page.items)).catch(() => setItems([])); }, 250);
    return () => clearTimeout(timer);
  }, [query]);
  return (
    <Field help="The assessed risk this plan treats. Type to search, then select one." label="Risk">
      <input className="form-control form-control-sm mb-1" placeholder="Search risks" value={query} onChange={(e) => setQuery(e.target.value)} />
      <select className="form-select form-select-sm" size={4} value={value || ''} onChange={(e) => onChange(Number(e.target.value))}>
        {value > 0 && !items.some((risk) => risk.id === value) && <option value={value}>Risk #{value}</option>}
        {items.map((risk) => <option key={risk.id} value={risk.id}>{risk.name} ({risk.riskLevel ?? 'n/a'})</option>)}
      </select>
      {items.length === 0 && <div className="form-text">No risk found. Risks are recorded in Risk Management.</div>}
    </Field>
  );
}

type TreatmentEdit = { id: number | null; form: RiskTreatmentRequest };

/** Treatment list; accept is offered only for ACCEPT plans nobody has accepted yet. */
function TreatmentTable({ treatments, onEdit, onDelete, onAccept }: {
  treatments: RiskTreatmentDto[]; onEdit: (treatment: RiskTreatmentDto) => void; onDelete: (treatment: RiskTreatmentDto) => void; onAccept: (treatment: RiskTreatmentDto) => void;
}) {
  return (
    <div className="table-responsive">
      <table className="table table-sm table-hover align-middle">
        <thead><tr><th>Risk</th><th>Option</th><th>Owner</th><th>Due</th><th>Status</th><th>Residual</th><th>Acceptance</th><th></th></tr></thead>
        <tbody>
          {treatments.length === 0 && <tr><td colSpan={8} className="text-muted">No treatment plans.</td></tr>}
          {treatments.map((treatment) => (
            <tr key={treatment.id}>
              <td><div>{treatment.riskName}</div><div className="small text-muted">Level: {treatment.riskLevel ?? 'n/a'}; {treatment.controlIds?.length ?? 0} control(s)</div></td>
              <td>{treatment.option.toLowerCase()}</td>
              <td>{treatment.owner}</td>
              <td>{treatment.dueDate}{treatment.overdue && <OverdueBadge />}</td>
              <td><StatusBadge value={treatment.status} /></td>
              <td>{treatment.residualRiskLevel?.toLowerCase() ?? '-'}</td>
              <td className="small">{treatment.acceptedBy ? `${treatment.acceptedBy}, ${treatment.acceptedAt?.slice(0, 10)}` : treatment.option === 'ACCEPT' ? <span className="text-warning">Pending</span> : '-'}</td>
              <td>
                <RowActions onEdit={() => onEdit(treatment)} onDelete={() => onDelete(treatment)}
                  extra={treatment.option === 'ACCEPT' && !treatment.acceptedBy ? <button className="btn btn-outline-success" onClick={() => onAccept(treatment)}>Accept</button> : undefined} />
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

/** Add/edit form for a treatment plan; acceptance of an ACCEPT plan is recorded separately after the first save. */
function TreatmentEditModal({ editing, set, error, busy, controlOptions, controlsLoading, onSave, onClose }: {
  editing: TreatmentEdit; set: (patch: Partial<RiskTreatmentRequest>) => void; error: string | null; busy: boolean;
  controlOptions: Array<{ id: number; label: string }>; controlsLoading: boolean; onSave: () => void; onClose: () => void;
}) {
  return (
    <Modal size="lg" title={editing.id ? 'Edit treatment' : 'Add treatment'} onClose={onClose}
      footer={<FormFooter onCancel={onClose} onSave={onSave} saving={busy} disabled={editing.form.riskId <= 0} />}>
      <Flash error={error} />
      <RiskPicker value={editing.form.riskId} onChange={(riskId) => set({ riskId })} />
      <div className="row">
        <Field help="Mitigate reduces the risk, accept keeps it knowingly, transfer shifts it (for example insurance), avoid stops the activity." className="col-md-4 mb-3" label="Option"><SelectInput value={editing.form.option} options={OPTIONS} onChange={(v) => v && set({ option: v })} /></Field>
        <Field help="Progress of the treatment. Planned and in progress count as open." className="col-md-4 mb-3" label="Status"><SelectInput value={editing.form.status} options={STATUSES} onChange={(v) => v && set({ status: v })} /></Field>
        <Field help="The risk that remains once the treatment is done." className="col-md-4 mb-3" label="Residual risk level"><SelectInput value={editing.form.residualRiskLevel ?? ''} options={LEVELS} allowEmpty emptyLabel="Not assessed" onChange={(v) => set({ residualRiskLevel: v || null })} /></Field>
        <Field help="Person accountable for carrying out the treatment." className="col-md-6 mb-3" label="Owner"><PersonSelect label="Owner" value={editing.form.owner} onChange={(owner) => set({ owner })} /></Field>
        <Field help="When the treatment must be finished. Past this date it counts as overdue." className="col-md-6 mb-3" label="Due date"><input type="date" className="form-control form-control-sm" value={editing.form.dueDate ?? ''} onChange={(e) => set({ dueDate: emptyToNull(e.target.value) })} /></Field>
      </div>
      {editing.form.option === 'ACCEPT' && editing.form.status === 'COMPLETED' && !editing.id && (
        <div className="alert alert-info py-1 small">Completing an ACCEPT plan needs a recorded acceptance; save first, then use Accept.</div>
      )}
      <Field help="What will be done." label="Description"><textarea className="form-control" rows={3} value={editing.form.description} onChange={(e) => set({ description: e.target.value })} /></Field>
      <MultiPicker help="Annex A controls used to treat the risk." label="Controls (Annex A)" options={controlOptions} selected={editing.form.controlIds} onChange={(controlIds) => set({ controlIds })} loading={controlsLoading} />
    </Modal>
  );
}

/** Risk treatment page (clauses 6.1.3 and 8.3): status-filtered list, add/edit modal and risk-owner acceptance. */
const IsmsRiskTreatment = () => {
  // Mirrors @Secured on /api/risks; ISMS_MANAGER alone can plan treatments but not record risks.
  const mayAddRisks = useClientHasRole(['ADMIN', 'RISK', 'SECCHAMPION']);
  const [page, setPage] = useState(0);
  const [status, setStatus] = useState<TreatmentStatus | ''>('');
  const state = useLoad(() => ismsApi.listRiskTreatments({ page, size: SIZE, status }), [page, status]);
  const controls = useLoad(() => ismsApi.listSoa({}), []);
  const [editing, setEditing] = useState<TreatmentEdit | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const act = useAction(state.reload);
  const set = (patch: Partial<RiskTreatmentRequest>) => setEditing((current) => (current ? { ...current, form: { ...current.form, ...patch } } : current));
  const controlOptions = (controls.data ?? []).map((control) => ({ id: control.id, label: `${control.controlRef} ${control.title}` }));

  const open = (treatment?: RiskTreatmentDto) => {
    act.setError(null);
    setEditing(treatment ? { id: treatment.id, form: { riskId: treatment.riskId, option: treatment.option, description: treatment.description ?? '', owner: treatment.owner ?? '', dueDate: treatment.dueDate, status: treatment.status, residualRiskLevel: treatment.residualRiskLevel, controlIds: treatment.controlIds ?? [] } } : { id: null, form: blank });
  };
  const save = async () => {
    if (!editing) return;
    const { id, form } = editing;
    if (await act.run(() => (id ? ismsApi.updateRiskTreatment(id, form) : ismsApi.createRiskTreatment(form)))) setEditing(null);
  };
  const accept = async (treatment: RiskTreatmentDto) => {
    if (window.confirm(`Record your acceptance of the residual risk "${treatment.riskName}"?`) && await act.run(() => ismsApi.acceptRiskTreatment(treatment.id))) setNotice('Acceptance recorded.');
  };
  const remove = (treatment: RiskTreatmentDto) => { if (window.confirm('Delete this treatment plan?')) act.run(() => ismsApi.deleteRiskTreatment(treatment.id)); };

  return (
    <IsmsPage title="Risk Treatment" subtitle="Clauses 6.1.3 and 8.3"
      actions={<>
        {mayAddRisks && <a className="btn btn-outline-primary btn-sm" href="/risks" title="Opens Risk Management, where risks are recorded. Come back here to plan the treatment."><i className="bi bi-box-arrow-up-right me-1"></i>Add risk</a>}
        <button className="btn btn-primary btn-sm" title="Plan how to handle one recorded risk." onClick={() => open()}><i className="bi bi-plus-lg me-1"></i>Add treatment</button>
      </>}>
      <p className="small text-muted">
        A treatment plan belongs to a risk from <strong>Risk Management</strong> (Compliance tab). Record the risk there first, then add its treatment here.
        {!mayAddRisks && ' Recording risks needs the RISK, SECCHAMPION or ADMIN role.'}
      </p>
      <div className="d-flex gap-2 mb-2" style={{ maxWidth: '260px' }}>
        <SelectInput title="Show only treatments with this status." value={status} options={STATUSES} allowEmpty emptyLabel="All statuses" onChange={(v) => { setStatus(v); setPage(0); }} />
      </div>
      <LoadState state={state} />
      <Flash error={editing ? null : act.error} success={notice} onClose={() => setNotice(null)} />
      {state.data && (
        <>
          <TreatmentTable treatments={state.data.items} onEdit={open} onDelete={remove} onAccept={accept} />
          <Pager page={page} size={SIZE} total={state.data.total} onPage={setPage} />
        </>
      )}
      {editing && <TreatmentEditModal editing={editing} set={set} error={act.error} busy={act.busy} controlOptions={controlOptions} controlsLoading={controls.loading} onSave={save} onClose={() => setEditing(null)} />}
    </IsmsPage>
  );
};

export default IsmsRiskTreatment;
