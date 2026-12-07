import React, { useEffect, useState } from 'react';
import { ismsApi } from '../../services/ismsService';
import type { CapaKind, CapaSource, CorrectiveActionDto, CorrectiveActionRequest } from '../../services/ismsService';
import { errorMessage, Field, Flash, FormFooter, IsmsPage, LoadState, Modal, OverdueBadge, Pager, SelectInput, StatusBadge, emptyToNull, useAction, useLoad } from './IsmsShared';
import { CAPA_STEPS, allowedCapaMoves, canDeleteCapa, canEditCapa, humanize } from './ismsLogic';

const KINDS: CapaKind[] = ['NONCONFORMITY', 'IMPROVEMENT'];
const SOURCES: CapaSource[] = ['AUDIT', 'MANAGEMENT_REVIEW', 'INCIDENT', 'MONITORING', 'COMPLAINT', 'OTHER'];
const STATUSES: string[] = [...CAPA_STEPS];
const SIZE = 25;
const blank: CorrectiveActionRequest = { kind: 'NONCONFORMITY', source: 'OTHER', severity: 'MINOR', title: '', description: '', rootCause: '', correction: '', correctiveAction: '', owner: '', dueDate: null, controlId: null };

const toForm = (c: CorrectiveActionDto): CorrectiveActionRequest => ({
  kind: c.kind, source: c.source, severity: c.severity, title: c.title, description: c.description ?? '', rootCause: c.rootCause ?? '',
  correction: c.correction ?? '', correctiveAction: c.correctiveAction ?? '', owner: c.owner ?? '', dueDate: c.dueDate, controlId: c.controlId,
});

function Stepper({ status }: { status: string }) {
  const idx = CAPA_STEPS.indexOf(status as typeof CAPA_STEPS[number]);
  return (
    <ol className="list-inline mb-3">
      {CAPA_STEPS.map((s, i) => (
        <li key={s} className="list-inline-item me-3">
          <span className={`badge rounded-pill ${i < idx ? 'bg-success' : i === idx ? 'bg-primary' : 'bg-light text-muted border'}`}>{i + 1}</span>{' '}
          <span className={i === idx ? 'fw-semibold' : 'text-muted'}>{humanize(s)}</span>
        </li>
      ))}
    </ol>
  );
}

function DetailModal({ id, onClose, onChanged, onEdit }: { id: number; onClose: () => void; onChanged: () => void; onEdit: (c: CorrectiveActionDto) => void }) {
  const state = useLoad(() => ismsApi.getCorrectiveAction(id), [id]);
  const act = useAction(() => { state.reload(); onChanged(); });
  const [note, setNote] = useState('');
  const c = state.data;
  const move = async (to: string, needsNote?: boolean) => {
    if (needsNote && !note.trim()) { act.setError('An effectiveness note is required to close.'); return; }
    if (await act.run(() => ismsApi.transitionCorrectiveAction(id, to, needsNote || to === 'IMPLEMENTATION' ? note : undefined))) setNote('');
  };
  const moves = c ? allowedCapaMoves(c.status) : [];
  return (
    <Modal size="xl" title={c ? `${c.refCode} - ${c.title}` : 'Corrective action'} onClose={onClose}>
      <LoadState state={state} />
      <Flash error={act.error} onClose={() => act.setError(null)} />
      {c && (
        <>
          <Stepper status={c.status} />
          <div className="d-flex gap-2 align-items-center mb-3">
            <StatusBadge value={c.kind} /> {c.severity && <StatusBadge value={c.severity} />}
            {c.overdue && <OverdueBadge />}
            {canEditCapa(c.status) && <button className="btn btn-sm btn-outline-secondary ms-auto" onClick={() => onEdit(c)}>Edit</button>}
          </div>
          {moves.length > 0 && (
            <div className="border rounded p-2 mb-3">
              {moves.some((m) => m.needsNote) && (
                <Field label="Effectiveness note (required to close)" className="mb-2">
                  <textarea className="form-control form-control-sm" rows={2} value={note} onChange={(e) => setNote(e.target.value)} />
                </Field>
              )}
              <div className="d-flex flex-wrap gap-2">
                {moves.map((m) => (
                  <button key={m.to + m.label} className={`btn btn-sm ${m.backward ? 'btn-outline-warning' : 'btn-primary'}`} disabled={act.busy} onClick={() => move(m.to, m.needsNote)}>{m.label}</button>
                ))}
              </div>
            </div>
          )}
          <dl className="row small">
            <dt className="col-sm-2">Source</dt><dd className="col-sm-4">{humanize(c.source)}</dd>
            <dt className="col-sm-2">Owner</dt><dd className="col-sm-4">{c.owner}</dd>
            <dt className="col-sm-2">Due</dt><dd className="col-sm-4">{c.dueDate ?? '-'}</dd>
            <dt className="col-sm-2">Implemented by</dt><dd className="col-sm-4">{c.implementedBy ?? '-'}</dd>
            <dt className="col-sm-2">Verified by</dt><dd className="col-sm-4">{c.verifiedBy ? `${c.verifiedBy}, ${c.verifiedAt?.slice(0, 10)}` : '-'}</dd>
            {([['Description', c.description], ['Root cause', c.rootCause], ['Correction', c.correction], ['Corrective action', c.correctiveAction], ['Effectiveness', c.effectivenessNote]] as Array<[string, string | null]>).map(([l, v]) => (
              <React.Fragment key={l}><dt className="col-sm-2">{l}</dt><dd className="col-sm-10" style={{ whiteSpace: 'pre-wrap' }}>{v || '-'}</dd></React.Fragment>
            ))}
          </dl>
        </>
      )}
    </Modal>
  );
}

