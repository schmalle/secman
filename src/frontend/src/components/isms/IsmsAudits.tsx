import React, { useState } from 'react';
import { ismsApi } from '../../services/ismsService';
import type { AuditDto, AuditRequest, FindingDto, FindingRequest, FindingType } from '../../services/ismsService';
import { errorMessage, Field, Flash, FormFooter, IsmsPage, LoadState, Modal, Pager, SelectInput, StatusBadge, emptyToNull, useAction, useLoad, PersonSelect } from './IsmsShared';
import { allowedAuditActions, canDeleteAudit, canEditFindings, humanize } from './ismsLogic';

const FINDING_TYPES: FindingType[] = ['MAJOR_NC', 'MINOR_NC', 'OBSERVATION', 'OPPORTUNITY'];
const STATUSES: string[] = ['PLANNED', 'IN_PROGRESS', 'REPORTED', 'CLOSED'];
const ACTION_LABEL: Record<string, string> = { START: 'Start audit', REPORT: 'Report', CLOSE: 'Close audit' };
const SIZE = 25;
const blankAudit: AuditRequest = { title: '', scope: '', criteria: 'ISO/IEC 27001:2022', leadAuditor: '', plannedStart: null, plannedEnd: null };
const blankFinding: FindingRequest = { findingType: 'MINOR_NC', clause: '', controlId: null, description: '' };

type FindingEdit = { id: number | null; form: FindingRequest };

