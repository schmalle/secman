import type { AnySuggestion, ComplianceSuggestion, ExclusionSuggestion, ProcessSuggestion, SuggestKind } from '../../services/ismsScopeService';
import type { OrderableSlug, RegisterSlug, SectionKey } from '../../services/ismsScopeService';

/*
 * The scope document as data: which registers exist, which fields each form shows, the help text
 * of every field and the order of the chapters. Kept free of JSX so the node:test tier can check
 * that no field lacks its explanation and that the tabs follow the document.
 */

export type FieldKind = 'text' | 'textarea' | 'select' | 'checkbox' | 'person' | 'date'
  | 'partyLink' | 'documentLink' | 'controlLinks' | 'objectiveLinks';

/** One input of a register form: what it is called, how it is shown and the help text on mouse-over. */
export interface FieldDef {
  key: string;
  label: string;
  help: string;
  kind: FieldKind;
  options?: readonly string[];
  required?: boolean;
  /** Table column heading; a field without one is only shown in the form. */
  column?: string;
}

/** Everything the generic register editor needs to know about one register of the scope document. */
export interface RegisterDef {
  slug: RegisterSlug;
  title: string;
  /** Where the register appears in the document, for the card header. */
  clause: string;
  help: string;
  fields: FieldDef[];
  blank: Record<string, unknown>;
  /** Rows the user can move up and down; revisions follow their dates. */
  orderable: boolean;
}

const KINDS = ['LEGAL', 'REGULATORY', 'CONTRACTUAL', 'STANDARD', 'INTERNAL'] as const;
const APPLICABILITY = ['IN_SCOPE', 'INTERFACE_ONLY', 'TO_CONFIRM'] as const;