const IsmsCorrectiveActions = () => {
  const [page, setPage] = useState(0);
  const [status, setStatus] = useState('');
  const [kind, setKind] = useState('');
  const [search, setSearch] = useState('');
  const [debounced, setDebounced] = useState('');
  useEffect(() => { const t = setTimeout(() => { setDebounced(search); setPage(0); }, 300); return () => clearTimeout(t); }, [search]);
  const state = useLoad(() => ismsApi.listCorrectiveActions({ page, size: SIZE, status, kind, search: debounced }), [page, status, kind, debounced]);
  const [editing, setEditing] = useState<{ id: number | null; form: CorrectiveActionRequest } | null>(null);
  const [detailId, setDetailId] = useState<number | null>(null);
  const [exportError, setExportError] = useState<string | null>(null);
  const act = useAction(state.reload);
  const set = (patch: Partial<CorrectiveActionRequest>) => setEditing((e) => (e ? { ...e, form: { ...e.form, ...patch } } : e));

  const save = async () => {
    if (!editing) return;
    const { id, form } = editing;
    const body = form.kind === 'IMPROVEMENT' ? { ...form, severity: null } : form;
    if (await act.run(() => (id ? ismsApi.updateCorrectiveAction(id, body) : ismsApi.createCorrectiveAction(body)))) setEditing(null);
  };

  return (
    <IsmsPage title="Nonconformities & Improvement" subtitle="Clauses 10.1 and 10.2"
      actions={<>
        <button className="btn btn-outline-secondary btn-sm" onClick={() => ismsApi.exportCorrectiveActions().then(() => setExportError(null)).catch((e) => setExportError(errorMessage(e)))}><i className="bi bi-file-earmark-excel me-1"></i>Export .xlsx</button>
        <button className="btn btn-primary btn-sm" onClick={() => { act.setError(null); setEditing({ id: null, form: blank }); }}><i className="bi bi-plus-lg me-1"></i>New action</button>
      </>}>
      <div className="row g-2 mb-3">
        <div className="col-md-3"><SelectInput value={status} options={STATUSES} allowEmpty emptyLabel="All statuses" onChange={(v) => { setStatus(v); setPage(0); }} /></div>
        <div className="col-md-3"><SelectInput<string> value={kind} options={KINDS} allowEmpty emptyLabel="All kinds" onChange={(v) => { setKind(v); setPage(0); }} /></div>
        <div className="col-md-6"><input className="form-control form-control-sm" placeholder="Search" value={search} onChange={(e) => setSearch(e.target.value)} /></div>
      </div>
      <LoadState state={state} />
      <Flash error={editing ? exportError : act.error || exportError} onClose={() => { setExportError(null); act.setError(null); }} />
      {state.data && (
        <>
          <div className="table-responsive">
            <table className="table table-sm table-hover align-middle">
              <thead><tr><th>Ref</th><th>Title</th><th>Kind</th><th>Severity</th><th>Owner</th><th>Due</th><th>Status</th><th></th></tr></thead>
              <tbody>
                {state.data.items.length === 0 && <tr><td colSpan={8} className="text-muted">No corrective actions found.</td></tr>}
                {state.data.items.map((c) => (
                  <tr key={c.id}>
                    <td className="fw-semibold">{c.refCode}</td>
                    <td><button className="btn btn-link p-0 text-start" onClick={() => setDetailId(c.id)}>{c.title}</button></td>
                    <td>{humanize(c.kind)}</td>
                    <td>{c.severity ? <StatusBadge value={c.severity} /> : '-'}</td>
                    <td>{c.owner}</td>
                    <td>{c.dueDate}{c.overdue && <OverdueBadge />}</td>
                    <td><StatusBadge value={c.status} /></td>
                    <td>
                      <div className="btn-group btn-group-sm">
                        <button className="btn btn-outline-primary" aria-label="Open" onClick={() => setDetailId(c.id)}><i className="bi bi-folder2-open"></i></button>
                        {canDeleteCapa(c.status, c.auditFindingId) && <button className="btn btn-outline-danger" aria-label="Delete" onClick={() => { if (window.confirm(`Delete ${c.refCode}?`)) act.run(() => ismsApi.deleteCorrectiveAction(c.id)); }}><i className="bi bi-trash"></i></button>}
                      </div>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <Pager page={page} size={SIZE} total={state.data.total} onPage={setPage} />
        </>
      )}
      {detailId !== null && <DetailModal id={detailId} onClose={() => setDetailId(null)} onChanged={state.reload} onEdit={(c) => { setDetailId(null); act.setError(null); setEditing({ id: c.id, form: toForm(c) }); }} />}
      {editing && (
        <Modal size="lg" title={editing.id ? 'Edit corrective action' : 'New corrective action'} onClose={() => setEditing(null)}
          footer={<FormFooter onCancel={() => setEditing(null)} onSave={save} saving={act.busy} disabled={!editing.form.title.trim()} />}>
          <Flash error={act.error} />
          <div className="row">
            <Field className="col-md-4 mb-3" label="Kind"><SelectInput value={editing.form.kind} options={KINDS} onChange={(v) => v && set({ kind: v })} /></Field>
            <Field className="col-md-4 mb-3" label="Source"><SelectInput value={editing.form.source} options={SOURCES} onChange={(v) => v && set({ source: v })} /></Field>
            <Field className="col-md-4 mb-3" label="Severity">
              <select className="form-select form-select-sm" disabled={editing.form.kind === 'IMPROVEMENT'} value={editing.form.severity ?? ''} onChange={(e) => set({ severity: (e.target.value || null) as CorrectiveActionRequest['severity'] })}>
                <option value="">None</option><option value="MAJOR">Major</option><option value="MINOR">Minor</option>
              </select>
            </Field>
          </div>
          <Field label="Title"><input className="form-control" value={editing.form.title} onChange={(e) => set({ title: e.target.value })} /></Field>
          <Field label="Description"><textarea className="form-control" rows={3} value={editing.form.description} onChange={(e) => set({ description: e.target.value })} /></Field>
          <Field label="Root cause"><textarea className="form-control" rows={2} value={editing.form.rootCause} onChange={(e) => set({ rootCause: e.target.value })} /></Field>
          <Field label="Correction"><textarea className="form-control" rows={2} value={editing.form.correction} onChange={(e) => set({ correction: e.target.value })} /></Field>
          <Field label="Corrective action"><textarea className="form-control" rows={2} value={editing.form.correctiveAction} onChange={(e) => set({ correctiveAction: e.target.value })} /></Field>
          <div className="row">
            <Field className="col-md-6 mb-3" label="Owner"><input className="form-control form-control-sm" value={editing.form.owner} onChange={(e) => set({ owner: e.target.value })} /></Field>
            <Field className="col-md-6 mb-3" label="Due date"><input type="date" className="form-control form-control-sm" value={editing.form.dueDate ?? ''} onChange={(e) => set({ dueDate: emptyToNull(e.target.value) })} /></Field>
          </div>
        </Modal>
      )}
    </IsmsPage>
  );
};

export default IsmsCorrectiveActions;