/** Rows of an audit's findings with per-row raise/edit/delete; edit and delete are offered only while the audit is IN_PROGRESS. */
function FindingsTable({ findings, editable, busy, onRaise, onEdit, onDelete }: {
  findings: FindingDto[]; editable: boolean; busy: boolean;
  onRaise: (finding: FindingDto) => void; onEdit: (finding: FindingDto) => void; onDelete: (finding: FindingDto) => void;
}) {
  return (
    <table className="table table-sm align-middle">
      <thead><tr><th>Type</th><th>Clause / control</th><th>Description</th><th>Corrective action</th><th></th></tr></thead>
      <tbody>
        {findings.length === 0 && <tr><td colSpan={5} className="text-muted">No findings recorded.</td></tr>}
        {findings.map((f) => (
          <tr key={f.id}>
            <td><StatusBadge value={f.findingType} /></td>
            <td>{f.clause}{f.controlRef ? ` / ${f.controlRef}` : ''}</td>
            <td style={{ whiteSpace: 'pre-wrap' }}>{f.description}</td>
            <td>{f.correctiveActionRef ?? ((f.findingType === 'MAJOR_NC' || f.findingType === 'MINOR_NC') ? <span className="text-warning">None</span> : '-')}</td>
            <td>
              <div className="btn-group btn-group-sm">
                {!f.correctiveActionId && <button className="btn btn-outline-warning" disabled={busy} onClick={() => onRaise(f)}>Raise corrective action</button>}
                {editable && <button className="btn btn-outline-primary" aria-label="Edit finding" onClick={() => onEdit(f)}><i className="bi bi-pencil"></i></button>}
                {editable && <button className="btn btn-outline-danger" aria-label="Delete finding" onClick={() => onDelete(f)}><i className="bi bi-trash"></i></button>}
              </div>
            </td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}

/** Add/edit form for one finding; the parent owns the draft and the save call. */
function FindingEditModal({ editing, set, error, busy, onSave, onClose }: {
  editing: FindingEdit; set: (patch: Partial<FindingRequest>) => void; error: string | null; busy: boolean; onSave: () => void; onClose: () => void;
}) {
  return (
    <Modal title={editing.id ? 'Edit finding' : 'Add finding'} onClose={onClose}
      footer={<FormFooter onCancel={onClose} onSave={onSave} saving={busy} disabled={!editing.form.description.trim()} />}>
      <Flash error={error} />
      <Field help="Major or minor nonconformity means a requirement is not met; observation and opportunity are advisory." label="Type"><SelectInput value={editing.form.findingType} options={FINDING_TYPES} onChange={(v) => v && set({ findingType: v })} /></Field>
      <Field help="The ISO 27001 clause the finding relates to, for example 9.2." label="Clause"><input className="form-control form-control-sm" value={editing.form.clause} onChange={(e) => set({ clause: e.target.value })} /></Field>
      <Field help="Annex A control the finding relates to, if any." label="Control id (optional)" hint="Internal SoA control id">
        <input type="number" min={1} className="form-control form-control-sm" value={editing.form.controlId ?? ''} onChange={(e) => set({ controlId: e.target.value === '' ? null : Number(e.target.value) })} />
      </Field>
      <Field help="What was found, with the evidence for it." label="Description"><textarea className="form-control" rows={4} value={editing.form.description} onChange={(e) => set({ description: e.target.value })} /></Field>
    </Modal>
  );
}

/** Findings section of the audit detail: loads, lists and mutates findings and tells the parent when counters may have changed. */
function FindingsPanel({ audit, onChanged }: { audit: AuditDto; onChanged: () => void }) {
  const state = useLoad(() => ismsApi.listFindings(audit.id), [audit.id, audit.status]);
  const [editing, setEditing] = useState<FindingEdit | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const act = useAction(() => { state.reload(); onChanged(); });
  const editable = canEditFindings(audit.status);
  const set = (patch: Partial<FindingRequest>) => setEditing((current) => (current ? { ...current, form: { ...current.form, ...patch } } : current));
  const save = async () => {
    if (!editing) return;
    const { id, form } = editing;
    if (await act.run(() => (id ? ismsApi.updateFinding(audit.id, id, form) : ismsApi.createFinding(audit.id, form)))) setEditing(null);
  };
  const raise = async (f: FindingDto) => {
    if (await act.run(() => ismsApi.raiseAction(audit.id, f.id))) setNotice('Corrective action raised.');
  };
  const startEdit = (f: FindingDto | null) => {
    act.setError(null);
    setEditing(f ? { id: f.id, form: { findingType: f.findingType, clause: f.clause ?? '', controlId: f.controlId, description: f.description } } : { id: null, form: blankFinding });
  };
  const remove = (f: FindingDto) => { if (window.confirm('Delete this finding?')) act.run(() => ismsApi.deleteFinding(audit.id, f.id)); };

  return (
    <div className="mt-3">
      <div className="d-flex justify-content-between align-items-center mb-2">
        <h6 className="mb-0">Findings</h6>
        {editable && <button className="btn btn-primary btn-sm" onClick={() => startEdit(null)}><i className="bi bi-plus-lg me-1"></i>Add finding</button>}
      </div>
      <LoadState state={state} />
      <Flash error={editing ? null : act.error} success={notice} onClose={() => { setNotice(null); act.setError(null); }} />
      {state.data && <FindingsTable findings={state.data} editable={editable} busy={act.busy} onRaise={raise} onEdit={startEdit} onDelete={remove} />}
      {editing && <FindingEditModal editing={editing} set={set} error={act.error} busy={act.busy} onSave={save} onClose={() => setEditing(null)} />}
    </div>
  );
}

/** Full audit view: header, lifecycle buttons, the conclusion prompt required to report, and the findings. */
function DetailModal({ id, onClose, onChanged }: { id: number; onClose: () => void; onChanged: () => void }) {
  const audit = useLoad(() => ismsApi.getAudit(id), [id]);
  const refresh = () => { audit.reload(); onChanged(); };
  const act = useAction(refresh);
  const [conclusion, setConclusion] = useState<string | null>(null);
  const detail = audit.data;
  const transition = async (action: string) => {
    if (action === 'REPORT') { act.setError(null); setConclusion(detail?.conclusion ?? ''); return; }
    await act.run(() => ismsApi.transitionAudit(id, action));
  };
  const report = async () => { if (await act.run(() => ismsApi.transitionAudit(id, 'REPORT', conclusion ?? ''))) setConclusion(null); };

  return (
    <Modal size="xl" title={detail ? detail.title : 'Audit'} onClose={onClose}>
      <LoadState state={audit} />
      <Flash error={conclusion === null ? act.error : null} />
      {detail && (
        <>
          <div className="d-flex flex-wrap gap-2 align-items-center mb-3">
            <StatusBadge value={detail.status} />
            <span className="small text-muted">{detail.plannedStart} - {detail.plannedEnd}{detail.actualEnd ? ` (ended ${detail.actualEnd})` : ''}</span>
            <div className="ms-auto d-flex gap-2">
              {allowedAuditActions(detail.status).map((x) => <button key={x} className="btn btn-sm btn-primary" disabled={act.busy} onClick={() => transition(x)}>{ACTION_LABEL[x]}</button>)}
            </div>
          </div>
          <dl className="row small">
            <dt className="col-sm-2">Lead auditor</dt><dd className="col-sm-10">{detail.leadAuditor}</dd>
            <dt className="col-sm-2">Scope</dt><dd className="col-sm-10" style={{ whiteSpace: 'pre-wrap' }}>{detail.scope}</dd>
            <dt className="col-sm-2">Criteria</dt><dd className="col-sm-10" style={{ whiteSpace: 'pre-wrap' }}>{detail.criteria}</dd>
            {detail.conclusion && <><dt className="col-sm-2">Conclusion</dt><dd className="col-sm-10" style={{ whiteSpace: 'pre-wrap' }}>{detail.conclusion}</dd></>}
          </dl>
          {detail.status === 'REPORTED' && detail.openNonconformities > 0 && (
            <div className="alert alert-warning py-1 small">{detail.openNonconformities} nonconformit{detail.openNonconformities === 1 ? 'y has' : 'ies have'} no corrective action; the audit cannot be closed until they do.</div>
          )}
          <FindingsPanel audit={detail} onChanged={refresh} />
        </>
      )}
      {conclusion !== null && (
        <Modal title="Report audit" onClose={() => setConclusion(null)}
          footer={<FormFooter onCancel={() => setConclusion(null)} onSave={report} saving={act.busy} saveLabel="Report" disabled={!conclusion.trim()} />}>
          <Flash error={act.error} />
          <Field help="Overall result of the audit. Needed before it can be reported." label="Audit conclusion (required)"><textarea className="form-control" rows={5} value={conclusion} onChange={(e) => setConclusion(e.target.value)} /></Field>
        </Modal>
      )}
    </Modal>
  );
}

type AuditEdit = { id: number | null; form: AuditRequest };

/** Audit list with open/edit/delete; edit is offered only while PLANNED, delete per `canDeleteAudit`. */
function AuditTable({ audits, onOpen, onEdit, onDelete }: {
  audits: AuditDto[]; onOpen: (audit: AuditDto) => void; onEdit: (audit: AuditDto) => void; onDelete: (audit: AuditDto) => void;
}) {
  return (
    <div className="table-responsive">
      <table className="table table-sm table-hover align-middle">
        <thead><tr><th>Title</th><th>Lead auditor</th><th>Planned</th><th>Status</th><th>Findings</th><th>Open NCs</th><th></th></tr></thead>
        <tbody>
          {audits.length === 0 && <tr><td colSpan={7} className="text-muted">No audits.</td></tr>}
          {audits.map((audit) => (
            <tr key={audit.id}>
              <td><button className="btn btn-link p-0 text-start" onClick={() => onOpen(audit)}>{audit.title}</button></td>
              <td>{audit.leadAuditor}</td>
              <td>{audit.plannedStart} - {audit.plannedEnd}</td>
              <td><StatusBadge value={audit.status} /></td>
              <td>{audit.findingCount}</td>
              <td>{audit.openNonconformities > 0 ? <span className="text-danger fw-semibold">{audit.openNonconformities}</span> : 0}</td>
              <td>
                <div className="btn-group btn-group-sm">
                  <button className="btn btn-outline-primary" aria-label="Open" title="Open" onClick={() => onOpen(audit)}><i className="bi bi-folder2-open"></i></button>
                  {audit.status === 'PLANNED' && <button className="btn btn-outline-secondary" aria-label="Edit" title="Edit" onClick={() => onEdit(audit)}><i className="bi bi-pencil"></i></button>}
                  {canDeleteAudit(audit.status) && <button className="btn btn-outline-danger" aria-label="Delete" title="Delete" onClick={() => onDelete(audit)}><i className="bi bi-trash"></i></button>}
                </div>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

/** Plan/edit form for an audit; the parent owns the draft and validates dates on save. */
function AuditEditModal({ editing, set, error, busy, onSave, onClose }: {
  editing: AuditEdit; set: (patch: Partial<AuditRequest>) => void; error: string | null; busy: boolean; onSave: () => void; onClose: () => void;
}) {
  return (
    <Modal title={editing.id ? 'Edit audit' : 'Plan audit'} onClose={onClose}
      footer={<FormFooter onCancel={onClose} onSave={onSave} saving={busy} disabled={!editing.form.title.trim()} />}>
      <Flash error={error} />
      <Field help="Name of the audit." label="Title"><input className="form-control" value={editing.form.title} onChange={(e) => set({ title: e.target.value })} /></Field>
      <Field help="Which areas, processes or controls are audited." label="Scope"><textarea className="form-control" rows={3} value={editing.form.scope} onChange={(e) => set({ scope: e.target.value })} /></Field>
      <Field help="What you audit against, for example ISO 27001 clauses or internal policies." label="Criteria"><input className="form-control" value={editing.form.criteria} onChange={(e) => set({ criteria: e.target.value })} /></Field>
      <Field help="Person responsible for the audit. Should be independent of the audited area." label="Lead auditor"><PersonSelect label="Lead auditor" value={editing.form.leadAuditor} onChange={(leadAuditor) => set({ leadAuditor })} /></Field>
      <div className="row">
        <Field help="First planned day of the audit." className="col-md-6 mb-3" label="Planned start"><input type="date" className="form-control form-control-sm" value={editing.form.plannedStart ?? ''} onChange={(e) => set({ plannedStart: emptyToNull(e.target.value) })} /></Field>
        <Field help="Last planned day of the audit." className="col-md-6 mb-3" label="Planned end"><input type="date" className="form-control form-control-sm" value={editing.form.plannedEnd ?? ''} onChange={(e) => set({ plannedEnd: emptyToNull(e.target.value) })} /></Field>
      </div>
    </Modal>
  );
}

/** Internal audit page: filterable list, plan/edit modal and the detail modal with findings. */
const IsmsAudits = () => {
  const [page, setPage] = useState(0);
  const [status, setStatus] = useState('');
  const state = useLoad(() => ismsApi.listAudits({ page, size: SIZE, status }), [page, status]);
  const [editing, setEditing] = useState<AuditEdit | null>(null);
  const [detailId, setDetailId] = useState<number | null>(null);
  const [exportError, setExportError] = useState<string | null>(null);
  const act = useAction(state.reload);
  const set = (patch: Partial<AuditRequest>) => setEditing((current) => (current ? { ...current, form: { ...current.form, ...patch } } : current));

  const open = (audit?: AuditDto) => {
    act.setError(null);
    setEditing(audit ? { id: audit.id, form: { title: audit.title, scope: audit.scope ?? '', criteria: audit.criteria ?? '', leadAuditor: audit.leadAuditor ?? '', plannedStart: audit.plannedStart, plannedEnd: audit.plannedEnd } } : { id: null, form: blankAudit });
  };
  const save = async () => {
    if (!editing) return;
    const { id, form } = editing;
    if (form.plannedStart && form.plannedEnd && form.plannedEnd < form.plannedStart) { act.setError('The planned end cannot be before the planned start.'); return; }
    if (await act.run(() => (id ? ismsApi.updateAudit(id, form) : ismsApi.createAudit(form)))) setEditing(null);
  };
  const remove = (audit: AuditDto) => { if (window.confirm(`Delete audit "${audit.title}"?`)) act.run(() => ismsApi.deleteAudit(audit.id)); };

  return (
    <IsmsPage title="Internal Audits" subtitle="Clause 9.2"
      actions={<>
        <button className="btn btn-outline-secondary btn-sm" onClick={() => ismsApi.exportFindings().then(() => setExportError(null)).catch((e) => setExportError(errorMessage(e)))}><i className="bi bi-file-earmark-excel me-1"></i>Export findings</button>
        <button className="btn btn-primary btn-sm" onClick={() => open()}><i className="bi bi-plus-lg me-1"></i>Plan audit</button>
      </>}>
      <div className="mb-2" style={{ maxWidth: '260px' }}><SelectInput title="Show only audits in this status." value={status} options={STATUSES} allowEmpty emptyLabel="All statuses" onChange={(v) => { setStatus(v); setPage(0); }} /></div>
      <LoadState state={state} />
      <Flash error={editing ? exportError : act.error || exportError} onClose={() => { setExportError(null); act.setError(null); }} />
      {state.data && (
        <>
          <AuditTable audits={state.data.items} onOpen={(audit) => setDetailId(audit.id)} onEdit={open} onDelete={remove} />
          <Pager page={page} size={SIZE} total={state.data.total} onPage={setPage} />
        </>
      )}
      {detailId !== null && <DetailModal id={detailId} onClose={() => setDetailId(null)} onChanged={state.reload} />}
      {editing && <AuditEditModal editing={editing} set={set} error={act.error} busy={act.busy} onSave={save} onClose={() => setEditing(null)} />}
    </IsmsPage>
  );
};

export default IsmsAudits;