export const REGISTERS: Record<RegisterSlug, RegisterDef> = {
  processes: {
    slug: 'processes', title: 'Processes in scope', clause: 'Chapter 4.3 and 5.4', orderable: true,
    help: 'The processes the ISMS covers, grouped by area. Each needs an owner, who is named in chapter 5.4.',
    fields: [
      { key: 'area', label: 'Area', kind: 'text', required: true, column: 'Area', help: 'The part of the organisation the process belongs to, for example Operations or Development. Rows with the same area are grouped in the document.' },
      { key: 'name', label: 'Process', kind: 'text', required: true, column: 'Process', help: 'Short name of the process.' },
      { key: 'purpose', label: 'Purpose', kind: 'textarea', column: 'Purpose', help: 'What the process achieves for the organisation, in one or two sentences.' },
      { key: 'owner', label: 'Process owner', kind: 'person', column: 'Owner', help: 'The person accountable for the process. Without an owner the completeness check shows a warning.' },
      { key: 'inScope', label: 'In scope of the ISMS', kind: 'checkbox', help: 'Tick if the ISMS covers this process. Untick to record a process that was considered and left out.' },
      { key: 'objectiveIds', label: 'Related objectives', kind: 'objectiveLinks', help: 'Security objectives (clause 6.2) this process supports.' },
    ],
    blank: { area: '', name: '', purpose: '', owner: '', inScope: true, objectiveIds: [] },
  },
  exclusions: {
    slug: 'exclusions', title: 'Exclusions', clause: 'Chapter 4.6', orderable: true,
    help: 'What is deliberately left out of the scope. Every exclusion needs a justification, and may name the Annex A controls it affects.',
    fields: [
      { key: 'item', label: 'Excluded item', kind: 'text', required: true, column: 'Excluded item', help: 'The location, system, process or service that is outside the scope.' },
      { key: 'justification', label: 'Justification', kind: 'textarea', required: true, column: 'Justification', help: 'Why it is excluded and why the exclusion does not weaken the protection of what is in scope.' },
      { key: 'controlIds', label: 'Affected controls', kind: 'controlLinks', help: 'Annex A controls that become not applicable because of this exclusion. The completeness check compares them with the Statement of Applicability.' },
    ],
    blank: { item: '', justification: '', controlIds: [] },
  },
  interfaces: {
    slug: 'interfaces', title: 'Interfaces and dependencies', clause: 'Chapter 4.7', orderable: true,
    help: 'Interfaces to parties and services outside the scope, and who is responsible for each.',
    fields: [
      { key: 'name', label: 'Interface', kind: 'text', required: true, column: 'Interface', help: 'Short name of the interface or dependency.' },
      { key: 'description', label: 'Description', kind: 'textarea', column: 'Description', help: 'What is exchanged or relied upon.' },
      { key: 'responsibility', label: 'Responsibility or agreement', kind: 'textarea', column: 'Responsibility', help: 'Who is responsible and which agreement regulates it, for example a service level agreement.' },
      { key: 'partyId', label: 'Interested party', kind: 'partyLink', help: 'Optional link to the interested party on the other side of the interface.' },
      { key: 'documentId', label: 'Agreement document', kind: 'documentLink', help: 'Optional link to the controlled document that regulates the interface.' },
    ],
    blank: { name: '', description: '', responsibility: '', partyId: null, documentId: null },
  },
  compliance: {
    slug: 'compliance', title: 'Compliance obligations', clause: 'Chapter 7 (clause 4.2 c)', orderable: true,
    help: 'Laws, regulations, contracts and standards that apply. Each stays "To confirm" until a person has decided how it applies.',
    fields: [
      { key: 'name', label: 'Obligation', kind: 'text', required: true, column: 'Obligation', help: 'Name of the law, regulation, contract or standard.' },
      { key: 'kind', label: 'Kind', kind: 'select', options: KINDS, column: 'Kind', help: 'Where the obligation comes from.' },
      { key: 'applicability', label: 'Applicability', kind: 'select', options: APPLICABILITY, column: 'Applicability', help: 'In scope: met inside the ISMS. Interface only: met at an interface. To confirm: not decided yet, which blocks approval.' },
      { key: 'note', label: 'Note', kind: 'textarea', column: 'Note', help: 'How the obligation reaches the ISMS, or what is still to be clarified.' },
      { key: 'partyId', label: 'Interested party', kind: 'partyLink', help: 'Optional link to the party that imposes the obligation.' },
    ],
    blank: { name: '', kind: 'LEGAL', applicability: 'TO_CONFIRM', note: '', partyId: null },
  },
  references: {
    slug: 'references', title: 'Reference documents', clause: 'Chapter 2', orderable: true,
    help: 'Documents the scope refers to: a register document, or an external title such as a standard. Name exactly one of the two.',
    fields: [
      { key: 'documentId', label: 'Register document', kind: 'documentLink', column: 'Register document', help: 'A controlled document from Policies & Documents. Its code and current version are shown in the document.' },
      { key: 'externalTitle', label: 'External title', kind: 'text', column: 'External title', help: 'Title of a document outside the register, for example a standard. Leave empty when a register document is chosen.' },
      { key: 'externalVersion', label: 'External version', kind: 'text', column: 'Version', help: 'Version or date of the external document.' },
      { key: 'content', label: 'Content', kind: 'textarea', column: 'Content', help: 'What the document contains, in a few words.' },
    ],
    blank: { documentId: null, externalTitle: '', externalVersion: '', content: '' },
  },
  'system-categories': {
    slug: 'system-categories', title: 'Systems and services in scope', clause: 'Chapter 4.4', orderable: true,
    help: 'Categories of systems and services the ISMS covers, such as production platforms or office IT.',
    fields: [
      { key: 'name', label: 'Category', kind: 'text', required: true, column: 'Category', help: 'Name of the category.' },
      { key: 'description', label: 'Description', kind: 'textarea', column: 'Description', help: 'What belongs to the category.' },
    ],
    blank: { name: '', description: '' },
  },
  entities: {
    slug: 'entities', title: 'Legal entities and locations', clause: 'Chapter 4.2', orderable: true,
    help: 'The legal entities and locations inside the organisational boundary.',
    fields: [
      { key: 'name', label: 'Name', kind: 'text', required: true, column: 'Name', help: 'Name of the legal entity or location.' },
      { key: 'kind', label: 'Kind', kind: 'select', options: ['LEGAL_ENTITY', 'LOCATION'], column: 'Kind', help: 'Whether this is a legal entity or a physical location.' },
      { key: 'note', label: 'Note', kind: 'textarea', column: 'Note', help: 'Anything an auditor should know, for example which activities happen there.' },
    ],
    blank: { name: '', kind: 'LEGAL_ENTITY', note: '' },
  },
  'review-triggers': {
    slug: 'review-triggers', title: 'Review triggers', clause: 'Chapter 9', orderable: true,
    help: 'Events that make the scope document be reviewed before its regular review cycle.',
    fields: [
      { key: 'text', label: 'Trigger', kind: 'textarea', required: true, column: 'Trigger', help: 'The event, for example a new location, a merger or a significant incident.' },
    ],
    blank: { text: '' },
  },
  revisions: {
    slug: 'revisions', title: 'Revision history', clause: 'Chapter 9', orderable: false,
    help: 'Every approval adds a row by itself. Add rows here only for versions approved before this document was kept in SecMan.',
    fields: [
      { key: 'version', label: 'Version', kind: 'text', required: true, column: 'Version', help: 'Version number of the older document, for example 0.9.' },
      { key: 'revisionDate', label: 'Date', kind: 'date', required: true, column: 'Date', help: 'When that version was approved.' },
      { key: 'decision', label: 'Decision', kind: 'text', column: 'Decision', help: 'How it was approved, for example "Council majority decision".' },
      { key: 'comment', label: 'Comment', kind: 'textarea', column: 'Comment', help: 'What changed in that version.' },
    ],
    blank: { version: '', revisionDate: '', decision: '', comment: '' },
  },
};

/** A free-text chapter: its label and the help text of its text box. */
export interface SectionDef { key: SectionKey; label: string; help: string }

