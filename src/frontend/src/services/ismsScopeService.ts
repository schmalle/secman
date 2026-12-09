import { del, get, post, put } from './ismsService';

/*
 * Client of /api/isms/scope/... (docs/ISMS.md, "Scope document"). Every register follows one shape,
 * so a single set of list/create/update/delete/order calls serves them all; the slug is the path
 * segment the backend maps through a closed set.
 */

export type RegisterSlug =
  | 'processes' | 'exclusions' | 'interfaces' | 'compliance' | 'references'
  | 'system-categories' | 'entities' | 'review-triggers' | 'revisions';

/** Registers whose rows can be put in order; revisions are ordered by date. */
export type OrderableSlug = Exclude<RegisterSlug, 'revisions'> | 'context-issues' | 'interested-parties' | 'responsibilities';

/** The free-text chapters; the same closed set as the backend enum. */
export type SectionKey = 'PURPOSE' | 'PHYSICAL_SECURITY' | 'PROCESS_NOTE' | 'SOA_NOTE' | 'COMPLIANCE_INTRO' | 'REVIEW_INTRO' | 'ORG_INTRO';

/** One row of any scope register as the server returns it; field names depend on the register. */
export type ScopeRow = { id: number } & Record<string, unknown>;

/** Cover sheet fields and the names substituted into the chapter texts. */
export interface ScopeMeta {
  authors: string | null; ownerUnit: string | null; approvingBody: string | null; reviewCycle: string | null;
  classification: 'PUBLIC' | 'INTERNAL' | 'CONFIDENTIAL' | 'RESTRICTED'; organisationName: string | null; ismsUnitName: string | null;
  updatedBy: string | null; updatedAt: string | null;
}
/** The editable part of the cover sheet. */
export type ScopeMetaRequest = Omit<ScopeMeta, 'updatedBy' | 'updatedAt'>;

/** One free-text chapter with who last edited it. */
export interface ScopeSection { key: SectionKey; body: string | null; updatedBy: string | null; updatedAt: string | null }

/** One result of the readiness check; a BLOCKER stops approval. */
export interface ScopeFinding { section: string; severity: 'BLOCKER' | 'WARNING'; message: string }

/** Escaped HTML of the draft with the findings; the page sanitizes it again before display. */
export interface ScopePreview { html: string; findings: ScopeFinding[]; approvable: boolean }

export const ismsScopeApi = {
  preview: () => get<ScopePreview>('/scope/preview'),
  getMeta: () => get<ScopeMeta>('/scope/meta'),
  saveMeta: (b: ScopeMetaRequest) => put<ScopeMeta>('/scope/meta', b),
  listSections: () => get<ScopeSection[]>('/scope/sections'),
  saveSection: (key: SectionKey, body: string) => put<ScopeSection>(`/scope/sections/${key}`, { body }),
  list: (slug: RegisterSlug) => get<ScopeRow[]>(`/scope/${slug}`),
  create: (slug: RegisterSlug, b: Record<string, unknown>) => post<ScopeRow>(`/scope/${slug}`, b),
  update: (slug: RegisterSlug, id: number, b: Record<string, unknown>) => put<ScopeRow>(`/scope/${slug}/${id}`, b),
  remove: (slug: RegisterSlug, id: number) => del(`/scope/${slug}/${id}`),
  convertLegacyExclusions: () => post<ScopeRow[]>('/scope/exclusions/convert-legacy'),
  reorder: (slug: OrderableSlug, ids: number[]) => put<void>(`/scope/order/${slug}`, { ids }),
};
