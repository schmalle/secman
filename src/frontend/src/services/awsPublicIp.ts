/** Types and pure logic for the AWS public IP register (`/api/aws-public-ips`). */

export const AWS_IP_PAGE_SIZE = 50;
export const AWS_IP_MAX_FILE_BYTES = 5 * 1024 * 1024;
export const AWS_IP_STATES = [['ACTIVE', 'Active'], ['RETIRED', 'Retired'], ['ALL', 'All']] as const;
export type AwsIpState = (typeof AWS_IP_STATES)[number][0];

export interface AwsPublicIpRow {
  id: number;
  assetId: number;
  ip: string;
  accountId: string;
  label: string | null;
  scannable: boolean;
  owner: string | null;
  sourceObservedAt: string | null;
  firstImportedAt: string | null;
  lastImportedAt: string | null;
  retiredAt: string | null;
  scanState: string | null;
  lastScanAt: string | null;
  pqcVerdict: string | null;
  serverAssetId: number | null;
  serverName: string | null;
  /** The asset page exists only for assets observed in the last 24 hours. */
  assetCurrent: boolean;
  serverCurrent: boolean;
}

export interface AwsIpCounts {
  active: number;
  scannable: number;
  notScannable: number;
  retired: number;
}

export interface AwsPublicIpPage {
  content: AwsPublicIpRow[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
  counts: AwsIpCounts;
}

export interface AwsIpChange {
  action: 'CREATE' | 'UPDATE' | 'REACTIVATE' | 'MOVE' | 'RETIRE' | 'CONFLICT';
  ip: string;
  accountId: string;
  previousAccountId: string | null;
  owner: string | null;
  label: string | null;
  scannable: boolean;
}

export interface AwsIpIssue {
  level: 'ERROR' | 'WARNING';
  line: number | null;
  field: string | null;
  message: string;
  value: string | null;
}

export interface AwsIpImportResult {
  dryRun: boolean;
  applied: boolean;
  blocked: boolean;
  blockReason: string | null;
  rows: number;
  accounts: number;
  addresses: number;
  counts: Record<string, number>;
  changes: AwsIpChange[];
  changesTotal: number;
  issues: AwsIpIssue[];
  issuesTotal: number;
}

/** Result tiles in display order. */
export const AWS_IP_IMPORT_TILES: ReadonlyArray<readonly [string, string]> = [
  ['created', 'New'], ['updated', 'Updated'], ['unchanged', 'Unchanged'], ['reactivated', 'Reactivated'],
  ['moved', 'Moved'], ['retired', 'Retired'], ['conflicts', 'Conflicts'], ['rejected', 'Rejected'],
  ['skippedOlder', 'Skipped as older'], ['notScannable', 'Not scanned (NAT)'], ['warnings', 'Warnings'],
];

/** A reason the file cannot be sent, or null. The server checks the content. */
export function awsIpFileProblem(file: { name: string; size: number }): string | null {
  if (!file.name.toLowerCase().endsWith('.csv')) return 'Choose a .csv file.';
  if (file.size === 0) return 'The file is empty.';
  if (file.size > AWS_IP_MAX_FILE_BYTES) return 'The file is too large. The limit is 5 MB.';
  return null;
}

/** Text for a failed import call; the server's own message is shown for a bad file only. */
export function awsIpImportError(status: number, serverMessage?: string): string {
  if (status === 400) return serverMessage || 'The file could not be read. Check the columns and the encoding (UTF-8).';
  if (status === 403) return 'You need the ADMIN role to import.';
  if (status === 409) return 'The import could not run because another change got in the way. Preview again.';
  if (status === 413) return 'The file is too large. The limit is 5 MB.';
  return 'Could not import the file. Please try again.';
}

export function awsIpImportPath(dryRun: boolean, allowMassRetire: boolean): string {
  return `/api/aws-public-ips/import?dryRun=${dryRun}&allowMassRetire=${allowMassRetire}`;
}

/** The filters and page the register keeps in its query string. */
export interface AwsIpLocation {
  page: number;
  state: AwsIpState;
  accountId: string;
  scannable: '' | 'true' | 'false';
  search: string;
}

/** Anything unknown or malformed falls back to the default of that filter. */
export function parseAwsIpLocation(query: string): AwsIpLocation {
  const params = new URLSearchParams(query);
  const page = params.get('page') ?? '';
  const account = params.get('accountId') ?? '';
  const scannable = params.get('scannable');
  return {
    page: /^\d{1,6}$/.test(page) ? Number(page) : 0,
    state: AWS_IP_STATES.find(([key]) => key === params.get('state'))?.[0] ?? 'ACTIVE',
    accountId: isAwsAccountId(account) ? account : '',
    scannable: scannable === 'true' || scannable === 'false' ? scannable : '',
    search: (params.get('search') ?? '').slice(0, 200),
  };
}

export function isAwsAccountId(value: string): boolean {
  return /^\d{12}$/.test(value);
}

function filterParams(location: AwsIpLocation): URLSearchParams {
  const params = new URLSearchParams();
  if (location.state !== 'ACTIVE') params.set('state', location.state);
  if (location.accountId) params.set('accountId', location.accountId);
  if (location.scannable) params.set('scannable', location.scannable);
  if (location.search) params.set('search', location.search);
  return params;
}

/** The page's query string; defaults are left out. */
export function buildAwsIpSearch(location: AwsIpLocation): string {
  const params = filterParams(location);
  if (location.page > 0) params.set('page', String(location.page));
  const query = params.toString();
  return query ? `?${query}` : '';
}

export function awsIpListPath(location: AwsIpLocation): string {
  const params = filterParams(location);
  params.set('page', String(location.page));
  params.set('size', String(AWS_IP_PAGE_SIZE));
  return `/api/aws-public-ips?${params}`;
}

export function awsIpExportPath(location: AwsIpLocation): string {
  const query = filterParams(location).toString();
  return `/api/aws-public-ips/export${query ? `?${query}` : ''}`;
}

export function hasAwsIpFilters(location: AwsIpLocation): boolean {
  return filterParams(location).size > 0;
}
