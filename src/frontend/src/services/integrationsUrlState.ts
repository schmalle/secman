/** URL state of /integrations: which tab is open and which filters apply, so links can be shared. */
export const INTEGRATION_TABS = [
  ['health', 'Scan health'], ['findings', 'Findings'], ['targets', 'Targets'],
  ['history', 'Scan history'], ['privacy', 'Personal data'], ['settings', 'Scanner settings'],
] as const;
export type IntegrationTab = (typeof INTEGRATION_TABS)[number][0];
export const SCAN_MODES = ['pqc', 'security', 'security-extended', 'visual'] as const;

const READERS = ['ADMIN', 'VULN', 'SECCHAMPION'];

/** Hiding a tab is convenience only; the server enforces the same roles. */
export function visibleTabs(roles: string[]) {
  const reader = roles.some(role => READERS.includes(role));
  return INTEGRATION_TABS.filter(([key]) => {
    if (key === 'health' || key === 'privacy') return reader;
    return key !== 'settings' || roles.includes('ADMIN');
  });
}

export function activeTab(search: string, roles: string[]): IntegrationTab {
  const tabs = visibleTabs(roles);
  const wanted = new URLSearchParams(search).get('tab');
  return (tabs.find(([key]) => key === wanted) ?? tabs[0])[0];
}

export type ParamPatch = Record<string, string | number | boolean | null | undefined>;

/** Applies [patch]; empty values remove a key and any other change than paging starts at page one. */
export function patchParams(search: string, patch: ParamPatch): string {
  const params = new URLSearchParams(search);
  const selectionOnly = Object.keys(patch).every(key => ['tab', 'runId', 'findingId'].includes(key));
  if (!('page' in patch) && !selectionOnly) params.delete('page');
  for (const [key, value] of Object.entries(patch)) {
    if (value === undefined || value === null || value === '' || value === false) params.delete(key);
    else params.set(key, String(value));
  }
  return params.toString();
}

/** A new tab keeps only the scanner, asset and subject scope; other filters mean something else there. */
export function tabParams(search: string, tab: IntegrationTab): string {
  const current = new URLSearchParams(search);
  const next = new URLSearchParams({ tab });
  for (const key of ['scannerId', 'assetId', 'subjectId']) {
    const value = current.get(key);
    if (value) next.set(key, value);
  }
  return next.toString();
}

export function idParam(params: URLSearchParams, key: string): number | undefined {
  const value = params.get(key);
  if (!value || !/^[1-9]\d*$/.test(value)) return undefined;
  return Number.isSafeInteger(Number(value)) ? Number(value) : undefined;
}

export function pageParam(params: URLSearchParams): number {
  return idParam(params, 'page') ?? 0;
}

export function choiceParam<T extends string>(params: URLSearchParams, key: string, allowed: readonly T[]): T | undefined {
  return allowed.find(value => value === params.get(key));
}
