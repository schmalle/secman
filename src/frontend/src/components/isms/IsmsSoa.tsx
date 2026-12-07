import React, { useEffect, useState } from 'react';
import { ismsApi, listRequirementOptions } from '../../services/ismsService';
import type { ImplStatus, SoaControlDto, SoaUpdateRequest, Theme } from '../../services/ismsService';
import { errorMessage, Field, Flash, FormFooter, IsmsPage, LoadState, Modal, MultiPicker, SelectInput, StatusBadge, emptyToNull, useAction, useLoad } from './IsmsShared';
import { clampPercent, formatPercent, humanize, soaValidationError } from './ismsLogic';

const THEMES: Theme[] = ['ORGANIZATIONAL', 'PEOPLE', 'PHYSICAL', 'TECHNOLOGICAL'];
const STATUSES: ImplStatus[] = ['NOT_STARTED', 'PLANNED', 'PARTIAL', 'IMPLEMENTED'];

type Option = { id: number; label: string };

function useRiskOptions(selected: number[]): Option[] {
  const [opts, setOpts] = useState<Option[]>([]);
  useEffect(() => {
    ismsApi.listRisks({ size: 200 }).then((p) => setOpts(p.items.map((r) => ({ id: r.id, label: `${r.name} (${r.riskLevel ?? 'n/a'})` })))).catch(() => setOpts([]));
  }, []);
  return opts.length ? opts : selected.map((id) => ({ id, label: `#${id}` }));
}

function EditModal({ control, onClose, onSaved }: { control: SoaControlDto; onClose: () => void; onSaved: () => void }) {
  const [form, setForm] = useState<SoaUpdateRequest>({
    applicable: control.applicable, justification: control.justification ?? '', implementationStatus: control.implementationStatus,
    owner: control.owner ?? '', evidence: control.evidence ?? '', lastReviewedOn: control.lastReviewedOn,
    requirementIds: control.requirementIds ?? [], riskIds: control.riskIds ?? [], documentIds: control.documentIds ?? [],
  });
  const [reqs, setReqs] = useState<Option[]>([]);
  const [docs, setDocs] = useState<Option[]>([]);
  const [loadingOpts, setLoadingOpts] = useState(true);
  const risks = useRiskOptions(form.riskIds);
  const act = useAction(onSaved);
  const set = (patch: Partial<SoaUpdateRequest>) => setForm((f) => ({ ...f, ...patch }));

  useEffect(() => {
    // Pickers are conveniences: a failure leaves the ids as "#id" chips rather than blocking the edit.
    Promise.allSettled([
      listRequirementOptions(),
      ismsApi.listDocuments({ size: 200 }).then((p) => p.items.map((d) => ({ id: d.id, label: `${d.docCode} ${d.title}` }))),
    ]).then(([r, d]) => {
      if (r.status === 'fulfilled') setReqs(r.value);
      if (d.status === 'fulfilled') setDocs(d.value);
    }).finally(() => setLoadingOpts(false));
  }, []);

  const clientError = soaValidationError(form.applicable, form.justification);
  const save = async () => {
    if (clientError) { act.setError(clientError); return; }
    await act.run(() => ismsApi.updateSoaControl(control.id, { ...form, justification: form.applicable ? form.justification : form.justification.trim() }));
  };
  return (
    <Modal size="lg" title={`${control.controlRef} ${control.title}`} onClose={onClose}
      footer={<FormFooter onCancel={onClose} onSave={save} saving={act.busy} />}>
      <Flash error={act.error} />
      <div className="form-check form-switch mb-3">
        <input id="soa-app" type="checkbox" className="form-check-input" checked={form.applicable} onChange={(e) => set({ applicable: e.target.checked })} />
        <label htmlFor="soa-app" className="form-check-label">Applicable</label>
      </div>
      <Field label={form.applicable ? 'Justification (optional)' : 'Justification for exclusion (required)'}>
        <textarea className={`form-control ${clientError ? 'is-invalid' : ''}`} rows={3} value={form.justification} onChange={(e) => set({ justification: e.target.value })} />
      </Field>
      <div className="row">
        <Field className="col-md-4 mb-3" label="Implementation status"><SelectInput value={form.implementationStatus} options={STATUSES} onChange={(v) => v && set({ implementationStatus: v })} /></Field>
        <Field className="col-md-4 mb-3" label="Owner"><input className="form-control form-control-sm" value={form.owner} onChange={(e) => set({ owner: e.target.value })} /></Field>
        <Field className="col-md-4 mb-3" label="Last reviewed"><input type="date" className="form-control form-control-sm" value={form.lastReviewedOn ?? ''} onChange={(e) => set({ lastReviewedOn: emptyToNull(e.target.value) })} /></Field>
      </div>
      <Field label="Evidence"><textarea className="form-control" rows={2} value={form.evidence} onChange={(e) => set({ evidence: e.target.value })} /></Field>
      <MultiPicker label="Linked requirements" options={reqs} selected={form.requirementIds} onChange={(requirementIds) => set({ requirementIds })} loading={loadingOpts} />
      <MultiPicker label="Linked risks" options={risks} selected={form.riskIds} onChange={(riskIds) => set({ riskIds })} loading={loadingOpts} />
      <MultiPicker label="Linked documents" options={docs} selected={form.documentIds} onChange={(documentIds) => set({ documentIds })} loading={loadingOpts} />
    </Modal>
  );
}

