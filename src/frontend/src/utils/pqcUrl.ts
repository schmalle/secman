export const PQC_TABS = [['assets', 'Assets'], ['endpoints', 'Endpoints'], ['trend', 'Trend']] as const;
export type PqcTabKey = (typeof PQC_TABS)[number][0];

/** What the page keeps in its query string. */
export interface PqcLocation {
  tab: PqcTabKey;
  assetId: number | null;
}

/** Unknown tabs fall back to Assets; anything but a positive integer is no asset filter. */
export function parsePqcLocation(search: string): PqcLocation {
  const params = new URLSearchParams(search);
  const tab = PQC_TABS.find(([key]) => key === params.get('tab'))?.[0] ?? 'assets';
  const raw = params.get('assetId') ?? '';
  const id = /^\d+$/.test(raw) ? Number(raw) : 0;
  return { tab, assetId: Number.isSafeInteger(id) && id > 0 ? id : null };
}

/** The new query string; parameters the page does not own are kept. */
export function buildPqcSearch(current: string, location: PqcLocation): string {
  const params = new URLSearchParams(current);
  params.set('tab', location.tab);
  if (location.assetId === null) params.delete('assetId');
  else params.set('assetId', String(location.assetId));
  return `?${params}`;
}

/** The tab an arrow key moves to, wrapping at both ends; null for any other key. */
export function adjacentPqcTab(active: PqcTabKey, key: string): PqcTabKey | null {
  const step = key === 'ArrowRight' ? 1 : key === 'ArrowLeft' ? -1 : 0;
  if (!step) return null;
  const index = PQC_TABS.findIndex(([tab]) => tab === active);
  return PQC_TABS[(index + step + PQC_TABS.length) % PQC_TABS.length][0];
}
