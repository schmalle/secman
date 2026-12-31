import { authenticatedDelete, authenticatedGet, authenticatedPost, authenticatedPut } from '../utils/auth';
import { downloadResponse } from '../utils/download';

const BASE = '/api/isms';

/** Carries the HTTP status so pages can show "access denied" for 403 without logging an error. */
export class IsmsApiError extends Error {
  status: number;
  /** `status` is the HTTP status of the failed response. */
  constructor(message: string, status: number) {
    super(message);
    this.status = status;
  }
}

/** Page envelope returned by every list endpoint; `page` is zero-based. */
export interface Paged<T> { items: T[]; total: number; page: number; size: number }
/** Query parameters shared by the paged list endpoints. */
export interface PageParams { page?: number; size?: number }

/** Builds the error for a non-2xx response; 403 gets a fixed message so no backend detail leaks into the UI. */
async function failure(response: Response, fallback: string): Promise<IsmsApiError> {
  const body = await response.json().catch(() => ({}));
  const message = response.status === 403
    ? 'You do not have access to this workspace.'
    : (body && (body.error || body.message)) || `${fallback} (${response.status})`;
  return new IsmsApiError(message, response.status);
}

/** Throws on non-2xx; maps 204 and empty bodies to undefined so callers can type void endpoints. */
export async function parse<T>(response: Response, fallback: string): Promise<T> {
  if (!response.ok) throw await failure(response, fallback);
  if (response.status === 204) return undefined as T;
  const text = await response.text();
  return (text ? JSON.parse(text) : undefined) as T;
}

/** Query string builder that skips unset, null and empty values; returns '' or a leading '?'. */
export function qs(params: object): string {
  const p = new URLSearchParams();
  for (const [k, v] of Object.entries(params) as Array<[string, unknown]>) {
    if (v !== undefined && v !== null && v !== '') p.set(k, String(v));
  }
  const s = p.toString();
  return s ? `?${s}` : '';
}

export const get = <T>(path: string, fallback = 'Request failed') => authenticatedGet(`${BASE}${path}`).then((r) => parse<T>(r, fallback));
export const post = <T>(path: string, body?: unknown, fallback = 'Request failed') => authenticatedPost(`${BASE}${path}`, body).then((r) => parse<T>(r, fallback));
export const put = <T>(path: string, body: unknown, fallback = 'Save failed') => authenticatedPut(`${BASE}${path}`, body).then((r) => parse<T>(r, fallback));
export const del = (path: string) => authenticatedDelete(`${BASE}${path}`).then((r) => parse<void>(r, 'Delete failed'));

/** For the single-table clause 4/5.3 registers: one page at the server's maximum size, unwrapped. */
const register = <T>(path: string, params: object = {}) =>
  get<Paged<T>>(`${path}${qs({ ...params, size: 200 })}`).then((page) => page.items);

/** Streams an authenticated file response to the browser's save dialog. */
export async function downloadFile(url: string, fallbackName: string): Promise<void> {
  const response = await authenticatedGet(url);
  if (!response.ok) throw await failure(response, 'Download failed');
  await downloadResponse(response, fallbackName);
}

const download = (path: string, fallbackName: string) => downloadFile(`${BASE}${path}`, fallbackName);

/** True when an error is the expected "not allowed" answer. */
export const isForbidden = (e: unknown): boolean => e instanceof IsmsApiError && e.status === 403;

// ---- Types ----------------------------------------------------------------

export interface DashboardDto {
  scope: { status: 'DRAFT' | 'APPROVED' | 'MISSING'; approvedAt: string | null };
  soa: { total: number; applicable: number; notApplicable: number; implemented: number; partial: number; planned: number; notStarted: number; implementationPercent: number };
  documents: { total: number; draft: number; inReview: number; approved: number; retired: number; reviewOverdue: number };
  correctiveActions: { open: number; overdue: number; majorOpen: number; byStatus: Record<string, number> };
  audits: { planned: number; inProgress: number; reported: number; closed: number; nextPlanned: { id: number; title: string; plannedStart: string } | null };
  objectives: { total: number; onTrack: number; offTrack: number; noData: number };
  awareness: { total: number; completed: number; averageCompletionPercent: number };
  riskTreatments: { open: number; overdue: number; pendingAcceptance: number };
  lastManagementReview: string | null;
  overdueItems: number;
}