export const SECTIONS: Record<SectionKey, SectionDef> = {
  PURPOSE: { key: 'PURPOSE', label: 'Introduction and purpose', help: 'Why the scope document exists and who it is for. Write ${org} and ${unit} to insert the organisation and ISMS unit names from the cover tab.' },
  PHYSICAL_SECURITY: { key: 'PHYSICAL_SECURITY', label: 'Physical security', help: 'How premises and equipment are protected, or which party is responsible for it. Appears as chapter 4.5.' },
  PROCESS_NOTE: { key: 'PROCESS_NOTE', label: 'Note on processes', help: 'A change note shown under the process table, for example when a process was split in two.' },
  SOA_NOTE: { key: 'SOA_NOTE', label: 'Note on the Statement of Applicability', help: 'Text introducing the Statement of Applicability in chapter 8. The counts are added automatically.' },
  COMPLIANCE_INTRO: { key: 'COMPLIANCE_INTRO', label: 'Compliance introduction', help: 'Text introducing the compliance obligations in chapter 7.' },
  REVIEW_INTRO: { key: 'REVIEW_INTRO', label: 'Review introduction', help: 'Text introducing the review triggers in chapter 9.' },
  ORG_INTRO: { key: 'ORG_INTRO', label: 'Organisation introduction', help: 'Text introducing the roles and responsibilities in chapter 5.' },
};

/** One chapter tab of the scope document page. */
export interface ScopeTab { id: string; label: string }

/** The chapters in the order of the document. */
export const SCOPE_TABS: readonly ScopeTab[] = [
  { id: 'cover', label: 'Cover' }, { id: 'purpose', label: 'Purpose' }, { id: 'references', label: 'References' },
  { id: 'context', label: 'Context' }, { id: 'scope', label: 'Scope' }, { id: 'processes', label: 'Processes' },
  { id: 'systems', label: 'Systems' }, { id: 'exclusions', label: 'Exclusions' }, { id: 'interfaces', label: 'Interfaces' },
  { id: 'organisation', label: 'Organisation' }, { id: 'objectives', label: 'Objectives' }, { id: 'compliance', label: 'Compliance' },
  { id: 'soa', label: 'SoA' }, { id: 'review', label: 'Review & History' },
];

/** The ids of a register in display order after moving one row by `delta` places; out-of-range moves change nothing. */
export function moveId(ids: readonly number[], id: number, delta: -1 | 1): number[] {
  const from = ids.indexOf(id);
  const to = from + delta;
  if (from < 0 || to < 0 || to >= ids.length) return [...ids];
  const next = [...ids];
  [next[from], next[to]] = [next[to], next[from]];
  return next;
}

/** Whether a register offers up/down buttons, and under which order slug. */
export const orderSlug = (slug: RegisterSlug): OrderableSlug | null => (REGISTERS[slug].orderable ? (slug as OrderableSlug) : null);

/** Groups rows by their `area`, keeping the first appearance of each area, as the document's process table does. */
export function groupByArea<T extends { area: string }>(rows: readonly T[]): Array<{ area: string; rows: T[] }> {
  const groups: Array<{ area: string; rows: T[] }> = [];
  for (const row of rows) {
    const group = groups.find((g) => g.area === row.area);
    if (group) group.rows.push(row);
    else groups.push({ area: row.area, rows: [row] });
  }
  return groups;
}

/** Counts blockers and warnings of a readiness check, for the status bar badge texts. */
export const countFindings = (findings: Array<{ severity: 'BLOCKER' | 'WARNING' }>): { blockers: number; warnings: number } => ({
  blockers: findings.filter((f) => f.severity === 'BLOCKER').length,
  warnings: findings.filter((f) => f.severity === 'WARNING').length,
});

/** The register slug a suggestion kind is added to. */
export const SUGGEST_SLUG = { processes: 'processes', exclusions: 'exclusions', compliance: 'compliance' } as const;

/** The first line shown for a suggestion in the list. */
export function suggestionTitle(kind: SuggestKind, s: AnySuggestion): string {
  if (kind === 'exclusions') return (s as ExclusionSuggestion).item;
  return (s as ProcessSuggestion | ComplianceSuggestion).name;
}

/** The register request body for an accepted suggestion; applicability is always left for a person to confirm. */
export function suggestionBody(kind: SuggestKind, s: AnySuggestion): Record<string, unknown> {
  if (kind === 'processes') {
    const p = s as ProcessSuggestion;
    return { area: p.area, name: p.name, purpose: p.purpose ?? '', owner: p.owner ?? '', inScope: true };
  }
  if (kind === 'exclusions') {
    const e = s as ExclusionSuggestion;
    return { item: e.item, justification: e.justification, controlIds: e.controlIds };
  }
  const c = s as ComplianceSuggestion;
  return { name: c.name, kind: c.kind, applicability: 'TO_CONFIRM', note: c.note ?? '' };
}
