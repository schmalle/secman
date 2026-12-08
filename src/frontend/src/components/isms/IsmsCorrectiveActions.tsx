import React, { useEffect, useState } from 'react';
import { ismsApi } from '../../services/ismsService';
import type { CapaKind, CapaSource, CorrectiveActionDto, CorrectiveActionRequest } from '../../services/ismsService';
import { errorMessage, Field, Flash, FormFooter, IsmsPage, LoadState, Modal, OverdueBadge, Pager, SelectInput, StatusBadge, emptyToNull, useAction, useLoad, PersonSelect } from './IsmsShared';
import { CAPA_STEPS, allowedCapaMoves, canDeleteCapa, canEditCapa, humanize } from './ismsLogic';
import type { CapaMove } from './ismsLogic';

const KINDS: CapaKind[] = ['NONCONFORMITY', 'IMPROVEMENT'];
const SOURCES: CapaSource[] = ['AUDIT', 'MANAGEMENT_REVIEW', 'INCIDENT', 'MONITORING', 'COMPLAINT', 'OTHER'];
const STATUSES: string[] = [...CAPA_STEPS];
const SIZE = 25;
const blank: CorrectiveActionRequest = { kind: 'NONCONFORMITY', source: 'OTHER', severity: 'MINOR', title: '', description: '', rootCause: '', correction: '', correctiveAction: '', owner: '', dueDate: null, controlId: null };

/** Copies a stored action into the editable request shape, turning nulls into empty strings for the inputs. */
const toForm = (action: CorrectiveActionDto): CorrectiveActionRequest => ({
  kind: action.kind, source: action.source, severity: action.severity, title: action.title, description: action.description ?? '', rootCause: action.rootCause ?? '',
  correction: action.correction ?? '', correctiveAction: action.correctiveAction ?? '', owner: action.owner ?? '', dueDate: action.dueDate, controlId: action.controlId,
});

/** Workflow progress: steps before the current one are done, the current one is highlighted. */
function Stepper({ status }: { status: string }) {
  const current = CAPA_STEPS.indexOf(status as typeof CAPA_STEPS[number]);
  return (
    <ol className="list-inline mb-3">
      {CAPA_STEPS.map((step, index) => (
        <li key={step} className="list-inline-item me-3">
          <span className={`badge rounded-pill ${index < current ? 'bg-success' : index === current ? 'bg-primary' : 'bg-light text-muted border'}`}>{index + 1}</span>{' '}
          <span className={index === current ? 'fw-semibold' : 'text-muted'}>{humanize(step)}</span>
        </li>
      ))}
    </ol>
  );
}

/** Buttons for the workflow steps valid from the current status, plus the note box when a step needs one. */
function MoveControls({ moves, note, onNote, busy, onMove }: {
  moves: CapaMove[]; note: string; onNote: (text: string) => void; busy: boolean; onMove: (move: CapaMove) => void;
}) {
  return (
    <div className="border rounded p-2 mb-3">
      {moves.some((m) => m.needsNote) && (
        <Field help="How you verified that the action worked." label="Effectiveness note (required to close)" className="mb-2">
          <textarea className="form-control form-control-sm" rows={2} value={note} onChange={(e) => onNote(e.target.value)} />
        </Field>
      )}
      <div className="d-flex flex-wrap gap-2">
        {moves.map((m) => (
          <button key={m.to + m.label} className={`btn btn-sm ${m.backward ? 'btn-outline-warning' : 'btn-primary'}`} disabled={busy} onClick={() => onMove(m)}>{m.label}</button>
        ))}
      </div>
    </div>
  );
}