/** ISMS scope as stored; a MISSING status means no scope row exists yet and every field is null. */
export interface ScopeDto {
  id: number | null;
  scopeStatement: string | null;
  boundaries: string | null;
  exclusions: string | null;
  version: string | null;
  status: 'DRAFT' | 'APPROVED' | 'MISSING';
  approvedBy: string | null;
  approvedAt: string | null;
  updatedBy: string | null;
  updatedAt: string | null;
}
/** Editable scope fields; saving always produces a DRAFT that needs a fresh approval. */
export interface ScopeRequest { scopeStatement: string; boundaries: string; exclusions: string; version: string }

/** Impact rating of a context issue. */
export type Impact = 'LOW' | 'MEDIUM' | 'HIGH';
/** Body for creating or updating an internal/external context issue (clause 4.1). */
export interface ContextIssueRequest { kind: 'INTERNAL' | 'EXTERNAL'; title: string; description: string; impact: Impact; treatment: string }
/** Stored context issue: the request fields plus the server id. */
export interface ContextIssueDto extends ContextIssueRequest { id: number }

/** Stakeholder category of an interested party. */
export type PartyCategory = 'CUSTOMER' | 'REGULATOR' | 'EMPLOYEE' | 'SUPPLIER' | 'SHAREHOLDER' | 'PARTNER' | 'OTHER';
/** Body for an interested party and its requirements (clause 4.2). */
export interface InterestedPartyRequest { name: string; category: PartyCategory; requirements: string; addressedBy: string; inScope: boolean }
/** Stored interested party: the request fields plus the server id. */
export interface InterestedPartyDto extends InterestedPartyRequest { id: number }

/** Body for an ISMS role with its assignee and deputy (clause 5.3). */
export interface ResponsibilityRequest { roleName: string; responsibilities: string; assignee: string; deputy: string }
/** Stored responsibility: the request fields plus the server id. */
export interface ResponsibilityDto extends ResponsibilityRequest { id: number }

/** Kind of controlled document. */
export type DocType = 'POLICY' | 'PROCEDURE' | 'STANDARD' | 'GUIDELINE' | 'RECORD' | 'OTHER';
/** Confidentiality label of a controlled document. */
export type Classification = 'PUBLIC' | 'INTERNAL' | 'CONFIDENTIAL' | 'RESTRICTED';
/** Editable metadata of a controlled document; the lifecycle status is changed only by transitions. */
export interface DocumentRequest { docCode: string; title: string; docType: DocType; classification: Classification; owner: string; description: string; reviewIntervalMonths: number }
/** Controlled document with its server-derived lifecycle and review dates. */
export interface DocumentDto extends DocumentRequest {
  id: number; status: string; currentVersion: string | null; lastReviewedOn: string | null; nextReviewOn: string | null;
  reviewOverdue: boolean; submittedBy: string | null; approvedBy: string | null; approvedAt: string | null;
  versionCount: number; createdAt: string; updatedAt: string;
}
/** One uploaded file version; `sha256` lets reviewers verify the downloaded bytes. */
export interface DocumentVersionDto { id: number; versionLabel: string; filename: string; contentType: string; sizeBytes: number; sha256: string; changeNote: string | null; uploadedBy: string; uploadedAt: string }