const IsmsSoa = () => {
  const [theme, setTheme] = useState<Theme | ''>('');
  const [status, setStatus] = useState<ImplStatus | ''>('');
  const [applicable, setApplicable] = useState('');
  const [search, setSearch] = useState('');
  const [debounced, setDebounced] = useState('');
  useEffect(() => { const t = setTimeout(() => setDebounced(search), 250); return () => clearTimeout(t); }, [search]);
  const state = useLoad(() => ismsApi.listSoa({ theme, status, applicable, search: debounced }), [theme, status, applicable, debounced]);
  // Summary covers the whole SoA, independent of the filters.
  const all = useLoad(() => ismsApi.listSoa({}), []);
  const [editing, setEditing] = useState<SoaControlDto | null>(null);
  const [exportError, setExportError] = useState<string | null>(null);

  const total = all.data?.length ?? 0;
  const applicableRows = (all.data ?? []).filter((c) => c.applicable);
  const implemented = applicableRows.filter((c) => c.implementationStatus === 'IMPLEMENTED').length;
  const pct = applicableRows.length ? (implemented * 100) / applicableRows.length : 0;

  const groups = THEMES.map((t) => ({ theme: t, rows: (state.data ?? []).filter((c) => c.theme === t) })).filter((g) => g.rows.length > 0);

  return (
    <IsmsPage title="Statement of Applicability" subtitle="Clause 6.1.3, ISO/IEC 27001:2022 Annex A"
      actions={<button className="btn btn-outline-secondary btn-sm" onClick={() => ismsApi.exportSoa().then(() => setExportError(null)).catch((e) => setExportError(errorMessage(e)))}><i className="bi bi-file-earmark-excel me-1"></i>Export .xlsx</button>}>
      <Flash error={exportError} onClose={() => setExportError(null)} />
      <div className="card mb-3"><div className="card-body py-2">
        <div className="d-flex justify-content-between small"><span>Implementation (applicable controls): {implemented} of {applicableRows.length}; {total - applicableRows.length} not applicable</span><strong>{formatPercent(pct)}</strong></div>
        <div className="progress" style={{ height: '8px' }}><div className="progress-bar bg-success" style={{ width: `${clampPercent(pct)}%` }}></div></div>
      </div></div>
      <div className="row g-2 mb-3">
        <div className="col-md-3"><SelectInput value={theme} options={THEMES} allowEmpty emptyLabel="All themes" onChange={setTheme} /></div>
        <div className="col-md-3"><SelectInput value={status} options={STATUSES} allowEmpty emptyLabel="All statuses" onChange={setStatus} /></div>
        <div className="col-md-2">
          <select className="form-select form-select-sm" aria-label="Applicability" value={applicable} onChange={(e) => setApplicable(e.target.value)}>
            <option value="">Applicable: any</option><option value="true">Applicable</option><option value="false">Not applicable</option>
          </select>
        </div>
        <div className="col-md-4"><input className="form-control form-control-sm" placeholder="Search controls" value={search} onChange={(e) => setSearch(e.target.value)} /></div>
      </div>
      <LoadState state={state} />
      {state.data && groups.length === 0 && <div className="text-muted">No controls match the filters.</div>}
      {groups.map((g) => (
        <div key={g.theme} className="mb-4">
          <h6 className="text-uppercase text-muted small">{humanize(g.theme)} controls ({g.rows.length})</h6>
          <div className="table-responsive">
            <table className="table table-sm table-hover align-middle">
              <thead><tr><th style={{ width: '6rem' }}>Ref</th><th>Title</th><th>Applicable</th><th>Status</th><th>Owner</th><th>Links</th><th></th></tr></thead>
              <tbody>
                {g.rows.map((c) => (
                  <tr key={c.id}>
                    <td className="fw-semibold">{c.controlRef}</td>
                    <td>{c.title}{!c.applicable && c.justification && <div className="small text-muted">{c.justification}</div>}</td>
                    <td>{c.applicable ? 'Yes' : <span className="text-muted">No</span>}</td>
                    <td>{c.applicable ? <StatusBadge value={c.implementationStatus} /> : '-'}</td>
                    <td>{c.owner}</td>
                    <td className="small text-muted">{(c.requirementIds?.length ?? 0)} req / {(c.riskIds?.length ?? 0)} risk / {(c.documentIds?.length ?? 0)} doc</td>
                    <td><button className="btn btn-outline-primary btn-sm" aria-label={`Edit ${c.controlRef}`} onClick={() => setEditing(c)}><i className="bi bi-pencil"></i></button></td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      ))}
      {editing && <EditModal control={editing} onClose={() => setEditing(null)} onSaved={() => { setEditing(null); state.reload(); all.reload(); }} />}
    </IsmsPage>
  );
};

export default IsmsSoa;
