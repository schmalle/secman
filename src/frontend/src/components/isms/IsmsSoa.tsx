import React, { useEffect, useState } from 'react';
import { ismsApi, listRequirementOptions } from '../../services/ismsService';
import type { ImplStatus, SoaControlDto, SoaUpdateRequest, Theme } from '../../services/ismsService';
import { errorMessage, Field, Flash, FormFooter, IsmsPage, LoadState, Modal, MultiPicker, SelectInput, StatusBadge, emptyToNull, useAction, useLoad, PersonSelect } from './IsmsShared';
import { clampPercent, formatPercent, humanize, soaValidationError } from './ismsLogic';

const THEMES: Theme[] = ['ORGANIZATIONAL', 'PEOPLE', 'PHYSICAL', 'TECHNOLOGICAL'];
const STATUSES: ImplStatus[] = ['NOT_STARTED', 'PLANNED', 'PARTIAL', 'IMPLEMENTED'];

type Option = { id: number; label: string };

/** Risk picker options (first 200 risks); falls back to bare "#id" labels so existing links stay visible if the load fails. */
function useRiskOptions(selected: number[]): Option[] {
  const [options, setOptions] = useState<Option[]>([]);
  useEffect(() => {
    ismsApi.listRisks({ size: 200 }).then((page) => setOptions(page.items.map((risk) => ({ id: risk.id, label: `${risk.name} (${risk.riskLevel ?? 'n/a'})` })))).catch(() => setOptions([]));
  }, []);
  return options.length ? options : selected.map((id) => ({ id, label: `#${id}` }));
}

/** Requirement and document picker options, loaded once on mount. */
function useLinkOptions(): { reqs: Option[]; docs: Option[]; loading: boolean } {
  const [reqs, setReqs] = useState<Option[]>([]);
  const [docs, setDocs] = useState<Option[]>([]);
  const [loading, setLoading] = useState(true);
  useEffect(() => {
    // Pickers are conveniences: a failure leaves the ids as "#id" chips rather than blocking the edit.
    Promise.allSettled([
      listRequirementOptions(),
      ismsApi.listDocuments({ size: 200 }).then((page) => page.items.map((doc) => ({ id: doc.id, label: `${doc.docCode} ${doc.title}` }))),
    ]).then(([requirements, documents]) => {
      if (requirements.status === 'fulfilled') setReqs(requirements.value);
      if (documents.status === 'fulfilled') setDocs(documents.value);
    }).finally(() => setLoading(false));
  }, []);
  return { reqs, docs, loading };
}