/** ISO 27001 Annex A control theme. */
export type Theme = 'ORGANIZATIONAL' | 'PEOPLE' | 'PHYSICAL' | 'TECHNOLOGICAL';
/** Implementation progress of a control in the Statement of Applicability. */
export type ImplStatus = 'NOT_STARTED' | 'PLANNED' | 'PARTIAL' | 'IMPLEMENTED';
/** Statement of Applicability row with the ids of its linked requirements, risks and documents. */
export interface SoaControlDto {
  id: number; controlRef: string; title: string; theme: Theme; applicable: boolean; justification: string | null;
  implementationStatus: ImplStatus; owner: string | null; evidence: string | null; lastReviewedOn: string | null;
  requirementIds: number[]; riskIds: number[]; documentIds: number[]; updatedBy: string | null; updatedAt: string | null;
}
/** Id plus display label for a linked entity, so the UI needs no extra lookups. */
export interface LinkLabel { id: number; label: string }
/** SoA row with resolved labels for its links. */
export interface SoaControlDetailDto extends SoaControlDto { links: { requirements: LinkLabel[]; risks: LinkLabel[]; documents: LinkLabel[] } }
/** Editable SoA fields; a non-applicable control needs a justification (checked server-side too). */
export interface SoaUpdateRequest {
  applicable: boolean; justification: string; implementationStatus: ImplStatus; owner: string; evidence: string;
  lastReviewedOn: string | null; requirementIds: number[]; riskIds: number[]; documentIds: number[];
}

/** Risk treatment strategy (ISO 27005 wording). */
export type TreatmentOption = 'MITIGATE' | 'ACCEPT' | 'TRANSFER' | 'AVOID';
/** Progress of a risk treatment. */
export type TreatmentStatus = 'PLANNED' | 'IN_PROGRESS' | 'COMPLETED' | 'CANCELLED';
/** Qualitative risk level. */
export type RiskLevel = 'LOW' | 'MEDIUM' | 'HIGH' | 'CRITICAL';
/** Body for a treatment plan against one existing risk assessment. */
export interface RiskTreatmentRequest {
  riskId: number; option: TreatmentOption; description: string; owner: string; dueDate: string | null;
  status: TreatmentStatus; residualRiskLevel: RiskLevel | null; controlIds: number[];
}
/** Treatment plan with the risk name and acceptance data resolved by the server. */
export interface RiskTreatmentDto extends RiskTreatmentRequest {
  id: number; riskName: string; riskLevel: string | null; acceptedBy: string | null; acceptedAt: string | null;
  overdue: boolean; createdAt: string; updatedAt: string;
}
/** Slim risk row for the treatment picker. */
export interface RiskPickerDto { id: number; name: string; riskLevel: string | null; status: string | null }

/** Where an objective takes its measured value from; MANUAL uses `currentValue`. */
export type KpiSource = 'MANUAL' | 'EDR_COVERAGE' | 'AWS_CLEAN_SERVER';
/** Body for a measurable security objective (clause 6.2). */
export interface ObjectiveRequest {
  title: string; description: string; metric: string; targetValue: number | null; currentValue: number | null; unit: string;
  direction: 'AT_LEAST' | 'AT_MOST'; kpiSource: KpiSource; owner: string; dueDate: string | null;
}
/** Objective with the server-computed measured value and track status. */
export interface ObjectiveDto extends ObjectiveRequest {
  id: number; measuredValue: number | null; trackStatus: 'ON_TRACK' | 'OFF_TRACK' | 'NO_DATA'; createdAt: string; updatedAt: string;
}

/** Type of an awareness activity. */
export type AwarenessKind = 'TRAINING' | 'CAMPAIGN' | 'PHISHING_SIMULATION' | 'BRIEFING';
/** Body for a planned or completed awareness activity. */
export interface AwarenessRequest {
  title: string; kind: AwarenessKind; audience: string; mandatory: boolean; plannedOn: string | null; completedOn: string | null;
  participantsTarget: number; participantsCompleted: number; notes: string;
}
/** Awareness activity with the server-computed completion percentage. */
export interface AwarenessDto extends AwarenessRequest { id: number; completionPercent: number }

