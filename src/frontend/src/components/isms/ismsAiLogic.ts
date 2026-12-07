/*
 * Pure helpers for the AI assistant, the auditor export and the review mail
 * flow. Kept free of JSX so the node:test tier can import it. The backend
 * re-checks every rule here; this only decides what the UI offers.
 */
import type { AiAnalysisDto, AiJobDto, AiVerdict, GapSeverity, ReviewParticipantDto } from '../../services/ismsService';

/** Seconds between job-list refreshes while something is still running. */
export const JOB_POLL_MS = 4000;

const ACTIVE_JOB_STATES = ['QUEUED', 'RUNNING'];

/** Polling is only worth the traffic while at least one job can still change. */
export const shouldPoll = (jobs: ReadonlyArray<Pick<AiJobDto, 'status'>>): boolean =>
  jobs.some((job) => ACTIVE_JOB_STATES.includes(job.status));

/** The jobs endpoint is documented as paged; accept a bare array too so a contract tweak cannot blank the table. */
export function jobItems(raw: { items?: AiJobDto[] } | AiJobDto[] | null | undefined): AiJobDto[] {
  if (!raw) return [];
  return Array.isArray(raw) ? raw : raw.items ?? [];
}

/** Bootstrap badge colour for a review verdict; unknown values stay neutral. */
export function verdictBadge(verdict: AiVerdict | string | null | undefined): string {
  if (verdict === 'ADEQUATE') return 'bg-success';
  if (verdict === 'NEEDS_IMPROVEMENT') return 'bg-warning text-dark';
  if (verdict === 'INADEQUATE') return 'bg-danger';
  return 'bg-secondary';
}

/** Bootstrap badge colour for a gap severity. */
export function severityBadge(severity: GapSeverity | string | null | undefined): string {
  if (severity === 'HIGH') return 'bg-danger';
  if (severity === 'MEDIUM') return 'bg-warning text-dark';
  if (severity === 'LOW') return 'bg-info text-dark';
  return 'bg-secondary';
}

/** A CAPA can be raised from a gap only once; the server answers 400 for a repeat. */
export const canRaiseGapAction = (gap: { correctiveActionId?: number | null }): boolean =>
  gap.correctiveActionId === null || gap.correctiveActionId === undefined;

/** Share of finished items of a job as 0-100, or null when the job reports no total. */
export function jobProgressPercent(job: Pick<AiJobDto, 'progressTotal' | 'progressDone'>): number | null {
  if (!job.progressTotal || job.progressTotal <= 0) return null;
  const done = Math.min(Math.max(job.progressDone ?? 0, 0), job.progressTotal);
  return Math.round((done / job.progressTotal) * 100);
}

/** Actions need a switched-on integration with an API key; both are named in the notice otherwise. */
export const aiUsable = (status: { enabled: boolean; configured: boolean } | null | undefined): boolean =>
  !!status && status.enabled && status.configured;

/** Which setting names to mention when the AI integration cannot be used. */
export function aiMissingSettings(status: { enabled: boolean; configured: boolean }): string[] {
  const missing: string[] = [];
  if (!status.enabled) missing.push('SECMAN_ISMS_AI_ENABLED');
  if (!status.configured) missing.push('OPENROUTER_API_KEY');
  return missing;
}

/** Documents that already have content cannot be regenerated; only missing or empty drafts get the button. */
export const canGenerateEntry = (entry: { documentId: number | null; documentStatus: string | null }): boolean =>
  entry.documentId === null || entry.documentStatus === 'DRAFT';

/** Distinct, ordered label for a job's subject so the table needs no extra lookups. */
export function jobSubject(job: Pick<AiJobDto, 'kind' | 'catalogueCode' | 'documentId' | 'versionId'>): string {
  if (job.kind === 'GENERATE_ALL') return 'All missing documents';
  if (job.catalogueCode) return job.catalogueCode;
  if (job.documentId !== null) return `Document #${job.documentId}${job.versionId !== null ? ` / version #${job.versionId}` : ''}`;
  return '-';
}

const num = (v: unknown): number => (typeof v === 'number' ? v : 0);

/** Merges the grouped sections of the analysis into one flat shape; the docs list the fields by group, not by nesting. */
export function normalizeAnalysis(raw: unknown): AiAnalysisDto {
  const root = (raw && typeof raw === 'object' ? raw : {}) as Record<string, unknown>;
  const flat: Record<string, unknown> = {};
  for (const [key, value] of Object.entries(root)) {
    const isGroup = value && typeof value === 'object' && !Array.isArray(value) && !['verdictCounts', 'gapsBySeverity'].includes(key);
    if (isGroup) Object.assign(flat, value); else flat[key] = value;
  }
  const arr = <T,>(v: unknown): T[] => (Array.isArray(v) ? (v as T[]) : []);
  return {
    catalogueTotal: num(flat.catalogueTotal), mandatoryTotal: num(flat.mandatoryTotal),
    mandatoryPresent: num(flat.mandatoryPresent), mandatoryApproved: num(flat.mandatoryApproved),
    missingMandatory: arr(flat.missingMandatory),
    documentsTotal: num(flat.documentsTotal), documentsReviewed: num(flat.documentsReviewed),
    documentsNeverReviewed: arr(flat.documentsNeverReviewed),
    averageScore: typeof flat.averageScore === 'number' ? flat.averageScore : null,
    verdictCounts: (flat.verdictCounts as AiAnalysisDto['verdictCounts']) ?? {},
    lowestScored: arr(flat.lowestScored ?? flat.lowest ?? flat.lowestScoredDocuments),
    gapsBySeverity: (flat.gapsBySeverity as AiAnalysisDto['gapsBySeverity']) ?? {},
    gapsByClause: arr(flat.gapsByClause),
  };
}

/** Parses the `?review=<id>` link from the invitation mail; anything but a positive integer is ignored. */
export function parseReviewParam(search: string): number | null {
  const value = new URLSearchParams(search).get('review');
  if (!value || !/^\d{1,12}$/.test(value)) return null;
  const id = Number(value);
  return id > 0 ? id : null;
}

/** INVITATION goes out while the review is open, MINUTES once it is final. */
export const mailKindForStatus = (status: string): 'INVITATION' | 'MINUTES' => (status === 'FINAL' ? 'MINUTES' : 'INVITATION');

/** Only an invited participant who still holds ISMS_MANAGER may answer, and only while the review is DRAFT. */
export function canRespond(
  status: string, participants: ReadonlyArray<Pick<ReviewParticipantDto, 'userId'>>,
  userId: number | null | undefined, roles: readonly string[] | null | undefined,
): boolean {
  if (status !== 'DRAFT' || userId === null || userId === undefined) return false;
  if (!roles || !roles.includes('ISMS_MANAGER')) return false;
  return participants.some((participant) => participant.userId === userId);
}

/** Short text for a participant's mail delivery state. */
export function deliveryLabel(delivered: boolean | null | undefined, lastMailKind: string | null | undefined): string {
  if (!lastMailKind) return 'Not sent';
  return delivered ? `${lastMailKind.toLowerCase()} delivered` : `${lastMailKind.toLowerCase()} failed`;
}

/** Selection helper for the recipient checklist: toggles one id without mutating the input. */
export const toggleId = (ids: readonly number[], id: number): number[] =>
  (ids.includes(id) ? ids.filter((existing) => existing !== id) : [...ids, id]);

/** Auditor export choice to its backend query value; the default is the current approved versions. */
export const auditScopeLabel = (scope: 'approved' | 'all'): string =>
  (scope === 'all' ? 'All versions of every document' : 'Approved documents (current version)');
