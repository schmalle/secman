import React, { useState } from 'react';
import { listApplications } from '../../services/applicationRegisterService';
import { processingApi } from '../../services/processingActivityService';
import type { ProcessingActivityDto, ProcessingActivityRequest, ProcessingSettings, ProcessingStatus } from '../../services/processingActivityService';
import { Field, Flash, FormFooter, IsmsPage, LoadState, Modal, MultiPicker, OverdueBadge, Pager, RowActions, SelectInput, StatusBadge, emptyToNull, useAction, useLoad } from '../isms/IsmsShared';
import { DATA_PROTECTION_ROLES } from './dataProtectionNav';

const SIZE = 50;
const STATUSES: ProcessingStatus[] = ['DRAFT', 'ACTIVE', 'RETIRED'];

const blank: ProcessingActivityRequest = {
  name: '', department: null, contact: null, jointController: null, purpose: null, legalBasis: null, dataSubjects: null,
  dataCategories: null, recipients: null, thirdCountryTransfer: false, thirdCountries: null, transferSafeguards: null,
  retention: null, securityMeasures: null, status: 'DRAFT', nextReviewOn: null, applicationIds: [],
};

type TextKey = 'department' | 'contact' | 'jointController' | 'purpose' | 'legalBasis' | 'dataSubjects' | 'dataCategories'
  | 'recipients' | 'thirdCountries' | 'transferSafeguards' | 'retention' | 'securityMeasures';
type TextField = [key: TextKey, label: string, help: string];

const BEFORE_TRANSFER: TextField[] = [
  ['jointController', 'Joint controller', 'Name and contact details of any joint controller.'],
  ['purpose', 'Purpose', 'Why the personal data is processed. Required for active entries.'],
  ['legalBasis', 'Legal basis', 'For example Art. 6(1)(b) GDPR, performance of a contract.'],
  ['dataSubjects', 'Data subjects', 'Whose data is processed, for example employees or customers. Required for active entries.'],
  ['dataCategories', 'Data categories', 'Which personal data is processed, including special categories. Required for active entries.'],
  ['recipients', 'Recipients', 'Who receives the data, including processors. Enter "None" if nobody does. Required for active entries.'],
];
const TRANSFER: TextField[] = [
  ['thirdCountries', 'Third countries', 'Countries or international organisations receiving the data.'],
  ['transferSafeguards', 'Safeguards', 'What protects the transfer, for example an adequacy decision or standard contractual clauses.'],
];
const AFTER_TRANSFER: TextField[] = [
  ['retention', 'Retention', 'When the different data categories are deleted.'],
  ['securityMeasures', 'Security measures', 'General description of the technical and organisational measures, Art. 32(1) GDPR.'],
];

type Edit = { id: number | null; original: ProcessingStatus; form: ProcessingActivityRequest };
type SetForm = (patch: Partial<ProcessingActivityRequest>) => void;

function toForm({ id: _id, reviewOverdue: _overdue, updatedAt: _updated, applications, ...fields }: ProcessingActivityDto): ProcessingActivityRequest {
  return { ...fields, applicationIds: applications.map((a) => a.id) };
}

function TextAreas({ fields, form, set }: { fields: TextField[]; form: ProcessingActivityRequest; set: SetForm }) {
  return (
    <>
      {fields.map(([key, label, help]) => (
        <Field key={key} label={label} help={help}>
          <textarea className="form-control form-control-sm" rows={2} aria-label={label} value={form[key] ?? ''} onChange={(e) => set({ [key]: e.target.value })} />
        </Field>
      ))}
    </>
  );
}