/** Editable internal-audit fields; status changes only through transitions. */
export interface AuditRequest { title: string; scope: string; criteria: string; leadAuditor: string; plannedStart: string | null; plannedEnd: string | null }
/** Internal audit with finding counters maintained by the server. */
export interface AuditDto extends AuditRequest {
  id: number; actualEnd: string | null; status: string; conclusion: string | null; findingCount: number; openNonconformities: number;
  createdAt: string; updatedAt: string;
}
/** Audit finding classification; MAJOR_NC and MINOR_NC are nonconformities. */
export type FindingType = 'MAJOR_NC' | 'MINOR_NC' | 'OBSERVATION' | 'OPPORTUNITY';
/** Body for an audit finding, optionally tied to an SoA control. */
export interface FindingRequest { findingType: FindingType; clause: string; controlId: number | null; description: string }
/** Audit finding with the corrective action raised from it, if any. */
export interface FindingDto extends FindingRequest { id: number; auditId: number; controlRef: string | null; correctiveActionId: number | null; correctiveActionRef: string | null }

/** Editable management review fields (clause 9.3). */
export interface ManagementReviewRequest { title: string; reviewDate: string | null; attendees: string; discussion: string; decisions: string }
/** Review with a JSON `inputsSnapshot` string; FINAL reviews are read-only. */
export interface ManagementReviewDto extends ManagementReviewRequest {
  id: number; inputsSnapshot: string | null; status: 'DRAFT' | 'FINAL'; finalizedBy: string | null; finalizedAt: string | null; createdAt: string; updatedAt: string;
}
/** Body for a follow-up action raised from a management review. */
export interface ReviewActionRequest { title: string; description: string; owner: string; dueDate: string | null }

/** Corrective or preventive action category. */
export type CapaKind = 'NONCONFORMITY' | 'IMPROVEMENT';
/** Origin that triggered a corrective action. */
export type CapaSource = 'AUDIT' | 'MANAGEMENT_REVIEW' | 'INCIDENT' | 'MONITORING' | 'COMPLAINT' | 'OTHER';
/** Editable corrective-action fields; `severity` applies to nonconformities only. */
export interface CorrectiveActionRequest {
  kind: CapaKind; source: CapaSource; severity: 'MAJOR' | 'MINOR' | null; title: string; description: string; rootCause: string;
  correction: string; correctiveAction: string; owner: string; dueDate: string | null; controlId: number | null;
}
/** Corrective action with its workflow status and verification data. */
export interface CorrectiveActionDto extends CorrectiveActionRequest {
  id: number; refCode: string; status: string; overdue: boolean; implementedBy: string | null; verifiedBy: string | null; verifiedAt: string | null;
  effectivenessNote: string | null; auditFindingId: number | null; managementReviewId: number | null; createdAt: string; updatedAt: string;
}

// ---- AI assistance, auditor export and review mail --------------------------

/** Which documents the auditor ZIP contains: only the current approved versions, or every stored version. */
export type AuditPackageScope = 'approved' | 'all';

