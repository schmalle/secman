/*
 * Pure ISMS helpers: status badges, which lifecycle actions are valid in a
 * given status (mirrors the transition tables in docs/ISMS.md) and small
 * formatting functions. The backend re-validates every transition; this only
 * decides which buttons to offer.
 */

export type DocumentStatus = 'DRAFT' | 'IN_REVIEW' | 'APPROVED' | 'RETIRED';
/** Lifecycle verbs sent to the document transition endpoint. */
export type DocumentAction = 'SUBMIT' | 'APPROVE' | 'REJECT' | 'REVISE' | 'RETIRE';
/** Internal audit states, in lifecycle order. */
export type AuditStatus = 'PLANNED' | 'IN_PROGRESS' | 'REPORTED' | 'CLOSED';
/** Lifecycle verbs sent to the audit transition endpoint. */
export type AuditAction = 'START' | 'REPORT' | 'CLOSE';
/** Corrective action workflow states, in order. */
export type CapaStatus = 'OPEN' | 'ANALYSIS' | 'IMPLEMENTATION' | 'VERIFICATION' | 'CLOSED';

export const CAPA_STEPS: CapaStatus[] = ['OPEN', 'ANALYSIS', 'IMPLEMENTATION', 'VERIFICATION', 'CLOSED'];

const DOCUMENT_ACTIONS: Record<string, DocumentAction[]> = {
  DRAFT: ['SUBMIT', 'RETIRE'],
  IN_REVIEW: ['APPROVE', 'REJECT'],
  APPROVED: ['REVISE', 'RETIRE'],
  RETIRED: [],
};

const AUDIT_ACTIONS: Record<string, AuditAction[]> = {
  PLANNED: ['START'],
  IN_PROGRESS: ['REPORT'],
  REPORTED: ['CLOSE'],
  CLOSED: [],
};

/** One offered workflow step for a corrective action. */
export interface CapaMove {
  to: CapaStatus;
  label: string;
  /** Needs the effectiveness note. */
  needsNote?: boolean;
  /** Rework path, shown as secondary. */
  backward?: boolean;
}

const CAPA_MOVES: Record<string, CapaMove[]> = {
  OPEN: [{ to: 'ANALYSIS', label: 'Start analysis' }],
  ANALYSIS: [{ to: 'IMPLEMENTATION', label: 'Start implementation' }],
  IMPLEMENTATION: [{ to: 'VERIFICATION', label: 'Submit for verification' }],
  VERIFICATION: [
    { to: 'CLOSED', label: 'Verified effective - close', needsNote: true },
    { to: 'IMPLEMENTATION', label: 'Not effective - back to implementation', backward: true },
  ],
  CLOSED: [],
};

export const allowedDocumentActions = (status: string): DocumentAction[] => DOCUMENT_ACTIONS[status] ?? [];
export const allowedAuditActions = (status: string): AuditAction[] => AUDIT_ACTIONS[status] ?? [];
export const allowedCapaMoves = (status: string): CapaMove[] => CAPA_MOVES[status] ?? [];

/** Only an APPROVED document can be re-confirmed. */
export const canConfirmReview = (status: string): boolean => status === 'APPROVED';
/** Versions can only be uploaded while the document is a draft. */
export const canUploadVersion = (status: string): boolean => status === 'DRAFT';
export const canDeleteDocument = (status: string): boolean => status === 'DRAFT' || status === 'RETIRED';
export const canEditCapa = (status: string): boolean => status !== 'CLOSED';
export const canDeleteCapa = (status: string, auditFindingId?: number | null): boolean =>
  status === 'OPEN' && !auditFindingId;
export const canDeleteAudit = (status: string): boolean => status === 'PLANNED';
export const canEditFindings = (auditStatus: string): boolean => auditStatus === 'IN_PROGRESS';
export const isDraftReview = (status: string): boolean => status === 'DRAFT';

