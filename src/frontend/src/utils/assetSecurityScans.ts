/** Pure logic of the "Security scans" panel on the asset page. */
import { patchParams, type IntegrationTab } from '../services/integrationsUrlState';
import { buildPqcSearch } from './pqcUrl';
import type { PqcVerdict } from './pqcReadiness';

export const FINDING_SEVERITIES = ['CRITICAL', 'HIGH', 'MEDIUM', 'LOW', 'INFO'] as const;

/** Mirrors the server roles for PQC, exposure, component and personal-data reads; the server enforces them. */
export function canReadScanDetail(roles: string[]): boolean {
  return roles.some(role => ['ADMIN', 'VULN', 'SECCHAMPION'].includes(role));
}

// Worst first. The grouping matches the server's per-asset query, where the worst endpoint wins.
const VERDICT_BY_STATUS: [PqcVerdict, string[]][] = [
  ['NOT_READY', ['NO_TLS13', 'CLASSICAL_ONLY']],
  ['PARTIAL', ['PQ_SUPPORTED']],
  ['UNKNOWN', ['INCONCLUSIVE']],
  ['READY', ['PQ_PREFERRED']],
];

/**
 * Verdict over one page of an asset's endpoints. Null without endpoints, and when unread
 * endpoints could still make the verdict worse.
 */
export function assetPqcVerdict(statuses: string[], total: number): PqcVerdict | null {
  const verdict = VERDICT_BY_STATUS.find(([, members]) => statuses.some(status => members.includes(status)))?.[0] ?? null;
  return statuses.length < total && verdict !== 'NOT_READY' ? null : verdict;
}

/** History and findings include assets outside the current inventory, as the panel does. */
export function integrationsLink(tab: IntegrationTab, assetId: number): string {
  return `/integrations?${patchParams('', { tab, assetId, historical: tab === 'findings' })}`;
}

export function pqcEndpointsLink(assetId: number): string {
  return `/vulnerabilities/pqc${buildPqcSearch('', { tab: 'endpoints', assetId })}`;
}