/** Runtime switches of the OpenRouter integration; `configured` only means an API key is present. */
export interface AiStatusDto { enabled: boolean; configured: boolean; model: string | null; allowConfidential: boolean }
/** Standard document set entry; `documentId` is null while no document with that code exists. */
export interface AiCatalogueEntryDto {
  code: string; docCode: string; title: string; docType: string; clause: string; mandatory: boolean; purpose: string;
  documentId: number | null; documentStatus: string | null;
}
/** Exactly one of `catalogueCode`, `documentId` or (`title` + `docType`) is expected by the server. */
export interface AiGenerationRequest { catalogueCode?: string; documentId?: number; title?: string; docType?: string; guidance?: string }
/** Lifecycle of an asynchronous AI job. */
export type AiJobStatus = 'QUEUED' | 'RUNNING' | 'SUCCEEDED' | 'FAILED';
/** One background generation or review job; `error` is already a generic message. */
export interface AiJobDto {
  id: number; kind: 'GENERATE' | 'GENERATE_ALL' | 'REVIEW'; status: AiJobStatus; documentId: number | null; versionId: number | null;
  catalogueCode: string | null; model: string | null; requestedBy: string | null; progressTotal: number | null; progressDone: number | null;
  resultVersionId: number | null; resultReviewId: number | null; error: string | null; createdAt: string; startedAt: string | null; finishedAt: string | null;
}
/** Severity of one review gap. */
export type GapSeverity = 'HIGH' | 'MEDIUM' | 'LOW';
/** Review verdict of a document against ISO/IEC 27001. */
export type AiVerdict = 'ADEQUATE' | 'NEEDS_IMPROVEMENT' | 'INADEQUATE';
/** One finding of an AI review; `correctiveActionId` is set once a CAPA was raised from it. */
export interface AiGapDto { severity: GapSeverity; clause: string | null; finding: string; recommendation: string; correctiveActionId: number | null }
/** Stored AI review of one document version. */
export interface AiReviewDto {
  id: number; documentId: number; versionId: number; versionLabel: string | null; model: string | null; score: number; verdict: AiVerdict;
  summary: string; strengths: string[]; gaps: AiGapDto[]; controlRefs: string[]; requestedBy: string | null; createdAt: string;
}
/** Cross-document analysis computed locally by the server; fields may arrive flat or grouped, see `normalizeAnalysis`. */
export interface AiAnalysisDto {
  catalogueTotal: number; mandatoryTotal: number; mandatoryPresent: number; mandatoryApproved: number;
  missingMandatory: Array<{ code: string; title: string; clause: string }>;
  documentsTotal: number; documentsReviewed: number; documentsNeverReviewed: Array<{ id: number; docCode: string; title: string }>;
  averageScore: number | null; verdictCounts: Partial<Record<AiVerdict, number>>;
  lowestScored: Array<{ documentId: number; docCode: string; title: string; score: number; verdict: AiVerdict; reviewId: number }>;
  gapsBySeverity: Partial<Record<GapSeverity, number>>; gapsByClause: Array<{ clause: string; count: number }>;
}

/** ISMS manager who may receive review mail. */
export interface ReviewRecipientDto { userId: number; username: string; email: string }
/** Which mail to send: the invitation while DRAFT, the minutes once FINAL. */
export type ReviewMailKind = 'INVITATION' | 'MINUTES';
/** Body for sending a review mail; omitting `recipientUserIds` means all ISMS managers. */
export interface ReviewEmailRequest { kind: ReviewMailKind; recipientUserIds?: number[]; message?: string; responseDueDate?: string }
/** Outcome of a send: counts plus the delivery flag per recipient. */
export interface ReviewEmailResult { sent: number; failed: number; recipients: Array<{ userId: number; username: string; delivered: boolean }> }
/** Participant answer to a review invitation. */
export type ReviewDecision = 'ACKNOWLEDGED' | 'CHANGES_REQUESTED';
/** Invited manager with mail delivery state and their answer, if any. */
export interface ReviewParticipantDto {
  userId: number; username: string; email: string; invitedAt: string | null; lastMailKind: ReviewMailKind | null; lastSentAt: string | null;
  delivered: boolean | null; decision: ReviewDecision | null; comment: string | null; respondedAt: string | null;
}
/** Draft review the caller was invited to. */
export interface MyInvitationDto { reviewId: number; title: string; reviewDate: string | null; responseDueDate: string | null; decision: ReviewDecision | null }

/** One interested party proposed by the AI; not stored until the user adds it. */
export interface PartySuggestion { name: string; category: PartyCategory; requirements: string | null; addressedBy: string | null; reason: string | null }
/** The AI's review of the description plus its proposals. */
export interface PartySuggestionsDto { review: string; parties: PartySuggestion[]; model: string }

// ---- Calls ----------------------------------------------------------------