/** Maps any ISMS status or severity string to a Bootstrap badge colour; unknown values stay neutral. */
export function badgeClass(status: string | null | undefined): string {
  switch (status) {
    case 'ACTIVE':
    case 'APPROVED':
    case 'IMPLEMENTED':
    case 'COMPLETED':
    case 'CLOSED':
    case 'FINAL':
    case 'ON_TRACK':
      return 'bg-success';
    case 'IN_REVIEW':
    case 'IN_PROGRESS':
    case 'PARTIAL':
    case 'ANALYSIS':
    case 'IMPLEMENTATION':
    case 'VERIFICATION':
    case 'REPORTED':
      return 'bg-info text-dark';
    case 'PLANNED':
    case 'OPEN':
    case 'DRAFT':
    case 'NO_DATA':
    case 'MISSING':
      return 'bg-secondary';
    case 'OFF_TRACK':
    case 'MAJOR_NC':
    case 'MAJOR':
      return 'bg-danger';
    case 'MINOR_NC':
    case 'MINOR':
    case 'NOT_STARTED':
      return 'bg-warning text-dark';
    case 'CANCELLED':
    case 'RETIRED':
      return 'bg-dark';
    default:
      return 'bg-secondary';
  }
}

/** "IN_REVIEW" -> "In review". */
export function humanize(value: string | null | undefined): string {
  if (!value) return '';
  const s = value.replace(/_/g, ' ').toLowerCase();
  return s.charAt(0).toUpperCase() + s.slice(1);
}

/** Overdue when a due date exists, lies before today (YYYY-MM-DD) and the item is not finished. */
export function isOverdue(dueDate: string | null | undefined, finished: boolean, today: string = todayIso()): boolean {
  if (!dueDate || finished) return false;
  return dueDate < today;
}

export function todayIso(now: Date = new Date()): string {
  return now.toISOString().slice(0, 10);
}

/** Rounds to `digits` decimals, dropping a trailing .0; '-' when the value is unknown. */
export function formatPercent(value: number | null | undefined, digits = 1): string {
  if (value === null || value === undefined || Number.isNaN(value)) return '-';
  return `${value.toFixed(digits).replace(/\.0+$/, '')}%`;
}

/** Clamp for progress bars: the API may send values slightly outside 0..100. */
export function clampPercent(value: number | null | undefined): number {
  if (value === null || value === undefined || Number.isNaN(value)) return 0;
  return Math.max(0, Math.min(100, value));
}

/** SoA: a non-applicable control needs a justification (the backend checks too). */
export function soaValidationError(applicable: boolean, justification: string): string | null {
  if (!applicable && justification.trim() === '') {
    return 'A justification is required when a control is not applicable.';
  }
  return null;
}

/** Parses stored JSON text; returns null for empty or malformed input instead of throwing. */
export function safeParseJson(text: string | null | undefined): unknown {
  if (!text) return null;
  try {
    return JSON.parse(text);
  } catch {
    return null;
  }
}

/**
 * Flattens the management review inputs snapshot into label/value lines so
 * it can be rendered as plain text. Nested objects are joined with a dot path.
 */
export function flattenSnapshot(value: unknown, prefix = '', depth = 0): Array<{ label: string; value: string }> {
  if (value === null || value === undefined) return prefix ? [{ label: prefix, value: '-' }] : [];
  if (typeof value !== 'object') return [{ label: prefix, value: String(value) }];
  if (depth > 4) return [{ label: prefix, value: '...' }];
  const out: Array<{ label: string; value: string }> = [];
  for (const [k, v] of Object.entries(value as Record<string, unknown>)) {
    const path = prefix ? `${prefix}.${k}` : k;
    if (v !== null && typeof v === 'object') out.push(...flattenSnapshot(v, path, depth + 1));
    else out.push({ label: path, value: v === null || v === undefined ? '-' : String(v) });
  }
  return out;
}

/** Owners saved as free text, or users since removed, stay selectable so an edit does not drop them. */
export const ownerOptions = (users: readonly string[], current: string): string[] =>
  (current && !users.includes(current) ? [current, ...users] : [...users]);

/** People stored in one text column, as typed before or added from the list. */
export const splitPeople = (value: string | null | undefined): string[] =>
  (value ?? '').split(/[,;\n]/).map((name) => name.trim()).filter(Boolean);

export function addPerson(value: string | null | undefined, person: string): string {
  const people = splitPeople(value);
  const name = person.trim();
  if (name && !people.some((existing) => existing.toLowerCase() === name.toLowerCase())) people.push(name);
  return people.join(', ');
}

export const isEmail = (value: string): boolean => /^[^@\s,;]+@[^@\s,;]+\.[^@\s,;]+$/.test(value);

