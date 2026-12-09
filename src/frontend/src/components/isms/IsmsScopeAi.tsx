import React, { useState } from 'react';
import { ismsApi } from '../../services/ismsService';
import { ismsScopeApi } from '../../services/ismsScopeService';
import type { AnySuggestion, AssetSuggestions, KpiSuggestion, SectionKey, SuggestKind } from '../../services/ismsScopeService';
import { aiMissingSettings, aiUsable, toggleId } from './ismsAiLogic';
import { suggestionBody, suggestionTitle, SUGGEST_SLUG } from './ismsScopeConfig';
import { Field, Flash, Modal, useAction, useLoad } from './IsmsShared';

const LABELS: Record<SuggestKind, { title: string; help: string }> = {
  processes: { title: 'processes', help: 'Describe what your organisation does; the AI proposes business processes that are not yet in the register.' },
  exclusions: { title: 'exclusions', help: 'Describe your organisation; the AI proposes things that may be out of scope, with a justification and the affected Annex A controls.' },
  compliance: { title: 'obligations', help: 'Describe your organisation; the AI proposes laws, regulations and contracts that may apply. You confirm the applicability yourself.' },
};

/** The proposals with one checkbox each; `selected` holds list positions. */
function SuggestionList({ kind, items, selected, onToggle }: { kind: SuggestKind; items: AnySuggestion[]; selected: number[]; onToggle: (index: number) => void }) {
  if (items.length === 0) return <div className="small text-muted">Nothing new proposed.</div>;
  return (
    <ul className="list-group">
      {items.map((item, index) => (
        <li key={`${suggestionTitle(kind, item)}-${index}`} className="list-group-item">
          <div className="form-check">
            <input id={`scope-sug-${index}`} type="checkbox" className="form-check-input" title="Tick to add this proposal to the register."
              checked={selected.includes(index)} onChange={() => onToggle(index)} />
            <label htmlFor={`scope-sug-${index}`} className="form-check-label fw-semibold">{suggestionTitle(kind, item)}</label>
          </div>
          <div className="small ms-4 text-muted">{Object.entries(suggestionBody(kind, item)).filter(([k, v]) => k !== 'name' && k !== 'item' && typeof v === 'string' && v).map(([, v]) => String(v)).join(' - ')}</div>
        </li>
      ))}
    </ul>
  );
}

/** Describe, read the proposals, add the ones you agree with. The AI never saves anything. */
function SuggestModal({ kind, onClose, onAdded }: { kind: SuggestKind; onClose: () => void; onAdded: () => void }) {
  const status = useLoad(() => ismsApi.aiStatus(), []);
  const [description, setDescription] = useState('');
  const [items, setItems] = useState<AnySuggestion[] | null>(null);
  const [selected, setSelected] = useState<number[]>([]);
  const act = useAction();
  const usable = aiUsable(status.data);
  const suggest = () => act.run(async () => {
    const answer = await ismsScopeApi.suggestItems(kind, description.trim());
    setItems(answer.items);
    setSelected(answer.items.map((_, index) => index));
  });
  const add = async () => {
    const chosen = (items ?? []).filter((_, index) => selected.includes(index));
    const added = await act.run(async () => { for (const item of chosen) await ismsScopeApi.create(SUGGEST_SLUG[kind], suggestionBody(kind, item)); });
    onAdded();
    if (added) onClose();
  };
  return (
    <Modal size="lg" title={`AI support: ${LABELS[kind].title}`} onClose={onClose}
      footer={<>
        <button className="btn btn-outline-secondary" onClick={onClose} disabled={act.busy}>Cancel</button>
        <button className="btn btn-outline-primary" onClick={suggest} disabled={act.busy || !usable || !description.trim()}>{act.busy ? 'Working...' : 'Suggest'}</button>
        <button className="btn btn-primary" onClick={add} disabled={act.busy || selected.length === 0}>Add selected ({selected.length})</button>
      </>}>
      {status.data && !usable && <div className="alert alert-warning">AI assistance is not available. An administrator has to set {aiMissingSettings(status.data).join(' and ')}.</div>}
      <Flash error={act.error || status.error} />
      <Field label="Describe your organisation" help={LABELS[kind].help}>
        <textarea className="form-control" rows={5} maxLength={4000} value={description} onChange={(e) => setDescription(e.target.value)} />
      </Field>
      <div className="small text-muted mb-3">The description, the scope statement and the existing rows are sent to the AI service (OpenRouter). Do not enter anything confidential. Nothing is saved until you add it.</div>
      {items && <SuggestionList kind={kind} items={items} selected={selected} onToggle={(index) => setSelected((c) => toggleId(c, index))} />}
    </Modal>
  );
}

