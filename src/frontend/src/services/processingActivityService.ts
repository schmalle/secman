import { authenticatedDelete, authenticatedGet, authenticatedPost, authenticatedPut } from '../utils/auth';
import { downloadFile, parse, qs, type LinkLabel, type PageParams, type Paged } from './ismsService';

const BASE = '/api/processing-activities';

export type ProcessingStatus = 'DRAFT' | 'ACTIVE' | 'RETIRED';

/** Fields shared by the request body and the response. */
export interface ProcessingFields {
  name: string;
  department: string | null;
  contact: string | null;
  jointController: string | null;
  purpose: string | null;
  legalBasis: string | null;
  dataSubjects: string | null;
  dataCategories: string | null;
  recipients: string | null;
  thirdCountryTransfer: boolean;
  thirdCountries: string | null;
  transferSafeguards: string | null;
  retention: string | null;
  securityMeasures: string | null;
  status: ProcessingStatus;
  nextReviewOn: string | null;
}
export interface ProcessingActivityRequest extends ProcessingFields { applicationIds: number[] }
export interface ProcessingActivityDto extends ProcessingFields {
  id: number;
  reviewOverdue: boolean;
  applications: LinkLabel[];
  updatedAt: string | null;
}
export interface ProcessingHistoryDto { id: number; changedAt: string; changedBy: string; field: string; oldValue: string | null; newValue: string | null }
export interface ProcessingSettings { controller: string | null; representative: string | null; dataProtectionOfficer: string | null }

export const processingApi = {
  list: (f: PageParams & { status?: ProcessingStatus | ''; search?: string }) =>
    authenticatedGet(`${BASE}${qs(f)}`).then((r) => parse<Paged<ProcessingActivityDto>>(r, 'Could not load the records')),
  create: (b: ProcessingActivityRequest) => authenticatedPost(BASE, b).then((r) => parse<ProcessingActivityDto>(r, 'Save failed')),
  update: (id: number, b: ProcessingActivityRequest) => authenticatedPut(`${BASE}/${id}`, b).then((r) => parse<ProcessingActivityDto>(r, 'Save failed')),
  remove: (id: number) => authenticatedDelete(`${BASE}/${id}`).then((r) => parse<void>(r, 'Delete failed')),
  history: (id: number, f: PageParams) =>
    authenticatedGet(`${BASE}/${id}/history${qs(f)}`).then((r) => parse<Paged<ProcessingHistoryDto>>(r, 'Could not load the history')),
  settings: () => authenticatedGet(`${BASE}/settings`).then((r) => parse<ProcessingSettings>(r, 'Could not load the settings')),
  saveSettings: (b: ProcessingSettings) => authenticatedPut(`${BASE}/settings`, b).then((r) => parse<ProcessingSettings>(r, 'Save failed')),
  exportExcel: () => downloadFile(`${BASE}/export`, 'processing_activities.xlsx'),
};
