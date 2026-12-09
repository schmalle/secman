import React, { useState } from 'react';
import { ismsApi } from '../../services/ismsService';
import { ismsScopeApi } from '../../services/ismsScopeService';
import type { RegisterSlug, ScopeRow } from '../../services/ismsScopeService';
import { REGISTERS, moveId, orderSlug } from './ismsScopeConfig';
import type { FieldDef, RegisterDef } from './ismsScopeConfig';
import { humanize } from './ismsLogic';
import { Field, Flash, FormFooter, LoadState, Modal, MultiPicker, PersonSelect, RowActions, SelectInput, StatusBadge, useAction, useLoad } from './IsmsShared';

type Option = { id: number; label: string };
type Form = Record<string, unknown>;
interface LinkOptions { parties: Option[]; documents: Option[]; controls: Option[]; objectives: Option[] }

/** Loads each picker list only when the register has a field that needs it. */
function useLinkOptions(def: RegisterDef): LinkOptions {
  const needs = (kind: string) => def.fields.some((f) => f.kind === kind);
  const parties = useLoad(() => (needs('partyLink') ? ismsApi.listInterestedParties() : Promise.resolve([])), [def.slug]);
  const documents = useLoad(() => (needs('documentLink') ? ismsApi.listDocuments({ size: 200 }).then((p) => p.items) : Promise.resolve([])), [def.slug]);
  const controls = useLoad(() => (needs('controlLinks') ? ismsApi.listSoa({}) : Promise.resolve([])), [def.slug]);
  const objectives = useLoad(() => (needs('objectiveLinks') ? ismsApi.listObjectives({ size: 200 }).then((p) => p.items) : Promise.resolve([])), [def.slug]);
  return {
    parties: (parties.data ?? []).map((p) => ({ id: p.id, label: p.name })),
    documents: (documents.data ?? []).map((d) => ({ id: d.id, label: `${d.docCode} ${d.title}` })),
    controls: (controls.data ?? []).map((c) => ({ id: c.id, label: `${c.controlRef} ${c.title}` })),
    objectives: (objectives.data ?? []).map((o) => ({ id: o.id, label: o.title })),
  };
}

const labelOf = (options: Option[], id: unknown): string => (typeof id === 'number' ? options.find((o) => o.id === id)?.label ?? `#${id}` : '');

/** One cell of the table, formatted by the kind of its field. */
function cellText(field: FieldDef, row: ScopeRow, links: LinkOptions): string {
  const value = row[field.key];
  switch (field.kind) {
    case 'checkbox': return value ? 'Yes' : 'No';
    case 'select': return humanize(String(value ?? ''));
    case 'partyLink': return labelOf(links.parties, value);
    case 'documentLink': return labelOf(links.documents, value);
    default: return value == null ? '' : String(value);
  }
}

/** Single-link picker: a select over the options with an empty choice. */
function LinkSelect({ field, value, options, onChange }: { field: FieldDef; value: unknown; options: Option[]; onChange: (id: number | null) => void }) {
  return (
    <select className="form-select form-select-sm" title={field.help} aria-label={field.label} value={typeof value === 'number' ? value : ''}
      onChange={(e) => onChange(e.target.value === '' ? null : Number(e.target.value))}>
      <option value="">None</option>
      {options.map((o) => <option key={o.id} value={o.id}>{o.label}</option>)}
    </select>
  );
}

/** The input for one field of the form, chosen by its kind. */
function FieldInput({ field, form, set, links }: { field: FieldDef; form: Form; set: (patch: Form) => void; links: LinkOptions }) {
  const value = form[field.key];
  const text = (value ?? '') as string;
  switch (field.kind) {
    case 'textarea':
      return <Field help={field.help} label={field.label}><textarea className="form-control" rows={3} value={text} onChange={(e) => set({ [field.key]: e.target.value })} /></Field>;
    case 'select':
      return <Field help={field.help} label={field.label}><SelectInput value={text} options={field.options ?? []} onChange={(v) => set({ [field.key]: v })} /></Field>;
    case 'checkbox':
      return (
        <div className="form-check mb-3" title={field.help}>
          <input id={`sf-${field.key}`} title={field.help} type="checkbox" className="form-check-input" checked={Boolean(value)} onChange={(e) => set({ [field.key]: e.target.checked })} />
          <label htmlFor={`sf-${field.key}`} className="form-check-label">{field.label}</label>
        </div>
      );
    case 'person':
      return <Field help={field.help} label={field.label}><PersonSelect label={field.label} value={text} onChange={(person) => set({ [field.key]: person })} /></Field>;
    case 'date':
      return <Field help={field.help} label={field.label}><input type="date" className="form-control form-control-sm" value={text} onChange={(e) => set({ [field.key]: e.target.value })} /></Field>;
    case 'partyLink':
      return <Field help={field.help} label={field.label}><LinkSelect field={field} value={value} options={links.parties} onChange={(id) => set({ [field.key]: id })} /></Field>;
    case 'documentLink':
      return <Field help={field.help} label={field.label}><LinkSelect field={field} value={value} options={links.documents} onChange={(id) => set({ [field.key]: id })} /></Field>;
    case 'controlLinks':
      return <MultiPicker label={field.label} help={field.help} options={links.controls} selected={(value as number[]) ?? []} onChange={(ids) => set({ [field.key]: ids })} />;
    case 'objectiveLinks':
      return <MultiPicker label={field.label} help={field.help} options={links.objectives} selected={(value as number[]) ?? []} onChange={(ids) => set({ [field.key]: ids })} />;
    default:
      return <Field help={field.help} label={field.label}><input className="form-control" value={text} onChange={(e) => set({ [field.key]: e.target.value })} /></Field>;
  }
}