/** Button plus dialog for processes, exclusions and obligations. */
export function ScopeAiSupport({ kind, onAdded }: { kind: SuggestKind; onAdded: () => void }) {
  const [open, setOpen] = useState(false);
  return (
    <>
      <button className="btn btn-outline-primary btn-sm" onClick={() => setOpen(true)} title={LABELS[kind].help}><i className="bi bi-stars me-1"></i>AI suggest</button>
      {open && <SuggestModal kind={kind} onClose={() => setOpen(false)} onAdded={onAdded} />}
    </>
  );
}

/** Drafts a chapter text from notes; the text only fills the box, saving stays with the user. */
export function SectionAiDraft({ sectionKey, onDraft }: { sectionKey: SectionKey; onDraft: (text: string) => void }) {
  const [notes, setNotes] = useState('');
  const [open, setOpen] = useState(false);
  const act = useAction();
  const draft = async () => { if (await act.run(async () => onDraft((await ismsScopeApi.draftSection(sectionKey, notes.trim())).text))) setOpen(false); };
  if (!open) return <button className="btn btn-outline-primary btn-sm ms-2" onClick={() => setOpen(true)} title="Write a first draft of this chapter with AI from your notes."><i className="bi bi-stars me-1"></i>Draft with AI</button>;
  return (
    <div className="border rounded p-2 mt-2">
      <Flash error={act.error} />
      <textarea className="form-control form-control-sm mb-2" rows={3} maxLength={4000} title="Notes the AI writes the chapter from. They are sent to the AI service; do not enter anything confidential." placeholder="Notes for the draft" value={notes} onChange={(e) => setNotes(e.target.value)} />
      <button className="btn btn-primary btn-sm me-2" onClick={draft} disabled={act.busy || !notes.trim()} title="Fills the text box with a draft. Nothing is saved yet.">{act.busy ? 'Working...' : 'Draft'}</button>
      <button className="btn btn-link btn-sm" onClick={() => setOpen(false)} title="Close without drafting.">Cancel</button>
    </div>
  );
}

/** KPI wording the AI proposes for the existing objectives; read-only, copy what you like into the objective. */
export function KpiAiSupport() {
  const [items, setItems] = useState<KpiSuggestion[] | null>(null);
  const act = useAction();
  return (
    <div className="mb-3">
      <button className="btn btn-outline-primary btn-sm" onClick={() => act.run(async () => setItems((await ismsScopeApi.suggestKpis()).items))} disabled={act.busy}
        title="The AI proposes measurable KPI wording for your objectives. Nothing is changed."><i className="bi bi-stars me-1"></i>AI suggest KPIs</button>
      <Flash error={act.error} />
      {items && (
        <ul className="small mt-2">
          {items.length === 0 && <li>Nothing proposed.</li>}
          {items.map((k) => <li key={k.objectiveId}>Objective #{k.objectiveId}: {k.metric ?? '-'} ({k.kpiSource}{k.unit ? `, ${k.unit}` : ''}, {k.direction === 'AT_MOST' ? 'at most' : 'at least'}){k.targetHint ? `, target idea: ${k.targetHint}` : ''}</li>)}
        </ul>
      )}
    </div>
  );
}

/** Chapter 4.4 helper without AI: aggregate figures from the inventory you can see, as category proposals. */
export function AssetCategorySuggestions({ onAdded }: { onAdded: () => void }) {
  const [data, setData] = useState<AssetSuggestions | null>(null);
  const act = useAction();
  const add = (name: string, description: string) => act.run(async () => { await ismsScopeApi.create('system-categories', { name, description }); onAdded(); setData((d) => d && { ...d, categories: d.categories.filter((c) => c.name !== name) }); });
  return (
    <div className="card mb-3">
      <div className="card-body">
        <button className="btn btn-outline-primary btn-sm" onClick={() => act.run(async () => setData(await ismsScopeApi.suggestAssets()))} disabled={act.busy}
          title="Reads counts of the assets you can see, grouped by type. No AI, no asset names.">Suggest from asset inventory</button>
        <Flash error={act.error} />
        {data && (
          <>
            <p className="small mt-2 mb-1">{data.assetCount} assets you can see, {data.cloudAccountCount} cloud accounts, {data.adDomainCount} AD domains.</p>
            <ul className="list-unstyled small mb-0">
              {data.categories.length === 0 && <li className="text-muted">No new categories to propose.</li>}
              {data.categories.map((c) => (
                <li key={c.name} className="d-flex justify-content-between border-bottom py-1">
                  <span><strong>{c.name}</strong> - {c.description}</span>
                  <button className="btn btn-outline-success btn-sm" onClick={() => add(c.name, c.description)} disabled={act.busy} title="Adds this category to the register.">Add</button>
                </li>
              ))}
            </ul>
          </>
        )}
      </div>
    </div>
  );
}