/** Read-only fact sheet of a corrective action; empty free-text fields show a dash. */
function ActionFacts({ action }: { action: CorrectiveActionDto }) {
  const texts: Array<[string, string | null]> = [
    ['Description', action.description], ['Root cause', action.rootCause], ['Correction', action.correction],
    ['Corrective action', action.correctiveAction], ['Effectiveness', action.effectivenessNote],
  ];
  return (
    <dl className="row small">
      <dt className="col-sm-2">Source</dt><dd className="col-sm-4">{humanize(action.source)}</dd>
      <dt className="col-sm-2">Owner</dt><dd className="col-sm-4">{action.owner}</dd>
      <dt className="col-sm-2">Due</dt><dd className="col-sm-4">{action.dueDate ?? '-'}</dd>
      <dt className="col-sm-2">Implemented by</dt><dd className="col-sm-4">{action.implementedBy ?? '-'}</dd>
      <dt className="col-sm-2">Verified by</dt><dd className="col-sm-4">{action.verifiedBy ? `${action.verifiedBy}, ${action.verifiedAt?.slice(0, 10)}` : '-'}</dd>
      {texts.map(([label, text]) => (
        <React.Fragment key={label}><dt className="col-sm-2">{label}</dt><dd className="col-sm-10" style={{ whiteSpace: 'pre-wrap' }}>{text || '-'}</dd></React.Fragment>
      ))}
    </dl>
  );
}

/** Detail view with the workflow stepper; a step that closes the action needs an effectiveness note. */
function DetailModal({ id, onClose, onChanged, onEdit }: { id: number; onClose: () => void; onChanged: () => void; onEdit: (action: CorrectiveActionDto) => void }) {
  const state = useLoad(() => ismsApi.getCorrectiveAction(id), [id]);
  const act = useAction(() => { state.reload(); onChanged(); });
  const [note, setNote] = useState('');
  const action = state.data;
  const move = async ({ to, needsNote }: CapaMove) => {
    if (needsNote && !note.trim()) { act.setError('An effectiveness note is required to close.'); return; }
    if (await act.run(() => ismsApi.transitionCorrectiveAction(id, to, needsNote || to === 'IMPLEMENTATION' ? note : undefined))) setNote('');
  };
  const moves = action ? allowedCapaMoves(action.status) : [];
  return (
    <Modal size="xl" title={action ? `${action.refCode} - ${action.title}` : 'Corrective action'} onClose={onClose}>
      <LoadState state={state} />
      <Flash error={act.error} onClose={() => act.setError(null)} />
      {action && (
        <>
          <Stepper status={action.status} />
          <div className="d-flex gap-2 align-items-center mb-3">
            <StatusBadge value={action.kind} /> {action.severity && <StatusBadge value={action.severity} />}
            {action.overdue && <OverdueBadge />}
            {canEditCapa(action.status) && <button className="btn btn-sm btn-outline-secondary ms-auto" onClick={() => onEdit(action)}>Edit</button>}
          </div>
          {moves.length > 0 && <MoveControls moves={moves} note={note} onNote={setNote} busy={act.busy} onMove={move} />}
          <ActionFacts action={action} />
        </>
      )}
    </Modal>
  );
}

type ActionEdit = { id: number | null; form: CorrectiveActionRequest };

/** Status, kind and free-text filters; every change goes through the parent, which resets paging. */
function ActionFilters({ status, kind, search, onStatus, onKind, onSearch }: {
  status: string; kind: string; search: string; onStatus: (value: string) => void; onKind: (value: string) => void; onSearch: (value: string) => void;
}) {
  return (
    <div className="row g-2 mb-3">
      <div className="col-md-3"><SelectInput title="Show only actions in this status." value={status} options={STATUSES} allowEmpty emptyLabel="All statuses" onChange={onStatus} /></div>
      <div className="col-md-3"><SelectInput<string> title="Show only nonconformities or only improvements." value={kind} options={KINDS} allowEmpty emptyLabel="All kinds" onChange={onKind} /></div>
      <div className="col-md-6"><input title="Search the corrective actions." className="form-control form-control-sm" placeholder="Search" value={search} onChange={(e) => onSearch(e.target.value)} /></div>
    </div>
  );
}

