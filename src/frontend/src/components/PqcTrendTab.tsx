import React, { useEffect, useState } from 'react';

import { getPqcTrend } from '../services/pqcService';
import { formatServerDate } from '../utils/dateUtils';
import { PQC_VERDICT, PQC_VERDICTS } from '../utils/pqcReadiness';
import { PQC_TREND_WEEKS, hasTrendData, type PqcTrendRow, type PqcTrendWeeks } from '../utils/pqcTrend';
import PqcTrendChart from './PqcTrendChart';
import { describeError, type PqcLoadError } from './pqcErrors';

/** The chart's numbers, for screen readers and exact reading. */
function TrendTable({ rows }: { rows: PqcTrendRow[] }) {
  return (
    <details className="mt-3">
      <summary>Show the numbers as a table</summary>
      <div className="table-responsive">
        <table className="table table-sm table-striped mt-2">
          <caption className="visually-hidden">Assets by verdict per week</caption>
          <thead>
            <tr>
              <th scope="col">Week ending</th>
              {PQC_VERDICTS.map((key) => <th scope="col" className="text-end" key={key}>{PQC_VERDICT[key].label}</th>)}
              <th scope="col" className="text-end">Total</th>
            </tr>
          </thead>
          <tbody>
            {rows.map((row) => (
              <tr key={row.weekEnd}>
                <th scope="row">{formatServerDate(row.weekEnd)}</th>
                {PQC_VERDICTS.map((key) => <td className="text-end" key={key}>{row.counts[key]}</td>)}
                <td className="text-end">{row.total}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </details>
  );
}

/** Assets by verdict per week, for all assets in scope or for one. */
export default function PqcTrendTab({ weeks, onWeeks, assetId, refresh }: {
  weeks: PqcTrendWeeks;
  onWeeks: (weeks: PqcTrendWeeks) => void;
  assetId: number | null;
  refresh: number;
}) {
  const [rows, setRows] = useState<PqcTrendRow[] | null>(null);
  const [error, setError] = useState<PqcLoadError | null>(null);

  useEffect(() => {
    let active = true;
    setRows(null);
    setError(null);
    getPqcTrend(weeks, assetId)
      .then((value) => { if (active) setRows(value); })
      .catch((reason) => { if (active) setError(describeError(reason)); });
    return () => { active = false; };
  }, [weeks, assetId, refresh]);

  if (error?.forbidden) return <div className="alert alert-danger" role="alert">{error.message}</div>;
  return (
    <>
      <p className="small text-secondary">
        A verdict only covers scanned servers, and a server not checked for 30 days drops out of the count.
      </p>
      <div className="btn-group btn-group-sm mb-3" role="group" aria-label="Time range">
        {PQC_TREND_WEEKS.map((value) => (
          <button
            type="button"
            key={value}
            className={`btn ${weeks === value ? 'btn-primary' : 'btn-outline-primary'}`}
            aria-pressed={weeks === value}
            onClick={() => onWeeks(value)}
          >
            {value} weeks
          </button>
        ))}
      </div>
      {error && <div className="alert alert-danger" role="alert">{error.message}</div>}
      {!rows && !error && <p role="status">Loading trend…</p>}
      {rows && !hasTrendData(rows) && (
        <p role="status">No scanned assets in this period in your asset scope. History starts with the first scan.</p>
      )}
      {rows && hasTrendData(rows) && (
        <>
          <PqcTrendChart rows={rows} />
          <TrendTable rows={rows} />
        </>
      )}
    </>
  );
}