/** Add/edit form; the server decides whether an entry is complete enough to be active. */
function EditModal({ editing, set, error, busy, onSave, onClose }: {
  editing: Edit; set: SetForm; error: string | null; busy: boolean; onSave: () => void; onClose: () => void;
}) {
  const { form } = editing;
  const applications = useLoad(() => listApplications(), []);
  const options = (applications.data ?? []).map((a) => ({ id: a.id, label: `${a.name} (${a.carId})` }));
  const statuses = editing.original === 'DRAFT' ? STATUSES : STATUSES.filter((s) => s !== 'DRAFT');
  return (
    <Modal size="lg" title={editing.id ? 'Edit processing activity' : 'Add processing activity'} onClose={onClose}
      footer={<><div className="flex-grow-1"><Flash error={error} /></div><FormFooter onCancel={onClose} onSave={onSave} saving={busy} disabled={!form.name.trim()} /></>}>
      <Field label="Name" help="Short name of the processing activity, for example Payroll.">
        <input className="form-control form-control-sm" aria-label="Name" maxLength={255} value={form.name} onChange={(e) => set({ name: e.target.value })} />
      </Field>
      <div className="row">
        <Field className="col-md-6 mb-3" label="Status" help="Active entries need all mandatory details. An entry that was active can only be retired, not deleted.">
          <SelectInput title="Status" value={form.status} options={statuses} onChange={(v) => v && set({ status: v })} />
        </Field>
        <Field className="col-md-6 mb-3" label="Next review" help="When this entry should be checked again.">
          <input type="date" className="form-control form-control-sm" aria-label="Next review" value={form.nextReviewOn ?? ''} onChange={(e) => set({ nextReviewOn: emptyToNull(e.target.value) })} />
        </Field>
        <Field className="col-md-6 mb-3" label="Department" help="Department responsible for the processing.">
          <input className="form-control form-control-sm" aria-label="Department" maxLength={255} value={form.department ?? ''} onChange={(e) => set({ department: e.target.value })} />
        </Field>
        <Field className="col-md-6 mb-3" label="Contact" help="Person or mailbox to ask about this processing.">
          <input className="form-control form-control-sm" aria-label="Contact" maxLength={255} value={form.contact ?? ''} onChange={(e) => set({ contact: e.target.value })} />
        </Field>
      </div>
      <TextAreas fields={BEFORE_TRANSFER} form={form} set={set} />
      <div className="form-check mb-3">
        <input id="third-country-transfer" type="checkbox" className="form-check-input" checked={form.thirdCountryTransfer} onChange={(e) => set({ thirdCountryTransfer: e.target.checked })} />
        <label className="form-check-label" htmlFor="third-country-transfer">Data is transferred to a third country or international organisation</label>
      </div>
      {form.thirdCountryTransfer && <TextAreas fields={TRANSFER} form={form} set={set} />}
      <TextAreas fields={AFTER_TRANSFER} form={form} set={set} />
      {applications.error && <div className="alert alert-warning">{applications.error}</div>}
      <MultiPicker label="Applications" help="Applications from the Application Register used for this processing."
        options={options} selected={form.applicationIds} loading={applications.loading} onChange={(applicationIds) => set({ applicationIds })} />
    </Modal>
  );
}

