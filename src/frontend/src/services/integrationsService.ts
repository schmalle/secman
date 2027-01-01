import { authenticatedGet, authenticatedPost, authenticatedPut } from '../utils/auth';
import { findingQuery, type FindingFilters } from './integrationPresentation';

const ROOT = '/api/integrations/v1';
export interface IntegrationPage<T> {
  content: T[];
  totalElements: number;
  totalPages: number;
  number: number;
  size: number;
}
export interface Scanner {
  id: number;
  name: string;
  source: string;
  serviceUserId: number;
  staleAfterHours: number;
  enabled: boolean;
}
export interface IntegrationSummary {
  scanners: number;
  totalSubjects: number;
  healthySubjects: number;
  failedSubjects: number;
  unscannedSubjects: number;
  staleSubjects: number;
  openFindings: number;
}
export interface IntegrationSubject {
  id: number;
  scannerId: number;
  assetId: number;
  githubRepositoryId: number | null;
  name: string;
  uri: string | null;
  owner: string | null;
  lastStatus: string | null;
  lastScanAt: string | null;
  lastSuccessfulScanAt: string | null;
  stale: boolean;
  openFindings: number;
}
export interface IntegrationRun {
  id: number;
  scannerId: number;
  subjectId: number;
  scannerName: string;
  subjectName: string;
  status: string;
  completeCoverage: boolean;
  startedAt: string;
  completedAt: string;
  accepted: number;
  resolved: number;
  metadataJson: string;
  errorCount?: number;
}
export interface IntegrationFinding {
  id: number;
  scannerId: number;
  scannerName: string;
  source: string;
  subjectId: number;
  subjectName: string;
  assetId: number;
  githubRepositoryId: number | null;
  owner: string | null;
  externalId: string;
  severity: string;
  state: string;
  title: string;
  description: string | null;
  recommendation: string | null;
  evidence: string | null;
  filePath: string | null;
  lineRange: string | null;
  url: string | null;
  confidence: number | null;
  engine: string | null;
  model: string | null;
  commitSha: string | null;
  issueUrl: string | null;
  fixPrUrl: string | null;
  firstSeenAt: string;
  lastSeenAt: string;
  resolvedAt: string | null;
  vulnerabilityId: number | null;
  excepted: boolean;
  attachments: { id: number; fileName: string; contentType: string }[];
  ruleId?: string | null;
  cwe?: string | null;
  owasp?: string | null;
  validation?: string | null;
  suppressed?: boolean;
  detectedBy?: string[];
}
export interface WebExposureSummary {
  configuredAssets: number;
  scannedAssets: number;
  reachableAssets: number;
  unreachableAssets: number;
  unknownAssets: number;
  activeComponents: number;
  javascriptLibraries: number;
  cssLibraries: number;
  webServers: number;
  lastObservedAt: string | null;
}
export interface WebExposure {
  id: number;
  subjectId: number;
  assetId: number;
  assetName: string;
  owner: string;
  configuredUrl: string;
  effectiveUrl: string | null;
  reachability: 'REACHABLE' | 'UNREACHABLE' | 'UNKNOWN';
  httpStatus: number | null;
  redirectCount: number;
  vantagePoint: string;
  observedAt: string;
}
export interface WebComponent {
  id: number;
  subjectId: number;
  assetId: number;
  assetName: string;
  owner: string;
  componentKey: string;
  category: 'JAVASCRIPT_LIBRARY' | 'CSS_LIBRARY' | 'WEB_SERVER';
  name: string;
  version: string | null;
  confidence: number;
  evidenceType: string;
  evidence: string;
  sourceUrl: string | null;
  state: 'OPEN' | 'RESOLVED';
  firstSeenAt: string;
  lastSeenAt: string;
  resolvedAt: string | null;
}

async function read<T>(path: string): Promise<T> {
  const response = await authenticatedGet(ROOT + path);
  if (!response.ok) throw new Error(`Could not load integration results (${response.status}).`);
  return response.json();
}

