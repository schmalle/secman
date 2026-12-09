import React, { useEffect, useState } from 'react';
import { ismsApi } from '../../services/ismsService';
import type { ContextIssueDto, ContextIssueRequest, Impact, InterestedPartyDto, InterestedPartyRequest, PartyCategory, ScopeRequest } from '../../services/ismsService';
import { Field, Flash, FormFooter, IsmsPage, LoadState, Modal, RowActions, SelectInput, StatusBadge, useAction, useLoad } from './IsmsShared';
import { PartyAiSupport } from './IsmsPartyAi';

const IMPACTS: Impact[] = ['LOW', 'MEDIUM', 'HIGH'];
const CATEGORIES: PartyCategory[] = ['CUSTOMER', 'REGULATOR', 'EMPLOYEE', 'SUPPLIER', 'SHAREHOLDER', 'PARTNER', 'OTHER'];

/** Clause 4.3 scope card: edits the single scope record; saving makes a draft, approval needs a saved draft. */
export function ScopeEditor() {
  const state = useLoad(() => ismsApi.getScope(), []);
  const [form, setForm] = useState<ScopeRequest>({ scopeStatement: '', boundaries: '', exclusions: '', version: '' });
  const [notice, setNotice] = useState<string | null>(null);
  const act = useAction();
  useEffect(() => {
    const scope = state.data;
    if (scope) setForm({ scopeStatement: scope.scopeStatement ?? '', boundaries: scope.boundaries ?? '', exclusions: scope.exclusions ?? '', version: scope.version ?? '' });
  }, [state.data]);
  const set = (patch: Partial<ScopeRequest>) => setForm((current) => ({ ...current, ...patch }));

  const save = async () => { if (await act.run(() => ismsApi.saveScope(form))) { setNotice('Scope saved as draft.'); state.reload(); } };
  const approve = async () => { if (await act.run(() => ismsApi.approveScope())) { setNotice('Scope approved and filed as ISMS-REC-01 under Policies & Documents. If you also made the last edit, another user has to approve the document there.'); state.reload(); } };

  return (
    <div className="card mb-4">
      <div className="card-header d-flex justify-content-between align-items-center">
        <span><strong>ISMS scope</strong> <span className="text-muted small">(clause 4.3)</span></span>
        {state.data && <StatusBadge value={state.data.status} />}
      </div>
      <div className="card-body">
        <LoadState state={state} />
        <Flash error={act.error} success={notice} onClose={() => { setNotice(null); act.setError(null); }} />
        {state.data && (
          <>
            <Field help="What the ISMS covers: the organisation units, services and information it protects. Auditors read this first and it appears on your certificate." label="Scope statement"><textarea className="form-control" rows={3} value={form.scopeStatement} onChange={(e) => set({ scopeStatement: e.target.value })} /></Field>
            <Field help="Where the ISMS ends: locations, networks, systems and the interfaces to parties outside it." label="Boundaries"><textarea className="form-control" rows={2} value={form.boundaries} onChange={(e) => set({ boundaries: e.target.value })} /></Field>
            <Field help="What is deliberately left out of the scope, and why. Exclusions must not weaken your ability to protect what is in scope." label="Exclusions"><textarea className="form-control" rows={2} value={form.exclusions} onChange={(e) => set({ exclusions: e.target.value })} /></Field>
            <div className="row align-items-end">
              <Field help="Your version number for this scope statement, for example 1.0. Raise it when the content changes." className="col-md-3 mb-2" label="Version"><input className="form-control form-control-sm" value={form.version} onChange={(e) => set({ version: e.target.value })} /></Field>
              <div className="col-md-9 mb-2 d-flex gap-2 justify-content-md-end">
                <button className="btn btn-primary btn-sm" onClick={save} disabled={act.busy}>Save</button>
                <button className="btn btn-success btn-sm" onClick={approve} disabled={act.busy || state.data.status !== 'DRAFT'} title="Only a saved draft can be approved">Approve</button>
              </div>
            </div>
            {state.data.approvedAt && <div className="small text-muted">Approved by {state.data.approvedBy} on {state.data.approvedAt.slice(0, 10)}. Any change resets the status to draft.</div>}
          </>
        )}
      </div>
    </div>
  );
}