/** Who changed which field, newest first. */
function HistoryModal({ activity, onClose }: { activity: ProcessingActivityDto; onClose: () => void }) {
  const [page, setPage] = useState(0);
  const state = useLoad(() => processingApi.history(activity.id, { page, size: SIZE }), [activity.id, page]);
  return (
    <Modal size="xl" title={`History: ${activity.name}`} onClose={onClose}>
      <LoadState state={state} />
      {state.data && (
        <>
          <div className="table-responsive">
            <table className="table table-sm align-top">
              <thead><tr><th>When</th><th>Who</th><th>Field</th><th>Before</th><th>After</th></tr></thead>
              <tbody>
                {state.data.items.map((h) => (
                  <tr key={h.id}>
                    <td className="text-nowrap">{new Date(h.changedAt).toLocaleString()}</td><td>{h.changedBy}</td><td>{h.field}</td>
                    <td className="text-break">{h.oldValue ?? '-'}</td><td className="text-break">{h.newValue ?? '-'}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <Pager page={page} size={SIZE} total={state.data.total} onPage={setPage} />
        </>
      )}
    </Modal>
  );
}

const SETTINGS: Array<[key: keyof ProcessingSettings, label: string, help: string]> = [
  ['controller', 'Controller', 'Name and contact details of your organisation.'],
  ['representative', 'Representative', 'Name and contact details of the representative in the EU, if there is one.'],
  ['dataProtectionOfficer', 'Data protection officer', 'Name and contact details of the data protection officer.'],
];

/** Details that apply to the whole register, Art. 30(1)(a). */
function SettingsModal({ onClose }: { onClose: () => void }) {
  const state = useLoad(() => processingApi.settings(), []);
  const [changes, setChanges] = useState<Partial<ProcessingSettings>>({});
  const act = useAction();
  const save = async () => {
    if (state.data && await act.run(() => processingApi.saveSettings({ ...state.data!, ...changes }))) onClose();
  };
  return (
    <Modal title="Controller details" onClose={onClose} footer={<FormFooter onCancel={onClose} onSave={save} saving={act.busy} disabled={!state.data} />}>
      <LoadState state={state} />
      <Flash error={act.error} />
      {state.data && SETTINGS.map(([key, label, help]) => (
        <Field key={key} label={label} help={help}>
          <textarea className="form-control form-control-sm" rows={3} aria-label={label} value={changes[key] ?? state.data![key] ?? ''} onChange={(e) => setChanges({ ...changes, [key]: e.target.value })} />
        </Field>
      ))}
    </Modal>
  );
}

function RegisterTable({ items, onEdit, onHistory, onDelete }: {
  items: ProcessingActivityDto[]; onEdit: (a: ProcessingActivityDto) => void; onHistory: (a: ProcessingActivityDto) => void; onDelete: (a: ProcessingActivityDto) => void;
}) {
  return (
    <div className="table-responsive">
      <table className="table table-sm table-hover align-middle">
        <thead><tr><th>Name</th><th>Department</th><th>Purpose</th><th>Applications</th><th>Status</th><th>Next review</th><th></th></tr></thead>
        <tbody>
          {items.length === 0 && <tr><td colSpan={7} className="text-muted">No processing activities found.</td></tr>}
          {items.map((a) => (
            <tr key={a.id}>
              <td>{a.name}</td>
              <td>{a.department}</td>
              <td><div className="text-truncate" style={{ maxWidth: '24rem' }} title={a.purpose ?? undefined}>{a.purpose}</div></td>
              <td>{a.applications.map((app) => app.label).join(', ')}</td>
              <td><StatusBadge value={a.status} /></td>
              <td>{a.nextReviewOn}{a.reviewOverdue && <OverdueBadge />}</td>
              <td>
                <RowActions onEdit={() => onEdit(a)} onDelete={a.status === 'DRAFT' ? () => onDelete(a) : undefined}
                  extra={<button className="btn btn-outline-secondary" title="History" aria-label="History" onClick={() => onHistory(a)}><i className="bi bi-clock-history"></i></button>} />
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

/** Records of processing activities (GDPR Art. 30(1)): paged list with edit, history, settings and export. */
const ProcessingRegister = () => {
  const [page, setPage] = useState(0);
  const [status, setStatus] = useState<ProcessingStatus | ''>('');
  const [search, setSearch] = useState('');
  const state = useLoad(() => processingApi.list({ page, size: SIZE, status, search }), [page, status, search]);
  const [editing, setEditing] = useState<Edit | null>(null);
  const [history, setHistory] = useState<ProcessingActivityDto | null>(null);
  const [showSettings, setShowSettings] = useState(false);
  const act = useAction(state.reload);
  const exporting = useAction();

  const open = (a?: ProcessingActivityDto) => {
    act.setError(null);
    setEditing(a ? { id: a.id, original: a.status, form: toForm(a) } : { id: null, original: 'DRAFT', form: blank });
  };
  const set: SetForm = (patch) => setEditing((current) => (current ? { ...current, form: { ...current.form, ...patch } } : current));
  const save = async () => {
    if (!editing) return;
    const { id, form } = editing;
    if (await act.run(() => (id ? processingApi.update(id, form) : processingApi.create(form)))) setEditing(null);
  };
  const remove = async (a: ProcessingActivityDto) => {
    if (window.confirm(`Delete draft "${a.name}" and its history?`)) await act.run(() => processingApi.remove(a.id));
  };

  return (
    <IsmsPage title="Records of Processing Activities" subtitle="GDPR Art. 30(1)" roles={DATA_PROTECTION_ROLES}
      denied="Access denied. The records of processing activities require the ADMIN or DPMANAGER role."
      actions={<>
        <button className="btn btn-outline-secondary btn-sm" onClick={() => setShowSettings(true)}><i className="bi bi-building me-1"></i>Controller details</button>
        <button className="btn btn-outline-secondary btn-sm" disabled={exporting.busy} onClick={() => exporting.run(processingApi.exportExcel)}><i className="bi bi-file-earmark-excel me-1"></i>Export</button>
        <button className="btn btn-primary btn-sm" onClick={() => open()}><i className="bi bi-plus-lg me-1"></i>Add processing activity</button>
      </>}>
      <div className="row g-2 mb-3">
        <div className="col-md-4">
          <input type="search" className="form-control form-control-sm" placeholder="Search name, department or purpose" aria-label="Search" value={search} onChange={(e) => { setSearch(e.target.value); setPage(0); }} />
        </div>
        <div className="col-md-2">
          <SelectInput title="Filter by status" value={status} options={STATUSES} allowEmpty emptyLabel="Any status" onChange={(v) => { setStatus(v); setPage(0); }} />
        </div>
      </div>
      <LoadState state={state} />
      <Flash error={(editing ? null : act.error) || exporting.error} />
      {state.data && (
        <>
          <RegisterTable items={state.data.items} onEdit={open} onHistory={setHistory} onDelete={remove} />
          <Pager page={page} size={SIZE} total={state.data.total} onPage={setPage} />
        </>
      )}
      {editing && <EditModal editing={editing} set={set} error={act.error} busy={act.busy} onSave={save} onClose={() => setEditing(null)} />}
      {history && <HistoryModal activity={history} onClose={() => setHistory(null)} />}
      {showSettings && <SettingsModal onClose={() => setShowSettings(false)} />}
    </IsmsPage>
  );
};

export default ProcessingRegister;
