import React, { useEffect, useState } from 'react';
import { ismsApi } from '../../services/ismsService';
import { ismsScopeApi } from '../../services/ismsScopeService';
import type { ScopeMetaRequest, ScopeSection, SectionKey } from '../../services/ismsScopeService';
import { SCOPE_TABS, SECTIONS } from './ismsScopeConfig';
import { Field, Flash, IsmsPage, LoadState, SelectInput, useAction, useLoad } from './IsmsShared';
import { IssuesSection, PartiesSection, ScopeEditor } from './IsmsContext';
import IsmsObjectives from './IsmsObjectives';
import IsmsResponsibilities from './IsmsResponsibilities';
import { ScopeRegister } from './IsmsScopeRegister';
import IsmsScopeStatusBar from './IsmsScopeStatusBar';
import { AssetCategorySuggestions, KpiAiSupport, ScopeAiSupport, SectionAiDraft } from './IsmsScopeAi';

const CLASSIFICATIONS = ['PUBLIC', 'INTERNAL', 'CONFIDENTIAL', 'RESTRICTED'] as const;
const TEXT_LIMIT = 4000;
const blankMeta: ScopeMetaRequest = { authors: '', ownerUnit: '', approvingBody: '', reviewCycle: '', classification: 'INTERNAL', organisationName: '', ismsUnitName: '' };

/** Cover sheet fields and the names substituted for ${org} and ${unit} in the chapter texts. */
function CoverTab() {
  const state = useLoad(() => ismsScopeApi.getMeta(), []);
  const [form, setForm] = useState<ScopeMetaRequest>(blankMeta);
  const [notice, setNotice] = useState<string | null>(null);
  const act = useAction(state.reload);
  useEffect(() => {
    const m = state.data;
    if (m) setForm({ authors: m.authors ?? '', ownerUnit: m.ownerUnit ?? '', approvingBody: m.approvingBody ?? '', reviewCycle: m.reviewCycle ?? '', classification: m.classification, organisationName: m.organisationName ?? '', ismsUnitName: m.ismsUnitName ?? '' });
  }, [state.data]);
  const set = (patch: Partial<ScopeMetaRequest>) => setForm((c) => ({ ...c, ...patch }));
  const save = async () => { if (await act.run(() => ismsScopeApi.saveMeta(form))) setNotice('Cover details saved. The scope is a draft again.'); };
  const text = (key: keyof ScopeMetaRequest, label: string, help: string, col = 'col-md-6') => (
    <Field help={help} className={`${col} mb-3`} label={label}><input className="form-control form-control-sm" value={form[key] ?? ''} onChange={(e) => set({ [key]: e.target.value })} /></Field>
  );
  return (
    <div className="card mb-4">
      <div className="card-header"><strong>Cover sheet</strong> <span className="text-muted small">(document control)</span></div>
      <div className="card-body">
        <LoadState state={state} />
        <Flash error={act.error} success={notice} onClose={() => { setNotice(null); act.setError(null); }} />
        {state.data && (
          <>
            <div className="row">
              {text('organisationName', 'Organisation name', 'The organisation the ISMS belongs to. Replaces ${org} in the chapter texts.')}
              {text('ismsUnitName', 'ISMS unit name', 'The team that runs the ISMS, for example the information security team. Replaces ${unit} in the chapter texts.')}
              {text('authors', 'Authors', 'The people who wrote the document, shown on the cover sheet.')}
              {text('ownerUnit', 'Owner unit', 'The unit that owns the document.')}
              {text('approvingBody', 'Approving body', 'The body that approves the scope, for example the Information Security Council. Use one name consistently: the completeness check warns about mixed naming.')}
              {text('reviewCycle', 'Review cycle', 'How often the document is reviewed, for example annually.')}
              <Field help="How confidential the document is. Shown on the cover and in the header of every page." className="col-md-6 mb-3" label="Classification">
                <SelectInput value={form.classification} options={CLASSIFICATIONS} onChange={(v) => v && set({ classification: v })} />
              </Field>
            </div>
            <button className="btn btn-primary btn-sm" onClick={save} disabled={act.busy}>Save</button>
          </>
        )}
      </div>
    </div>
  );
}

