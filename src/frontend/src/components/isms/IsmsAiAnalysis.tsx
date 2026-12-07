import React from 'react';
import { ismsApi } from '../../services/ismsService';
import type { AiAnalysisDto } from '../../services/ismsService';
import { LoadState, useLoad } from './IsmsShared';
import { normalizeAnalysis, severityBadge, verdictBadge } from './ismsAiLogic';
import { humanize } from './ismsLogic';

/** Labelled number tile. */
const Tile = ({ label, value }: { label: string; value: React.ReactNode }) => (
  <div className="col-6 col-md-3 mb-3"><div className="border rounded p-2 h-100"><div className="small text-muted">{label}</div><div className="fs-5">{value}</div></div></div>
);

/** Coverage and score figures; every value is plain text. */
function Summary({ a }: { a: AiAnalysisDto }) {
  return (
    <div className="row">
      <Tile label="Mandatory present / approved" value={`${a.mandatoryPresent} / ${a.mandatoryApproved} of ${a.mandatoryTotal}`} />
      <Tile label="Documents reviewed" value={`${a.documentsReviewed} of ${a.documentsTotal}`} />
      <Tile label="Average score" value={a.averageScore === null ? '-' : a.averageScore.toFixed(1)} />
      <Tile label="Verdicts" value={(['ADEQUATE', 'NEEDS_IMPROVEMENT', 'INADEQUATE'] as const).map((v) => (
        <span key={v} className={`badge ${verdictBadge(v)} me-1`} title={humanize(v)}>{a.verdictCounts[v] ?? 0}</span>
      ))} />
    </div>
  );
}

/** Missing mandatory documents and the ten lowest-scored ones, side by side. */
function DocumentLists({ a }: { a: AiAnalysisDto }) {
  return (
    <div className="row">
      <div className="col-lg-6 mb-3">
        <h6>Missing mandatory documents</h6>
        {a.missingMandatory.length === 0 ? <div className="small text-muted">None.</div> : (
          <ul className="small">{a.missingMandatory.map((m) => <li key={m.code}>{m.title} <span className="text-muted">({m.code}, clause {m.clause})</span></li>)}</ul>
        )}
      </div>
      <div className="col-lg-6 mb-3">
        <h6>Lowest scored documents</h6>
        {a.lowestScored.length === 0 ? <div className="small text-muted">No reviews yet.</div> : (
          <table className="table table-sm small"><tbody>
            {a.lowestScored.map((d) => (
              <tr key={d.reviewId}><td>{d.docCode} {d.title}</td><td>{d.score}</td><td><span className={`badge ${verdictBadge(d.verdict)}`}>{humanize(d.verdict)}</span></td></tr>
            ))}
          </tbody></table>
        )}
      </div>
    </div>
  );
}

/** Open gaps (no corrective action yet) by severity and by clause. */
function GapSummary({ a }: { a: AiAnalysisDto }) {
  return (
    <div className="row">
      <div className="col-lg-6 mb-2">
        <h6>Open gaps by severity</h6>
        {(['HIGH', 'MEDIUM', 'LOW'] as const).map((s) => <span key={s} className={`badge ${severityBadge(s)} me-2`}>{humanize(s)}: {a.gapsBySeverity[s] ?? 0}</span>)}
      </div>
      <div className="col-lg-6 mb-2">
        <h6>Open gaps by clause</h6>
        {a.gapsByClause.length === 0 ? <span className="small text-muted">None.</span> : a.gapsByClause.map((c) => <span key={c.clause} className="badge bg-light text-dark border me-2">{c.clause}: {c.count}</span>)}
      </div>
    </div>
  );
}

/** Cross-document analysis computed locally by the backend (no AI call); `refreshKey` reloads it after jobs finish. */
export function AiAnalysisPanel({ refreshKey }: { refreshKey: number }) {
  const state = useLoad(() => ismsApi.aiAnalysis().then(normalizeAnalysis), [refreshKey]);
  return (
    <div className="card shadow-sm mb-3"><div className="card-body">
      <h5 className="card-title">Analysis</h5>
      <LoadState state={state} />
      {state.data && <><Summary a={state.data} /><DocumentLists a={state.data} /><GapSummary a={state.data} /></>}
    </div></div>
  );
}