type IssueEdit = { id: number | null; form: ContextIssueRequest };

/** Issue table; `onEdit`/`onDelete` act on one row. */
function IssuesTable({ issues, onEdit, onDelete }: {
  issues: ContextIssueDto[]; onEdit: (issue: ContextIssueDto) => void; onDelete: (issue: ContextIssueDto) => void;
}) {
  return (
    <div className="table-responsive">
      <table className="table table-sm align-middle mb-0">
        <thead><tr>
          <th title="Internal: from inside the organisation. External: from outside, such as law, market or threats.">Kind</th>
          <th title="Short name of the issue, with its description underneath.">Title</th>
          <th title="How strongly the issue affects your information security goals: low, medium or high.">Impact</th>
          <th title="How the ISMS deals with the issue.">Treatment</th>
          <th></th>
        </tr></thead>
        <tbody>
          {issues.length === 0 && <tr><td colSpan={5} className="text-muted">No issues recorded.</td></tr>}
          {issues.map((issue) => (
            <tr key={issue.id}>
              <td>{issue.kind.toLowerCase()}</td>
              <td><div>{issue.title}</div><div className="small text-muted">{issue.description}</div></td>
              <td>{issue.impact.toLowerCase()}</td>
              <td style={{ whiteSpace: 'pre-wrap' }}>{issue.treatment}</td>
              <td><RowActions onEdit={() => onEdit(issue)} onDelete={() => onDelete(issue)} /></td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

/** Add/edit form for a context issue; the parent owns the draft and the save call. */
function IssueEditModal({ editing, set, error, busy, onSave, onClose }: {
  editing: IssueEdit; set: (patch: Partial<ContextIssueRequest>) => void; error: string | null; busy: boolean; onSave: () => void; onClose: () => void;
}) {
  return (
    <Modal title={editing.id ? 'Edit issue' : 'Add issue'} onClose={onClose}
      footer={<FormFooter onCancel={onClose} onSave={onSave} saving={busy} disabled={!editing.form.title.trim()} />}>
      <Flash error={error} />
      <div className="row">
        <Field help="Internal issues come from inside the organisation (culture, resources, systems); external ones from outside (law, market, threats)." className="col-md-6 mb-3" label="Kind"><SelectInput value={editing.form.kind} options={['INTERNAL', 'EXTERNAL'] as const} onChange={(v) => v && set({ kind: v })} /></Field>
        <Field help="How strongly this issue affects your ability to reach the information security goals." className="col-md-6 mb-3" label="Impact"><SelectInput value={editing.form.impact} options={IMPACTS} onChange={(v) => v && set({ impact: v })} /></Field>
      </div>
      <Field help="Short name of the issue." label="Title"><input className="form-control" value={editing.form.title} onChange={(e) => set({ title: e.target.value })} /></Field>
      <Field help="What the issue is and why it matters for information security." label="Description"><textarea className="form-control" rows={3} value={editing.form.description} onChange={(e) => set({ description: e.target.value })} /></Field>
      <Field help="How the ISMS deals with this issue." label="Treatment"><textarea className="form-control" rows={2} value={editing.form.treatment} onChange={(e) => set({ treatment: e.target.value })} /></Field>
    </Modal>
  );
}

/** Clause 4.1 card: internal and external issues with a kind filter. */
export function IssuesSection() {
  const [kind, setKind] = useState<'' | 'INTERNAL' | 'EXTERNAL'>('');
  const state = useLoad(() => ismsApi.listContextIssues(kind || undefined), [kind]);
  const blank: ContextIssueRequest = { kind: 'INTERNAL', title: '', description: '', impact: 'MEDIUM', treatment: '' };
  const [editing, setEditing] = useState<IssueEdit | null>(null);
  const act = useAction(state.reload);
  const set = (patch: Partial<ContextIssueRequest>) => setEditing((current) => (current ? { ...current, form: { ...current.form, ...patch } } : current));
  const save = async () => {
    if (!editing) return;
    const { id, form } = editing;
    if (await act.run(() => (id ? ismsApi.updateContextIssue(id, form) : ismsApi.createContextIssue(form)))) setEditing(null);
  };
  const open = (issue?: ContextIssueDto) => {
    act.setError(null);
    setEditing(issue ? { id: issue.id, form: { kind: issue.kind, title: issue.title, description: issue.description ?? '', impact: issue.impact, treatment: issue.treatment ?? '' } } : { id: null, form: blank });
  };
  const remove = (issue: ContextIssueDto) => { if (window.confirm(`Delete "${issue.title}"?`)) act.run(() => ismsApi.deleteContextIssue(issue.id)); };

  return (
    <div className="card mb-4">
      <div className="card-header d-flex justify-content-between align-items-center">
        <span title="Things inside and outside the organisation that affect whether the ISMS can reach its goals. For example: skills shortage or legacy systems (internal), new law or a rise in ransomware (external)."><strong>Internal and external issues</strong> <span className="text-muted small">(clause 4.1)</span></span>
        <div className="d-flex gap-2">
          <select title="Show only internal or only external issues." className="form-select form-select-sm" aria-label="Filter by kind" value={kind} onChange={(e) => setKind(e.target.value as typeof kind)}>
            <option value="">All kinds</option><option value="INTERNAL">Internal</option><option value="EXTERNAL">External</option>
          </select>
          <button className="btn btn-primary btn-sm text-nowrap" title="Record an internal or external issue." onClick={() => open()}><i className="bi bi-plus-lg me-1"></i>Add issue</button>
        </div>
      </div>
      <div className="card-body">
        <LoadState state={state} />
        <Flash error={editing ? null : act.error} />
        {state.data && <IssuesTable issues={state.data} onEdit={open} onDelete={remove} />}
      </div>
      {editing && <IssueEditModal editing={editing} set={set} error={act.error} busy={act.busy} onSave={save} onClose={() => setEditing(null)} />}
    </div>
  );
}

type PartyEdit = { id: number | null; form: InterestedPartyRequest };

/** Interested-party table; `onEdit`/`onDelete` act on one row. */
function PartiesTable({ parties, onEdit, onDelete }: {
  parties: InterestedPartyDto[]; onEdit: (party: InterestedPartyDto) => void; onDelete: (party: InterestedPartyDto) => void;
}) {
  return (
    <div className="table-responsive">
      <table className="table table-sm align-middle mb-0">
        <thead><tr>
          <th title="Person, organisation or group with expectations of your information security.">Name</th>
          <th title="The kind of relationship the party has with you.">Category</th>
          <th title="What the party expects or demands, including legal and contractual duties.">Requirements</th>
          <th title="The policy, control or process that meets those requirements.">Addressed by</th>
          <th title="Whether the ISMS has to meet this party's requirements.">In scope</th>
          <th></th>
        </tr></thead>
        <tbody>
          {parties.length === 0 && <tr><td colSpan={6} className="text-muted">No interested parties recorded.</td></tr>}
          {parties.map((party) => (
            <tr key={party.id}>
              <td>{party.name}</td>
              <td>{party.category.toLowerCase()}</td>
              <td style={{ whiteSpace: 'pre-wrap' }}>{party.requirements}</td>
              <td>{party.addressedBy}</td>
              <td>{party.inScope ? 'Yes' : 'No'}</td>
              <td><RowActions onEdit={() => onEdit(party)} onDelete={() => onDelete(party)} /></td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

/** Add/edit form for an interested party; the parent owns the draft and the save call. */
function PartyEditModal({ editing, set, error, busy, onSave, onClose }: {
  editing: PartyEdit; set: (patch: Partial<InterestedPartyRequest>) => void; error: string | null; busy: boolean; onSave: () => void; onClose: () => void;
}) {
  return (
    <Modal title={editing.id ? 'Edit interested party' : 'Add interested party'} onClose={onClose}
      footer={<FormFooter onCancel={onClose} onSave={onSave} saving={busy} disabled={!editing.form.name.trim()} />}>
      <Flash error={error} />
      <Field help="The person, organisation or group that has expectations of your information security." label="Name"><input className="form-control" value={editing.form.name} onChange={(e) => set({ name: e.target.value })} /></Field>
      <Field help="The kind of relationship this party has with you." label="Category"><SelectInput value={editing.form.category} options={CATEGORIES} onChange={(v) => v && set({ category: v })} /></Field>
      <Field help="What this party expects or demands, including legal and contractual duties." label="Requirements"><textarea className="form-control" rows={3} value={editing.form.requirements} onChange={(e) => set({ requirements: e.target.value })} /></Field>
      <Field help="The policy, control or process that meets these requirements." label="Addressed by"><input className="form-control" value={editing.form.addressedBy} onChange={(e) => set({ addressedBy: e.target.value })} /></Field>
      <div className="form-check">
        <input title="Tick if the ISMS has to meet this party's requirements." id="ip-scope" type="checkbox" className="form-check-input" checked={editing.form.inScope} onChange={(e) => set({ inScope: e.target.checked })} />
        <label htmlFor="ip-scope" className="form-check-label">In scope of the ISMS</label>
      </div>
    </Modal>
  );
}

/** Clause 4.2 card: interested parties and their requirements. */
export function PartiesSection() {
  const state = useLoad(() => ismsApi.listInterestedParties(), []);
  const blank: InterestedPartyRequest = { name: '', category: 'CUSTOMER', requirements: '', addressedBy: '', inScope: true };
  const [editing, setEditing] = useState<PartyEdit | null>(null);
  const act = useAction(state.reload);
  const set = (patch: Partial<InterestedPartyRequest>) => setEditing((current) => (current ? { ...current, form: { ...current.form, ...patch } } : current));
  const save = async () => {
    if (!editing) return;
    const { id, form } = editing;
    if (await act.run(() => (id ? ismsApi.updateInterestedParty(id, form) : ismsApi.createInterestedParty(form)))) setEditing(null);
  };
  const open = (party?: InterestedPartyDto) => {
    act.setError(null);
    setEditing(party ? { id: party.id, form: { name: party.name, category: party.category, requirements: party.requirements ?? '', addressedBy: party.addressedBy ?? '', inScope: party.inScope } } : { id: null, form: blank });
  };
  const remove = (party: InterestedPartyDto) => { if (window.confirm(`Delete "${party.name}"?`)) act.run(() => ismsApi.deleteInterestedParty(party.id)); };

  return (
    <div className="card mb-4">
      <div className="card-header d-flex justify-content-between align-items-center">
        <span title="Everyone who has security expectations of you, such as customers, regulators, employees and suppliers, and what each of them requires."><strong>Interested parties</strong> <span className="text-muted small">(clause 4.2)</span></span>
        <div className="d-flex gap-2">
          <PartyAiSupport onAdded={state.reload} />
          <button className="btn btn-primary btn-sm" title="Record an interested party yourself." onClick={() => open()}><i className="bi bi-plus-lg me-1"></i>Add party</button>
        </div>
      </div>
      <div className="card-body">
        <LoadState state={state} />
        <Flash error={editing ? null : act.error} />
        {state.data && <PartiesTable parties={state.data} onEdit={open} onDelete={remove} />}
      </div>
      {editing && <PartyEditModal editing={editing} set={set} error={act.error} busy={act.busy} onSave={save} onClose={() => setEditing(null)} />}
    </div>
  );
}

const IsmsContext = () => (
  <IsmsPage title="Context & Scope" subtitle="Clauses 4.1 - 4.3">
    <ScopeEditor />
    <IssuesSection />
    <PartiesSection />
  </IsmsPage>
);

export default IsmsContext;