/** Empty strings become null so optional links and dates are cleared rather than sent as ''. */
const toBody = (def: RegisterDef, form: Form): Form =>
  Object.fromEntries(def.fields.map((f) => [f.key, typeof form[f.key] === 'string' && form[f.key] === '' && f.kind !== 'text' && f.kind !== 'textarea' ? null : form[f.key]]));

/** Form values of an existing row; nulls become '' so inputs stay controlled. */
const toForm = (def: RegisterDef, row: ScopeRow): Form =>
  Object.fromEntries(def.fields.map((f) => [f.key, row[f.key] ?? (Array.isArray(def.blank[f.key]) ? [] : typeof def.blank[f.key] === 'string' ? '' : null)]));

const missingRequired = (def: RegisterDef, form: Form) => def.fields.some((f) => f.required && !String(form[f.key] ?? '').trim());

interface TableProps {
  def: RegisterDef; rows: ScopeRow[]; links: LinkOptions; orderable: boolean; busy: boolean;
  onEdit: (row: ScopeRow) => void; onDelete: (row: ScopeRow) => void; onMove: (row: ScopeRow, delta: -1 | 1) => void;
}

/** The rows of a register; approval rows of the revision history are shown but cannot be changed. */
function RegisterTable({ def, rows, links, orderable, busy, onEdit, onDelete, onMove }: TableProps) {
  const columns = def.fields.filter((f) => f.column);
  const isRevisions = def.slug === 'revisions';
  return (
    <div className="table-responsive">
      <table className="table table-sm align-middle mb-0">
        <thead><tr>{columns.map((f) => <th key={f.key} title={f.help}>{f.column}</th>)}{isRevisions && <th>Source</th>}<th></th></tr></thead>
        <tbody>
          {rows.length === 0 && <tr><td colSpan={columns.length + 2} className="text-muted">Nothing recorded yet.</td></tr>}
          {rows.map((row, index) => (
            <tr key={row.id}>
              {columns.map((f) => <td key={f.key} style={{ whiteSpace: 'pre-wrap' }}>{cellText(f, row, links)}</td>)}
              {isRevisions && <td><StatusBadge value={String(row.source)} /></td>}
              <td className="text-nowrap">
                {orderable && (
                  <div className="btn-group btn-group-sm me-1">
                    <button className="btn btn-outline-secondary" title="Move up" aria-label="Move up" disabled={index === 0 || busy} onClick={() => onMove(row, -1)}><i className="bi bi-arrow-up"></i></button>
                    <button className="btn btn-outline-secondary" title="Move down" aria-label="Move down" disabled={index === rows.length - 1 || busy} onClick={() => onMove(row, 1)}><i className="bi bi-arrow-down"></i></button>
                  </div>
                )}
                {!(isRevisions && row.source === 'APPROVAL') && <RowActions onEdit={() => onEdit(row)} onDelete={() => onDelete(row)} />}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

/** A register of the scope document: table with add, edit, delete and (where it applies) move up/down. */
export function ScopeRegister({ slug, note, headerExtra }: { slug: RegisterSlug; note?: React.ReactNode; headerExtra?: (reload: () => void) => React.ReactNode }) {
  const def = REGISTERS[slug];
  const state = useLoad(() => ismsScopeApi.list(slug), [slug]);
  const links = useLinkOptions(def);
  const [editing, setEditing] = useState<{ id: number | null; form: Form } | null>(null);
  const act = useAction(state.reload);
  const rows = state.data ?? [];
  const order = orderSlug(slug);

  const save = async () => {
    if (!editing) return;
    const body = toBody(def, editing.form);
    if (await act.run(() => (editing.id ? ismsScopeApi.update(slug, editing.id, body) : ismsScopeApi.create(slug, body)))) setEditing(null);
  };
  const open = (row?: ScopeRow) => { act.setError(null); setEditing({ id: row?.id ?? null, form: row ? toForm(def, row) : { ...def.blank } }); };
  const remove = (row: ScopeRow) => { if (window.confirm('Delete this row?')) act.run(() => ismsScopeApi.remove(slug, row.id)); };
  const move = (row: ScopeRow, delta: -1 | 1) => { if (order) act.run(() => ismsScopeApi.reorder(order, moveId(rows.map((r) => r.id), row.id, delta))); };

  return (
    <div className="card mb-4">
      <div className="card-header d-flex justify-content-between align-items-center">
        <span title={def.help}><strong>{def.title}</strong> <span className="text-muted small">({def.clause})</span></span>
        <span className="d-flex gap-2">
          {headerExtra?.(state.reload)}
          <button className="btn btn-primary btn-sm" title={`Add a row to ${def.title.toLowerCase()}.`} onClick={() => open()}><i className="bi bi-plus-lg me-1"></i>Add</button>
        </span>
      </div>
      <div className="card-body">
        <div className="text-muted small mb-2">{def.help}</div>
        {note}
        <LoadState state={state} />
        <Flash error={editing ? null : act.error} />
        {state.data && <RegisterTable def={def} rows={rows} links={links} orderable={order !== null} busy={act.busy} onEdit={open} onDelete={remove} onMove={move} />}
      </div>
      {editing && (
        <Modal title={editing.id ? `Edit: ${def.title}` : `Add: ${def.title}`} onClose={() => setEditing(null)}
          footer={<FormFooter onCancel={() => setEditing(null)} onSave={save} saving={act.busy} disabled={missingRequired(def, editing.form)} />}>
          <Flash error={act.error} />
          {def.fields.map((f) => <FieldInput key={f.key} field={f} form={editing.form} links={links} set={(patch) => setEditing((c) => (c ? { ...c, form: { ...c.form, ...patch } } : c))} />)}
        </Modal>
      )}
    </div>
  );
}