export function normalizeIntegrationPage<T>(page: Omit<IntegrationPage<T>, 'content'> & { content?: T[] }): IntegrationPage<T> {
  return { ...page, content: page.content ?? [] };
}

async function readPage<T>(path: string): Promise<IntegrationPage<T>> {
  return normalizeIntegrationPage(await read<Omit<IntegrationPage<T>, 'content'> & { content?: T[] }>(path));
}

export const getIntegrationSummary = () => read<IntegrationSummary>('/summary');
export const getScanners = () => read<Scanner[]>('/scanners');
export const getIntegrationSubjects = (scannerId: number, page = 0) =>
  readPage<IntegrationSubject>(`/scanners/${scannerId}/subjects?page=${page}&size=25`);
export interface RunFilters {
  scannerId?: number;
  subjectId?: number;
  assetId?: number;
  status?: string;
  /** ISO instant; applies to completion time. */
  since?: string;
  size?: number;
}
export const getIntegrationRuns = (filters: RunFilters = {}, page = 0) =>
  readPage<IntegrationRun>(`/runs?${findingQuery({ ...filters }, page)}`);
export const getIntegrationFindings = (filters: FindingFilters, page = 0) =>
  readPage<IntegrationFinding>(`/findings?${findingQuery(filters, page)}`);
export const getIntegrationFinding = (id: number) => read<IntegrationFinding>(`/findings/${id}`);
export const getWebExposureSummary = () => read<WebExposureSummary>('/web-exposure/summary');
export const getWebExposures = (page = 0, filters: { reachability?: string; assetId?: number } = {}) =>
  readPage<WebExposure>(`/web-exposures?${findingQuery({ ...filters }, page)}`);
export const getWebComponents = (
  page = 0,
  filters: { category?: string; state?: string; search?: string; assetId?: number; includeHistorical?: boolean } = {},
) => readPage<WebComponent>(`/web-components?${findingQuery({ ...filters }, page)}`);