export const ismsApi = {
  dashboard: () => get<DashboardDto>('/dashboard', 'Failed to load dashboard'),

  listUsers: () => get<string[]>('/users', 'Failed to load users'),

  getScope: () => get<ScopeDto>('/scope', 'Failed to load scope'),
  saveScope: (b: ScopeRequest) => put<ScopeDto>('/scope', b),
  approveScope: (decision?: string, comment?: string) => post<ScopeDto>('/scope/approve', { decision: decision || null, comment: comment || null }),
  downloadScopeDraft: () => download('/scope/document.docx', 'isms-scope-draft.docx'),
  listContextIssues: (kind?: string) => register<ContextIssueDto>('/context-issues', { kind }),
  createContextIssue: (b: ContextIssueRequest) => post<ContextIssueDto>('/context-issues', b),
  updateContextIssue: (id: number, b: ContextIssueRequest) => put<ContextIssueDto>(`/context-issues/${id}`, b),
  deleteContextIssue: (id: number) => del(`/context-issues/${id}`),
  listInterestedParties: () => register<InterestedPartyDto>('/interested-parties'),
  createInterestedParty: (b: InterestedPartyRequest) => post<InterestedPartyDto>('/interested-parties', b),
  updateInterestedParty: (id: number, b: InterestedPartyRequest) => put<InterestedPartyDto>(`/interested-parties/${id}`, b),
  deleteInterestedParty: (id: number) => del(`/interested-parties/${id}`),

  listResponsibilities: () => register<ResponsibilityDto>('/responsibilities'),
  createResponsibility: (b: ResponsibilityRequest) => post<ResponsibilityDto>('/responsibilities', b),
  updateResponsibility: (id: number, b: ResponsibilityRequest) => put<ResponsibilityDto>(`/responsibilities/${id}`, b),
  deleteResponsibility: (id: number) => del(`/responsibilities/${id}`),

  listDocuments: (f: PageParams & { status?: string; docType?: string; search?: string }) => get<Paged<DocumentDto>>(`/documents${qs(f)}`),
  getDocument: (id: number) => get<DocumentDto>(`/documents/${id}`),
  createDocument: (b: DocumentRequest) => post<DocumentDto>('/documents', b),
  updateDocument: (id: number, b: DocumentRequest) => put<DocumentDto>(`/documents/${id}`, b),
  deleteDocument: (id: number) => del(`/documents/${id}`),
  transitionDocument: (id: number, action: string) => post<DocumentDto>(`/documents/${id}/transition`, { action }),
  confirmDocumentReview: (id: number) => post<DocumentDto>(`/documents/${id}/confirm-review`),
  listDocumentVersions: (id: number) => get<DocumentVersionDto[]>(`/documents/${id}/versions`),
  uploadDocumentVersion: (id: number, file: File, versionLabel: string, changeNote: string) => {
    const form = new FormData();
    form.append('file', file);
    form.append('versionLabel', versionLabel);
    form.append('changeNote', changeNote);
    return post<DocumentVersionDto>(`/documents/${id}/versions`, form, 'Upload failed');
  },
  downloadDocumentVersion: (id: number, versionId: number, fallbackName: string) =>
    download(`/documents/${id}/versions/${versionId}/download`, fallbackName),
  exportDocuments: () => download('/documents/export', 'isms-documents.xlsx'),

  listSoa: (f: { theme?: string; status?: string; applicable?: boolean | string; search?: string }) => get<SoaControlDto[]>(`/soa${qs(f)}`),
  getSoaControl: (id: number) => get<SoaControlDetailDto>(`/soa/${id}`),
  updateSoaControl: (id: number, b: SoaUpdateRequest) => put<SoaControlDto>(`/soa/${id}`, b),
  exportSoa: () => download('/soa/export', 'isms-statement-of-applicability.xlsx'),

  listRisks: (f: PageParams & { search?: string }) => get<Paged<RiskPickerDto>>(`/risks${qs(f)}`),
  listRiskTreatments: (f: PageParams & { status?: string }) => get<Paged<RiskTreatmentDto>>(`/risk-treatments${qs(f)}`),
  createRiskTreatment: (b: RiskTreatmentRequest) => post<RiskTreatmentDto>('/risk-treatments', b),
  updateRiskTreatment: (id: number, b: RiskTreatmentRequest) => put<RiskTreatmentDto>(`/risk-treatments/${id}`, b),
  deleteRiskTreatment: (id: number) => del(`/risk-treatments/${id}`),
  acceptRiskTreatment: (id: number) => post<RiskTreatmentDto>(`/risk-treatments/${id}/accept`),

  listObjectives: (f: PageParams = {}) => get<Paged<ObjectiveDto>>(`/objectives${qs(f)}`),
  createObjective: (b: ObjectiveRequest) => post<ObjectiveDto>('/objectives', b),
  updateObjective: (id: number, b: ObjectiveRequest) => put<ObjectiveDto>(`/objectives/${id}`, b),
  deleteObjective: (id: number) => del(`/objectives/${id}`),

  listAwareness: (f: PageParams = {}) => get<Paged<AwarenessDto>>(`/awareness${qs(f)}`),
  createAwareness: (b: AwarenessRequest) => post<AwarenessDto>('/awareness', b),
  updateAwareness: (id: number, b: AwarenessRequest) => put<AwarenessDto>(`/awareness/${id}`, b),
  deleteAwareness: (id: number) => del(`/awareness/${id}`),

  listAudits: (f: PageParams & { status?: string }) => get<Paged<AuditDto>>(`/audits${qs(f)}`),
  getAudit: (id: number) => get<AuditDto>(`/audits/${id}`),
  createAudit: (b: AuditRequest) => post<AuditDto>('/audits', b),
  updateAudit: (id: number, b: AuditRequest) => put<AuditDto>(`/audits/${id}`, b),
  deleteAudit: (id: number) => del(`/audits/${id}`),
  transitionAudit: (id: number, action: string, conclusion?: string) => post<AuditDto>(`/audits/${id}/transition`, { action, conclusion }),
  listFindings: (auditId: number) => get<FindingDto[]>(`/audits/${auditId}/findings`),
  createFinding: (auditId: number, b: FindingRequest) => post<FindingDto>(`/audits/${auditId}/findings`, b),
  updateFinding: (auditId: number, id: number, b: FindingRequest) => put<FindingDto>(`/audits/${auditId}/findings/${id}`, b),
  deleteFinding: (auditId: number, id: number) => del(`/audits/${auditId}/findings/${id}`),
  raiseAction: (auditId: number, id: number) => post<CorrectiveActionDto>(`/audits/${auditId}/findings/${id}/raise-action`),
  exportFindings: () => download('/audits/findings/export', 'isms-audit-findings.xlsx'),

  listManagementReviews: (f: PageParams = {}) => get<Paged<ManagementReviewDto>>(`/management-reviews${qs(f)}`),
  getManagementReview: (id: number) => get<ManagementReviewDto>(`/management-reviews/${id}`),
  createManagementReview: (b: ManagementReviewRequest) => post<ManagementReviewDto>('/management-reviews', b),
  updateManagementReview: (id: number, b: ManagementReviewRequest) => put<ManagementReviewDto>(`/management-reviews/${id}`, b),
  deleteManagementReview: (id: number) => del(`/management-reviews/${id}`),
  refreshReviewInputs: (id: number) => post<ManagementReviewDto>(`/management-reviews/${id}/refresh-inputs`),
  finalizeReview: (id: number) => post<ManagementReviewDto>(`/management-reviews/${id}/finalize`),
  addReviewAction: (id: number, b: ReviewActionRequest) => post<CorrectiveActionDto>(`/management-reviews/${id}/actions`, b),

  listCorrectiveActions: (f: PageParams & { status?: string; kind?: string; search?: string }) => get<Paged<CorrectiveActionDto>>(`/corrective-actions${qs(f)}`),
  getCorrectiveAction: (id: number) => get<CorrectiveActionDto>(`/corrective-actions/${id}`),
  createCorrectiveAction: (b: CorrectiveActionRequest) => post<CorrectiveActionDto>('/corrective-actions', b),
  updateCorrectiveAction: (id: number, b: CorrectiveActionRequest) => put<CorrectiveActionDto>(`/corrective-actions/${id}`, b),
  deleteCorrectiveAction: (id: number) => del(`/corrective-actions/${id}`),
  transitionCorrectiveAction: (id: number, to: string, note?: string) => post<CorrectiveActionDto>(`/corrective-actions/${id}/transition`, { to, note }),
  exportCorrectiveActions: () => download('/corrective-actions/export', 'isms-corrective-actions.xlsx'),

  auditPackage: (documents: AuditPackageScope) => download(`/audit-package${qs({ documents })}`, 'isms_audit_package.zip'),

  aiStatus: () => get<AiStatusDto>('/ai/status', 'Failed to load AI status'),
  aiCatalogue: () => get<AiCatalogueEntryDto[]>('/ai/catalogue', 'Failed to load the document catalogue'),
  aiGenerate: (b: AiGenerationRequest) => post<AiJobDto>('/ai/generations', b, 'Could not start the generation'),
  aiGenerateAll: (guidance?: string) => post<AiJobDto>('/ai/generations/all', { guidance }, 'Could not start the generation'),
  aiReviewVersion: (documentId: number, versionId: number, focus?: string) =>
    post<AiJobDto>(`/documents/${documentId}/versions/${versionId}/ai-review`, { focus }, 'Could not start the review'),
  aiJobs: (f: PageParams = {}) => get<Paged<AiJobDto> | AiJobDto[]>(`/ai/jobs${qs(f)}`, 'Failed to load AI jobs'),
  // Paged on the server; the newest 50 reviews of one document are plenty for the panel.
  aiDocumentReviews: (documentId: number) =>
    get<Partial<Paged<AiReviewDto>>>(`/documents/${documentId}/ai-reviews?size=50`, 'Failed to load AI reviews').then((p) => p.items ?? []),
  aiRaiseGapAction: (reviewId: number, index: number) =>
    post<CorrectiveActionDto>(`/ai/reviews/${reviewId}/gaps/${index}/corrective-action`, undefined, 'Could not raise the corrective action'),
  aiSuggestParties: (description: string) =>
    post<PartySuggestionsDto>('/ai/interested-parties/suggestions', { description }, 'Could not get suggestions'),
  aiAnalysis: () => get<unknown>('/ai/analysis', 'Failed to load the analysis'),

  listReviewRecipients: () => get<ReviewRecipientDto[]>('/management-reviews/recipients', 'Failed to load recipients'),
  sendReviewEmail: (id: number, b: ReviewEmailRequest) => post<ReviewEmailResult>(`/management-reviews/${id}/email`, b, 'Sending failed'),
  listReviewParticipants: (id: number) => get<ReviewParticipantDto[]>(`/management-reviews/${id}/participants`, 'Failed to load participants'),
  respondToReview: (id: number, decision: ReviewDecision, comment?: string) =>
    post<unknown>(`/management-reviews/${id}/response`, { decision, comment }, 'Could not save your response'),
  myReviewInvitations: () => get<MyInvitationDto[]>('/management-reviews/my-invitations', 'Failed to load invitations'),
};

/** Requirement picker for the SoA; served under /api/isms so ISMS_MANAGER needs no REQ role. */
export async function listRequirementOptions(search = ''): Promise<LinkLabel[]> {
  const page = await get<Paged<LinkLabel>>(`/requirements${qs({ search, size: 200 })}`, 'Failed to load requirements');
  return page.items;
}