/** One free-text chapter with a character counter; saving puts the scope back to draft. */
function SectionCard({ sectionKey, sections, onSaved }: { sectionKey: SectionKey; sections: ScopeSection[]; onSaved: () => void }) {
  const def = SECTIONS[sectionKey];
  const stored = sections.find((s) => s.key === sectionKey)?.body ?? '';
  const [body, setBody] = useState(stored);
  const [notice, setNotice] = useState<string | null>(null);
  const act = useAction(onSaved);
  useEffect(() => setBody(stored), [stored]);
  const save = async () => { if (await act.run(() => ismsScopeApi.saveSection(sectionKey, body))) setNotice('Saved.'); };
  return (
    <div className="card mb-4">
      <div className="card-header" title={def.help}><strong>{def.label}</strong></div>
      <div className="card-body">
        <Flash error={act.error} success={notice} onClose={() => { setNotice(null); act.setError(null); }} />
        <Field help={def.help} label={def.label} hint={`${body.length} / ${TEXT_LIMIT} characters. Write [to be completed] where text is still missing.`}>
          <textarea className="form-control" rows={5} maxLength={TEXT_LIMIT} value={body} onChange={(e) => setBody(e.target.value)} />
        </Field>
        <button className="btn btn-primary btn-sm" onClick={save} disabled={act.busy || body === stored}>Save</button>
        <SectionAiDraft sectionKey={sectionKey} onDraft={setBody} />
      </div>
    </div>
  );
}

/** Offers the explicit conversion of the legacy exclusion text; nothing is converted unasked. */
function LegacyExclusions({ onConverted }: { onConverted: () => void }) {
  const scope = useLoad(() => ismsApi.getScope(), []);
  const act = useAction(() => { scope.reload(); onConverted(); });
  const legacy = scope.data?.exclusions?.trim();
  if (!legacy) return null;
  const convert = () => {
    if (window.confirm('Create one exclusion row per line? Each row gets a placeholder justification you must write before approval. The old text is cleared.')) act.run(() => ismsScopeApi.convertLegacyExclusions());
  };
  return (
    <div className="alert alert-warning">
      <div className="fw-semibold mb-1">Legacy exclusion text</div>
      <div className="small mb-2" style={{ whiteSpace: 'pre-wrap' }}>{legacy}</div>
      <button className="btn btn-outline-primary btn-sm" onClick={convert} disabled={act.busy} title="Turns each line of the old free text into an exclusion row.">Convert to rows</button>
      <Flash error={act.error} />
    </div>
  );
}

/** Chapter 8: the Statement of Applicability is generated from the register; this tab shows where it stands. */
function SoaTab({ sections, onSaved }: { sections: ScopeSection[]; onSaved: () => void }) {
  const dashboard = useLoad(() => ismsApi.dashboard(), []);
  const soa = dashboard.data?.soa;
  return (
    <>
      <div className="card mb-4">
        <div className="card-header"><strong>Statement of Applicability</strong> <span className="text-muted small">(chapter 8)</span></div>
        <div className="card-body">
          <LoadState state={dashboard} />
          {soa && <p className="mb-2">{soa.total} controls, {soa.applicable} applicable, {soa.notApplicable} not applicable, {soa.implementationPercent}% implemented. The document takes these figures from the register when it is generated.</p>}
          <a className="btn btn-outline-primary btn-sm" href="/isms/soa" title="Open the Statement of Applicability to change applicability or justification.">Open the Statement of Applicability</a>
        </div>
      </div>
      <SectionCard sectionKey="SOA_NOTE" sections={sections} onSaved={onSaved} />
    </>
  );
}