export interface ScanTarget {
  assetId: number;
  assetName: string;
  url: string;
  cloudAccountId?: string | null;
  state: string;
  lastScanAt?: string | null;
  lastSuccessfulScanAt?: string | null;
  dueAt?: string | null;
  lastStatus?: string | null;
  lastError?: string | null;
  kind?: 'WEB' | 'AWS_IP';
}
export interface ScanTargetPage {
  content: ScanTarget[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
  /** Covers the caller's whole scope, independent of the state filter. */
  counts: Record<string, number>;
}
export const getScanTargets = async (mode = 'pqc', state?: string, page = 0, awsIps?: string): Promise<ScanTargetPage> => {
  const value = await read<ScanTargetPage>(`/scan-targets?${scanTargetQuery(mode, state, page, awsIps)}`);
  return { ...value, content: value.content ?? [], counts: value.counts ?? {} };
};
export function scanTargetQuery(mode: string, state?: string, page = 0, awsIps?: string): string {
  const params = new URLSearchParams({ mode, page: String(page), size: '25' });
  if (state) params.set('state', state);
  if (awsIps) params.set('awsIps', awsIps);
  return params.toString();
}

export interface PrivacySummary {
  subjectId: number;
  assetId: number;
  assetName: string;
  owner: string;
  scannerId: number;
  runId: number;
  potentialProcessing: boolean;
  traces: number;
  tableCount: number;
  categories?: Record<string, number>;
  specialCategories: boolean;
  lifecycleEvidence: boolean;
  dataInRepository: boolean;
  revision?: string | null;
  observedAt: string;
}
export const getPrivacySummaries = (
  filters: { category?: string; potential?: boolean; assetId?: number } = {},
  page = 0,
) => readPage<PrivacySummary>(`/privacy-summaries?${findingQuery({ ...filters }, page)}`);

export interface RunDiagnostics {
  errors?: string[];
  engines?: { engine: string; status: string; files?: number }[];
  coverage?: Record<string, number>;
  browser?: { status: string; redirectHost?: string; hops?: string[] };
  truncatedFindings?: number;
  truncatedComponents?: number;
}
export interface RunPqc {
  endpoint: string;
  status: string;
  ip?: string | null;
  tls13?: boolean | null;
  pqGroup?: string | null;
  preferredGroup?: string | null;
  draftKyber?: boolean | null;
  reason?: string | null;
  certificateKey?: string | null;
  certificateSignature?: string | null;
  certificateQuantumVulnerable?: boolean | null;
}
export interface RunInventory {
  completeCoverage?: boolean;
  exposure?: {
    configuredUrl: string; effectiveUrl?: string | null; reachability: string;
    httpStatus?: number | null; redirectCount?: number; vantagePoint: string;
  } | null;
  components?: { componentKey: string; category: string; name: string; version?: string | null; confidence: number }[];
}
export interface IntegrationRunDetail {
  run: IntegrationRun;
  findings: Pick<IntegrationFinding, 'externalId' | 'severity' | 'title' | 'description' | 'recommendation' | 'evidence' | 'filePath' | 'lineRange' | 'url' | 'confidence' | 'engine' | 'model' | 'commitSha' | 'issueUrl' | 'fixPrUrl' | 'ruleId' | 'cwe' | 'owasp' | 'validation' | 'suppressed' | 'detectedBy'>[];
  attachments: { id: number; findingId: number; fileName: string; contentType: string }[];
  inventory?: RunInventory | null;
  pqc?: RunPqc | null;
  diagnostics?: RunDiagnostics | null;
  /** Null for users without ADMIN, VULN or SECCHAMPION, and on runs that are not the latest report. */
  personalData?: Pick<PrivacySummary, 'potentialProcessing' | 'traces' | 'tableCount' | 'categories' | 'specialCategories' | 'lifecycleEvidence' | 'dataInRepository' | 'revision'> | null;
  screenshots?: { id: number; fileName: string; contentType: string }[];
}
export function normalizeIntegrationRunDetail(value: IntegrationRunDetail): IntegrationRunDetail {
  return { ...value, findings: value.findings ?? [], attachments: value.attachments ?? [], screenshots: value.screenshots ?? [] };
}
export const getIntegrationRun = async (id: number) =>
  normalizeIntegrationRunDetail(await read<IntegrationRunDetail>(`/runs/${id}`));

export async function getRunScreenshot(runId: number, screenshotId: number): Promise<Blob> {
  const response = await authenticatedGet(`${ROOT}/runs/${runId}/screenshots/${screenshotId}`);
  if (!response.ok) throw new Error(`Could not load the screenshot (${response.status}).`);
  return response.blob();
}

export async function saveScanner(scanner: Omit<Scanner, 'id'>, id?: number): Promise<Scanner> {
  const response = id
    ? await authenticatedPut(`${ROOT}/scanners/${id}`, scanner)
    : await authenticatedPost(`${ROOT}/scanners`, scanner);
  if (!response.ok) throw new Error(`Could not save scanner (${response.status}). Check its service user and settings.`);
  return response.json();
}

export async function bindIntegrationSubject(scannerId: number, subject: { assetId?: number; githubRepositoryId?: number }): Promise<void> {
  const response = await authenticatedPost(`${ROOT}/scanners/${scannerId}/subjects`, subject);
  if (!response.ok) throw new Error(`Could not register target (${response.status}). Check its inventory entry.`);
}

export async function downloadIntegrationAttachment(findingId: number, attachmentId: number, fileName: string): Promise<void> {
  const response = await authenticatedGet(`${ROOT}/findings/${findingId}/attachments/${attachmentId}`);
  if (!response.ok) throw new Error(`Could not download evidence (${response.status}).`);
  const url = URL.createObjectURL(await response.blob());
  const link = document.createElement('a');
  link.href = url;
  link.download = fileName;
  document.body.appendChild(link);
  link.click();
  link.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}