/** Corrective action list; delete is offered per `canDeleteCapa`. */
function ActionTable({ actions, onOpen, onDelete }: {
  actions: CorrectiveActionDto[]; onOpen: (action: CorrectiveActionDto) => void; onDelete: (action: CorrectiveActionDto) => void;
}) {
  return (
    <div className="table-responsive">
      <table className="table table-sm table-hover align-middle">
        <thead><tr><th>Ref</th><th>Title</th><th>Kind</th><th>Severity</th><th>Owner</th><th>Due</th><th>Status</th><th></th></tr></thead>
        <tbody>
          {actions.length === 0 && <tr><td colSpan={8} className="text-muted">No corrective actions found.</td></tr>}
          {actions.map((action) => (
            <tr key={action.id}>
              <td className="fw-semibold">{action.refCode}</td>
              <td><button className="btn btn-link p-0 text-start" onClick={() => onOpen(action)}>{action.title}</button></td>
              <td>{humanize(action.kind)}</td>
              <td>{action.severity ? <StatusBadge value={action.severity} /> : '-'}</td>
              <td>{action.owner}</td>
              <td>{action.dueDate}{action.overdue && <OverdueBadge />}</td>
              <td><StatusBadge value={action.status} /></td>
              <td>
                <div className="btn-group btn-group-sm">
                  <button className="btn btn-outline-primary" aria-label="Open" onClick={() => onOpen(action)}><i className="bi bi-folder2-open"></i></button>
                  {canDeleteCapa(action.status, action.auditFindingId) && <button className="btn btn-outline-danger" aria-label="Delete" onClick={() => onDelete(action)}><i className="bi bi-trash"></i></button>}
                </div>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

/** Create/edit form; severity is disabled for improvements and dropped on save. */
function ActionEditModal({ editing, set, error, busy, onSave, onClose }: {
  editing: ActionEdit; set: (patch: Partial<CorrectiveActionRequest>) => void; error: string | null; busy: boolean; onSave: () => void; onClose: () => void;
}) {
  return (
    <Modal size="lg" title={editing.id ? 'Edit corrective action' : 'New corrective action'} onClose={onClose}
      footer={<FormFooter onCancel={onClose} onSave={onSave} saving={busy} disabled={!editing.form.title.trim()} />}>
      <Flash error={error} />
      <div className="row">
        <Field help="A nonconformity is a requirement not met; an improvement makes something better." className="col-md-4 mb-3" label="Kind"><SelectInput value={editing.form.kind} options={KINDS} onChange={(v) => v && set({ kind: v })} /></Field>
        <Field help="What triggered this action." className="col-md-4 mb-3" label="Source"><SelectInput value={editing.form.source} options={SOURCES} onChange={(v) => v && set({ source: v })} /></Field>
        <Field help="Major or minor. Applies to nonconformities only." className="col-md-4 mb-3" label="Severity">
          <select className="form-select form-select-sm" disabled={editing.form.kind === 'IMPROVEMENT'} value={editing.form.severity ?? ''} onChange={(e) => set({ severity: (e.target.value || null) as CorrectiveActionRequest['severity'] })}>
            <option value="">None</option><option value="MAJOR">Major</option><option value="MINOR">Minor</option>
          </select>
        </Field>
      </div>
      <Field help="Short name of the problem or improvement." label="Title"><input className="form-control" value={editing.form.title} onChange={(e) => set({ title: e.target.value })} /></Field>
      <Field help="What happened or what should improve." label="Description"><textarea className="form-control" rows={3} value={editing.form.description} onChange={(e) => set({ description: e.target.value })} /></Field>
      <Field help="Why it happened." label="Root cause"><textarea className="form-control" rows={2} value={editing.form.rootCause} onChange={(e) => set({ rootCause: e.target.value })} /></Field>
      <Field help="The immediate fix for this occurrence." label="Correction"><textarea className="form-control" rows={2} value={editing.form.correction} onChange={(e) => set({ correction: e.target.value })} /></Field>
      <Field help="What stops it from happening again." label="Corrective action"><textarea className="form-control" rows={2} value={editing.form.correctiveAction} onChange={(e) => set({ correctiveAction: e.target.value })} /></Field>
      <div className="row">
        <Field help="Person responsible for the action." className="col-md-6 mb-3" label="Owner"><PersonSelect label="Owner" value={editing.form.owner} onChange={(owner) => set({ owner })} /></Field>
        <Field help="When it must be finished. Past this date it counts as overdue." className="col-md-6 mb-3" label="Due date"><input type="date" className="form-control form-control-sm" value={editing.form.dueDate ?? ''} onChange={(e) => set({ dueDate: emptyToNull(e.target.value) })} /></Field>
      </div>
    </Modal>
  );
}

/** Nonconformities and improvement page; the search box is debounced 300 ms before it reloads the list. */
const IsmsCorrectiveActions = () => {
  const [page, setPage] = useState(0);
  const [status, setStatus] = useState('');
  const [kind, setKind] = useState('');
  const [search, setSearch] = useState('');
  const [debounced, setDebounced] = useState('');
  useEffect(() => { const timer = setTimeout(() => { setDebounced(search); setPage(0); }, 300); return () => clearTimeout(timer); }, [search]);
  const state = useLoad(() => ismsApi.listCorrectiveActions({ page, size: SIZE, status, kind, search: debounced }), [page, status, kind, debounced]);
  const [editing, setEditing] = useState<ActionEdit | null>(null);
  const [detailId, setDetailId] = useState<number | null>(null);
  const [exportError, setExportError] = useState<string | null>(null);
  const act = useAction(state.reload);
  const set = (patch: Partial<CorrectiveActionRequest>) => setEditing((current) => (current ? { ...current, form: { ...current.form, ...patch } } : current));

  const save = async () => {
    if (!editing) return;
    const { id, form } = editing;
    const body = form.kind === 'IMPROVEMENT' ? { ...form, severity: null } : form;
    if (await act.run(() => (id ? ismsApi.updateCorrectiveAction(id, body) : ismsApi.createCorrectiveAction(body)))) setEditing(null);
  };
  const remove = (action: CorrectiveActionDto) => { if (window.confirm(`Delete ${action.refCode}?`)) act.run(() => ismsApi.deleteCorrectiveAction(action.id)); };
  const editFromDetail = (action: CorrectiveActionDto) => { setDetailId(null); act.setError(null); setEditing({ id: action.id, form: toForm(action) }); };

  return (
    <IsmsPage title="Nonconformities & Improvement" subtitle="Clauses 10.1 and 10.2"
      actions={<>
        <button className="btn btn-outline-secondary btn-sm" onClick={() => ismsApi.exportCorrectiveActions().then(() => setExportError(null)).catch((e) => setExportError(errorMessage(e)))}><i className="bi bi-file-earmark-excel me-1"></i>Export .xlsx</button>
        <button className="btn btn-primary btn-sm" onClick={() => { act.setError(null); setEditing({ id: null, form: blank }); }}><i className="bi bi-plus-lg me-1"></i>New action</button>
      </>}>
      <ActionFilters status={status} kind={kind} search={search}
        onStatus={(value) => { setStatus(value); setPage(0); }} onKind={(value) => { setKind(value); setPage(0); }} onSearch={setSearch} />
      <LoadState state={state} />
      <Flash error={editing ? exportError : act.error || exportError} onClose={() => { setExportError(null); act.setError(null); }} />
      {state.data && (
        <>
          <ActionTable actions={state.data.items} onOpen={(action) => setDetailId(action.id)} onDelete={remove} />
          <Pager page={page} size={SIZE} total={state.data.total} onPage={setPage} />
        </>
      )}
      {detailId !== null && <DetailModal id={detailId} onClose={() => setDetailId(null)} onChanged={state.reload} onEdit={editFromDetail} />}
      {editing && <ActionEditModal editing={editing} set={set} error={act.error} busy={act.busy} onSave={save} onClose={() => setEditing(null)} />}
    </IsmsPage>
  );
};

export default IsmsCorrectiveActions;