/** Chapter 4.4: the register with the inventory-based proposals above it; adding one reloads the register. */
function SystemsTab() {
  const [version, setVersion] = useState(0);
  return (
    <>
      <AssetCategorySuggestions onAdded={() => setVersion((v) => v + 1)} />
      <ScopeRegister key={version} slug="system-categories" />
    </>
  );
}

/** The tab bodies in the order of SCOPE_TABS. */
function TabBody({ tab, sections, reloadSections }: { tab: string; sections: ScopeSection[]; reloadSections: () => void }) {
  const card = (key: SectionKey) => <SectionCard sectionKey={key} sections={sections} onSaved={reloadSections} />;
  const exclusionsNote = <LegacyExclusions onConverted={() => window.location.reload()} />;
  switch (tab) {
    case 'cover': return <CoverTab />;
    case 'purpose': return card('PURPOSE');
    case 'references': return <ScopeRegister slug="references" />;
    case 'context': return <><IssuesSection /><PartiesSection /></>;
    case 'scope': return <><ScopeEditor /><ScopeRegister slug="entities" />{card('PHYSICAL_SECURITY')}</>;
    case 'processes': return <><ScopeRegister slug="processes" headerExtra={(reload) => <ScopeAiSupport kind="processes" onAdded={reload} />} />{card('PROCESS_NOTE')}</>;
    case 'systems': return <SystemsTab />;
    case 'exclusions': return <ScopeRegister slug="exclusions" note={exclusionsNote} headerExtra={(reload) => <ScopeAiSupport kind="exclusions" onAdded={reload} />} />;
    case 'interfaces': return <ScopeRegister slug="interfaces" />;
    case 'organisation': return <>{card('ORG_INTRO')}<IsmsResponsibilities embedded /></>;
    case 'objectives': return <><KpiAiSupport /><IsmsObjectives embedded /></>;
    case 'compliance': return <>{card('COMPLIANCE_INTRO')}<ScopeRegister slug="compliance" headerExtra={(reload) => <ScopeAiSupport kind="compliance" onAdded={reload} />} /></>;
    case 'soa': return <SoaTab sections={sections} onSaved={reloadSections} />;
    default: return <>{card('REVIEW_INTRO')}<ScopeRegister slug="review-triggers" /><ScopeRegister slug="revisions" /></>;
  }
}

/** The tab named in the URL hash, so a link or reload lands on the same chapter; the first tab otherwise. */
const initialTab = (): string => {
  const hash = typeof window === 'undefined' ? '' : window.location.hash.slice(1);
  return SCOPE_TABS.some((t) => t.id === hash) ? hash : SCOPE_TABS[0].id;
};

/** The scope document (clause 4.3): one tab per chapter, in the order of the document. */
const IsmsScopeDocument = () => {
  const [tab, setTab] = useState(initialTab);
  const sections = useLoad(() => ismsScopeApi.listSections(), []);
  const choose = (id: string) => { setTab(id); window.history.replaceState(null, '', `#${id}`); };
  return (
    <IsmsPage title="Scope Document" subtitle="Clause 4.3: one document built from the registers on these tabs">
      <IsmsScopeStatusBar onApproved={sections.reload} />
      <ul className="nav nav-tabs mb-3 flex-wrap" role="tablist">
        {SCOPE_TABS.map((t) => (
          <li className="nav-item" key={t.id}>
            <button className={`nav-link ${tab === t.id ? 'active' : ''}`} role="tab" aria-selected={tab === t.id} title={`Chapter tab: ${t.label}`} onClick={() => choose(t.id)}>{t.label}</button>
          </li>
        ))}
      </ul>
      <LoadState state={sections} />
      {sections.data && <TabBody tab={tab} sections={sections.data} reloadSections={sections.reload} />}
    </IsmsPage>
  );
};

export default IsmsScopeDocument;