/** Edit form for one control. A non-applicable control must carry a justification, checked here before the backend re-checks. */
function EditModal({ control, onClose, onSaved }: { control: SoaControlDto; onClose: () => void; onSaved: () => void }) {
  const [form, setForm] = useState<SoaUpdateRequest>({
    applicable: control.applicable, justification: control.justification ?? '', implementationStatus: control.implementationStatus,
    owner: control.owner ?? '', evidence: control.evidence ?? '', lastReviewedOn: control.lastReviewedOn,
    requirementIds: control.requirementIds ?? [], riskIds: control.riskIds ?? [], documentIds: control.documentIds ?? [],
  });
  const { reqs, docs, loading: loadingOpts } = useLinkOptions();
  const risks = useRiskOptions(form.riskIds);
  const act = useAction(onSaved);
  const set = (patch: Partial<SoaUpdateRequest>) => setForm((current) => ({ ...current, ...patch }));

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
        <input title="Switch off to exclude this Annex A control. You then have to give a justification." id="soa-app" type="checkbox" className="form-check-input" checked={form.applicable} onChange={(e) => set({ applicable: e.target.checked })} />
        <label htmlFor="soa-app" className="form-check-label">Applicable</label>
      </div>
      <Field help="Why the control applies or does not. Required when you exclude a control." label={form.applicable ? 'Justification (optional)' : 'Justification for exclusion (required)'}>
        <textarea className={`form-control ${clientError ? 'is-invalid' : ''}`} rows={3} value={form.justification} onChange={(e) => set({ justification: e.target.value })} />
      </Field>
      <div className="row">
        <Field help="How far the control is in place. Only Implemented counts towards the dashboard percentage." className="col-md-4 mb-3" label="Implementation status"><SelectInput value={form.implementationStatus} options={STATUSES} onChange={(v) => v && set({ implementationStatus: v })} /></Field>
        <Field help="Person accountable for this control." className="col-md-4 mb-3" label="Owner"><PersonSelect label="Owner" value={form.owner} onChange={(owner) => set({ owner })} /></Field>
        <Field help="When someone last checked that this entry is still true." className="col-md-4 mb-3" label="Last reviewed"><input type="date" className="form-control form-control-sm" value={form.lastReviewedOn ?? ''} onChange={(e) => set({ lastReviewedOn: emptyToNull(e.target.value) })} /></Field>
      </div>
      <Field help="Where an auditor can see that the control works: records, tickets, configurations." label="Evidence"><textarea className="form-control" rows={2} value={form.evidence} onChange={(e) => set({ evidence: e.target.value })} /></Field>
      <MultiPicker help="Requirements that this control satisfies." label="Linked requirements" options={reqs} selected={form.requirementIds} onChange={(requirementIds) => set({ requirementIds })} loading={loadingOpts} />
      <MultiPicker help="Risks that this control reduces." label="Linked risks" options={risks} selected={form.riskIds} onChange={(riskIds) => set({ riskIds })} loading={loadingOpts} />
      <MultiPicker help="Policies and procedures that describe this control." label="Linked documents" options={docs} selected={form.documentIds} onChange={(documentIds) => set({ documentIds })} loading={loadingOpts} />
    </Modal>
  );
}

/** Implementation progress over applicable controls, independent of the list filters. */
function ProgressSummary({ controls }: { controls: SoaControlDto[] }) {
  const applicableRows = controls.filter((control) => control.applicable);
  const implemented = applicableRows.filter((control) => control.implementationStatus === 'IMPLEMENTED').length;
  const percent = applicableRows.length ? (implemented * 100) / applicableRows.length : 0;
  return (
    <div className="card mb-3"><div className="card-body py-2">
      <div className="d-flex justify-content-between small"><span>Implementation (applicable controls): {implemented} of {applicableRows.length}; {controls.length - applicableRows.length} not applicable</span><strong>{formatPercent(percent)}</strong></div>
      <div className="progress" style={{ height: '8px' }}><div className="progress-bar bg-success" style={{ width: `${clampPercent(percent)}%` }}></div></div>
    </div></div>
  );
}

/** Theme, status, applicability and free-text filters. */
function SoaFilters({ theme, status, applicable, search, onTheme, onStatus, onApplicable, onSearch }: {
  theme: Theme | ''; status: ImplStatus | ''; applicable: string; search: string;
  onTheme: (value: Theme | '') => void; onStatus: (value: ImplStatus | '') => void; onApplicable: (value: string) => void; onSearch: (value: string) => void;
}) {
  return (
    <div className="row g-2 mb-3">
      <div className="col-md-3"><SelectInput title="Show one of the four Annex A themes." value={theme} options={THEMES} allowEmpty emptyLabel="All themes" onChange={onTheme} /></div>
      <div className="col-md-3"><SelectInput title="Show only controls with this implementation status." value={status} options={STATUSES} allowEmpty emptyLabel="All statuses" onChange={onStatus} /></div>
      <div className="col-md-2">
        <select title="Show applicable or excluded controls." className="form-select form-select-sm" aria-label="Applicability" value={applicable} onChange={(e) => onApplicable(e.target.value)}>
          <option value="">Applicable: any</option><option value="true">Applicable</option><option value="false">Not applicable</option>
        </select>
      </div>
      <div className="col-md-4"><input title="Matches the control number or title." className="form-control form-control-sm" placeholder="Search controls" value={search} onChange={(e) => onSearch(e.target.value)} /></div>
    </div>
  );
}

