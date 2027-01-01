import { PQC_VERDICTS, type PqcVerdict } from './pqcReadiness';

export const PQC_TREND_WEEKS = [12, 26, 52] as const;
export type PqcTrendWeeks = (typeof PQC_TREND_WEEKS)[number];

/** One week as returned by GET /api/pqc/trend; weeks arrive oldest first. */
export interface PqcTrendPoint {
  weekEnd: string;
  assetsByVerdict?: Record<string, number>;
}

/** One week with a count for every verdict. */
export interface PqcTrendRow {
  weekEnd: string;
  counts: Record<PqcVerdict, number>;
  total: number;
}

export function toTrendRows(points: PqcTrendPoint[] | undefined): PqcTrendRow[] {
  return (points ?? []).map(({ weekEnd, assetsByVerdict }) => {
    const counts = Object.fromEntries(
      PQC_VERDICTS.map((key) => [key, assetsByVerdict?.[key] ?? 0]),
    ) as Record<PqcVerdict, number>;
    return { weekEnd, counts, total: PQC_VERDICTS.reduce((sum, key) => sum + counts[key], 0) };
  });
}

export function hasTrendData(rows: PqcTrendRow[]): boolean {
  return rows.some((row) => row.total > 0);
}

export function buildPqcTrendQuery(weeks: PqcTrendWeeks, assetId: number | null): string {
  const params = new URLSearchParams({ weeks: String(weeks) });
  if (assetId !== null) params.set('assetId', String(assetId));
  return params.toString();
}
