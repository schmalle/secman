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

/** AI proposals; every list is a suggestion only, nothing is stored until it is added through a register. */
export type SuggestKind = 'processes' | 'exclusions' | 'compliance';
/** A proposed process; `reason` says why it fits the organisation. */
export interface ProcessSuggestion { area: string; name: string; purpose: string | null; owner: string | null; reason: string | null }
/** A proposed exclusion with the Annex A controls it affects. */
export interface ExclusionSuggestion { item: string; justification: string; controlIds: number[]; controlRefs: string[] }
/** A proposed obligation; its applicability is always confirmed by a person. */
export interface ComplianceSuggestion { name: string; kind: string; note: string | null }
/** Proposed KPI wording for an existing objective. */
export interface KpiSuggestion { objectiveId: number; metric: string | null; kpiSource: string; unit: string | null; direction: string; targetHint: string | null }
/** Aggregate inventory figures within the caller's own access, with category proposals. */
export interface AssetSuggestions {
  assetCount: number; byType: Array<{ type: string; count: number }>; cloudAccountCount: number; adDomainCount: number;
  categories: Array<{ name: string; description: string }>;
}
/** Any of the three register proposals. */
export type AnySuggestion = ProcessSuggestion | ExclusionSuggestion | ComplianceSuggestion;

export const ismsScopeApi = {
  suggestItems: (kind: SuggestKind, description: string) =>
    post<{ items: AnySuggestion[]; model: string }>(`/ai/scope/${kind}/suggestions`, { description }, 'Could not get suggestions'),
  suggestKpis: () => post<{ items: KpiSuggestion[]; model: string }>('/ai/scope/kpis/suggestions', undefined, 'Could not get suggestions'),
  draftSection: (key: SectionKey, description: string) =>
    post<{ text: string; model: string }>(`/ai/scope/sections/${key}/suggestions`, { description }, 'Could not draft the text'),
  reviewFiledDocument: () => post<{ id: number }>('/ai/scope/review', {}, 'Could not start the review'),
  suggestAssets: () => get<AssetSuggestions>('/scope/suggestions/assets', 'Could not read the asset inventory'),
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