/** One theme's controls as a table. */
function ThemeGroup({ theme, rows, onEdit }: { theme: Theme; rows: SoaControlDto[]; onEdit: (control: SoaControlDto) => void }) {
  return (
    <div className="mb-4">
      <h6 className="text-uppercase text-muted small">{humanize(theme)} controls ({rows.length})</h6>
      <div className="table-responsive">
        <table className="table table-sm table-hover align-middle">
          <thead><tr><th style={{ width: '6rem' }}>Ref</th><th>Title</th><th>Applicable</th><th>Status</th><th>Owner</th><th>Links</th><th></th></tr></thead>
          <tbody>
            {rows.map((control) => (
              <tr key={control.id}>
                <td className="fw-semibold">{control.controlRef}</td>
                <td>{control.title}{!control.applicable && control.justification && <div className="small text-muted">{control.justification}</div>}</td>
                <td>{control.applicable ? 'Yes' : <span className="text-muted">No</span>}</td>
                <td>{control.applicable ? <StatusBadge value={control.implementationStatus} /> : '-'}</td>
                <td>{control.owner}</td>
                <td className="small text-muted">{(control.requirementIds?.length ?? 0)} req / {(control.riskIds?.length ?? 0)} risk / {(control.documentIds?.length ?? 0)} doc</td>
                <td><button className="btn btn-outline-primary btn-sm" aria-label={`Edit ${control.controlRef}`} onClick={() => onEdit(control)}><i className="bi bi-pencil"></i></button></td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
}

/** Statement of Applicability page: filterable controls grouped by Annex A theme (search is debounced 250 ms). */
const IsmsSoa = () => {
  const [theme, setTheme] = useState<Theme | ''>('');
  const [status, setStatus] = useState<ImplStatus | ''>('');
  const [applicable, setApplicable] = useState('');
  const [search, setSearch] = useState('');
  const [debounced, setDebounced] = useState('');
  useEffect(() => { const timer = setTimeout(() => setDebounced(search), 250); return () => clearTimeout(timer); }, [search]);
  const state = useLoad(() => ismsApi.listSoa({ theme, status, applicable, search: debounced }), [theme, status, applicable, debounced]);
  // Summary covers the whole SoA, independent of the filters.
  const all = useLoad(() => ismsApi.listSoa({}), []);
  const [editing, setEditing] = useState<SoaControlDto | null>(null);
  const [exportError, setExportError] = useState<string | null>(null);

  const groups = THEMES.map((groupTheme) => ({ theme: groupTheme, rows: (state.data ?? []).filter((control) => control.theme === groupTheme) })).filter((group) => group.rows.length > 0);

  return (
    <IsmsPage title="Statement of Applicability" subtitle="Clause 6.1.3, ISO/IEC 27001:2022 Annex A"
      actions={<button className="btn btn-outline-secondary btn-sm" onClick={() => ismsApi.exportSoa().then(() => setExportError(null)).catch((e) => setExportError(errorMessage(e)))}><i className="bi bi-file-earmark-excel me-1"></i>Export .xlsx</button>}>
      <Flash error={exportError} onClose={() => setExportError(null)} />
      <ProgressSummary controls={all.data ?? []} />
      <SoaFilters theme={theme} status={status} applicable={applicable} search={search}
        onTheme={setTheme} onStatus={setStatus} onApplicable={setApplicable} onSearch={setSearch} />
      <LoadState state={state} />
      {state.data && groups.length === 0 && <div className="text-muted">No controls match the filters.</div>}
      {groups.map((group) => <ThemeGroup key={group.theme} theme={group.theme} rows={group.rows} onEdit={setEditing} />)}
      {editing && <EditModal control={editing} onClose={() => setEditing(null)} onSaved={() => { setEditing(null); state.reload(); all.reload(); }} />}
    </IsmsPage>
  );
};

export default IsmsSoa;
