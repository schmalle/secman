import React, { useCallback, useEffect, useRef, useState } from 'react';
import { ismsApi } from '../../services/ismsService';
import type { AiCatalogueEntryDto, AiJobDto, AiStatusDto } from '../../services/ismsService';
import { errorMessage, Flash, IsmsPage, LoadState, StatusBadge, useAction, useLoad } from './IsmsShared';
import { AiAnalysisPanel } from './IsmsAiAnalysis';
import { JOB_POLL_MS, aiMissingSettings, aiUsable, canGenerateEntry, jobItems, jobProgressPercent, jobSubject, shouldPoll } from './ismsAiLogic';
import { humanize } from './ismsLogic';

/** Standing reminder: AI text is a draft and the normal approval needs a second person. */
const DraftNotice = () => (
  <div className="alert alert-warning py-2" role="note">
    <i className="bi bi-exclamation-triangle me-2"></i>
    AI output is a <strong>DRAFT</strong>. It must be reviewed by a human and approved by a <strong>second person</strong> (not the submitter) before it is used. Content is sent to an external AI provider.
  </div>
);

/** Shows the integration state; when unusable it names the settings an operator has to change. */
function StatusNotice({ status }: { status: AiStatusDto }) {
  if (aiUsable(status)) {
    return <div className="small text-muted mb-3">Model: <code>{status.model ?? 'default'}</code>{status.allowConfidential ? ' (confidential documents allowed)' : ' (confidential and restricted documents are never sent)'}</div>;
  }
  return (
    <div className="alert alert-secondary" role="status">
      AI assistance is not available. Set {aiMissingSettings(status).map((name) => <code key={name} className="me-1">{name}</code>)} on the backend and restart it. Actions below are disabled.
    </div>
  );
}

/** Polls the job list every few seconds only while a job is active; the timer is cleared when none is left or on unmount. */
function useAiJobs(onSettled: () => void) {
  const [jobs, setJobs] = useState<AiJobDto[]>([]);
  const [error, setError] = useState<string | null>(null);
  const wasActive = useRef(false);
  const load = useCallback(async () => {
    try { setJobs(jobItems(await ismsApi.aiJobs({ page: 0, size: 20 }))); setError(null); }
    catch (e) { setError(errorMessage(e)); }
  }, []);
  useEffect(() => { load(); }, [load]);
  const active = shouldPoll(jobs);
  useEffect(() => {
    if (wasActive.current && !active) onSettled();
    wasActive.current = active;
    if (!active) return undefined;
    const timer = setInterval(load, JOB_POLL_MS);
    return () => clearInterval(timer);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [active, load]);
  return { jobs, error, reload: load };
}

/** Job list with progress and the generic failure message; error text is rendered as plain text. */
function JobsTable({ jobs }: { jobs: AiJobDto[] }) {
  return (
    <div className="table-responsive">
      <table className="table table-sm align-middle small">
        <thead><tr><th>#</th><th>Kind</th><th>Subject</th><th>Status</th><th>Progress</th><th>Requested by</th><th>Created</th></tr></thead>
        <tbody>
          {jobs.length === 0 && <tr><td colSpan={7} className="text-muted">No AI jobs yet.</td></tr>}
          {jobs.map((job) => (
            <tr key={job.id}>
              <td>{job.id}</td><td>{humanize(job.kind)}</td><td>{jobSubject(job)}</td>
              <td><StatusBadge value={job.status} />{job.error && <div className="text-danger">{job.error}</div>}</td>
              <td>{jobProgressPercent(job) === null ? '-' : `${job.progressDone ?? 0} / ${job.progressTotal} (${jobProgressPercent(job)}%)`}</td>
              <td>{job.requestedBy ?? '-'}</td><td>{job.createdAt.slice(0, 16).replace('T', ' ')}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

/** One catalogue row with its "Generate draft" action. */
function CatalogueRow({ entry, usable, busy, onGenerate }: { entry: AiCatalogueEntryDto; usable: boolean; busy: boolean; onGenerate: (code: string) => void }) {
  return (
    <tr>
      <td className="fw-semibold">{entry.code}</td>
      <td>{entry.title}<div className="text-muted">{entry.purpose}</div></td>
      <td>{entry.clause}</td>
      <td>{entry.mandatory ? <span className="badge bg-danger">Mandatory</span> : <span className="badge bg-light text-dark border">Optional</span>}</td>
      <td>{entry.documentId === null ? <span className="text-muted">No document</span> : <>{entry.docCode} <StatusBadge value={entry.documentStatus} /></>}</td>
      <td>{canGenerateEntry(entry) && <button className="btn btn-outline-primary btn-sm" disabled={!usable || busy} onClick={() => onGenerate(entry.code)}>Generate draft</button>}</td>
    </tr>
  );
}

/** Catalogue of the standard document set; guidance applies to the next generation started from this page. */
function CatalogueTable({ entries, usable, busy, onGenerate }: { entries: AiCatalogueEntryDto[]; usable: boolean; busy: boolean; onGenerate: (code: string) => void }) {
  return (
    <div className="table-responsive">
      <table className="table table-sm align-middle small">
        <thead><tr><th>Code</th><th>Title</th><th>Clause</th><th></th><th>Document</th><th></th></tr></thead>
        <tbody>{entries.map((entry) => <CatalogueRow key={entry.code} entry={entry} usable={usable} busy={busy} onGenerate={onGenerate} />)}</tbody>
      </table>
    </div>
  );
}

/** AI assistant page: status, catalogue, job list and analysis. */
const IsmsAi = () => {
  const status = useLoad(() => ismsApi.aiStatus(), []);
  const catalogue = useLoad(() => ismsApi.aiCatalogue(), []);
  const [analysisKey, setAnalysisKey] = useState(0);
  const [guidance, setGuidance] = useState('');
  const [notice, setNotice] = useState<string | null>(null);
  const settled = useCallback(() => { catalogue.reload(); setAnalysisKey((k) => k + 1); }, [catalogue.reload]);
  const jobs = useAiJobs(settled);
  const act = useAction(jobs.reload);
  const usable = aiUsable(status.data);
  const text = guidance.trim() || undefined;

  const start = async (code: string | null) => {
    const ok = await act.run(() => (code ? ismsApi.aiGenerate({ catalogueCode: code, guidance: text }) : ismsApi.aiGenerateAll(text)));
    if (ok) setNotice('Job queued. The result appears as a DRAFT document version.');
  };

  return (
    <IsmsPage title="AI assistant" subtitle="Draft ISMS documents and review them against ISO/IEC 27001"
      actions={<button className="btn btn-primary btn-sm" disabled={!usable || act.busy} onClick={() => start(null)}><i className="bi bi-stars me-1"></i>Generate all missing</button>}>
      <DraftNotice />
      <LoadState state={status} />
      {status.data && <StatusNotice status={status.data} />}
      <Flash error={act.error || jobs.error} success={notice} onClose={() => { act.setError(null); setNotice(null); }} />
      <div className="card shadow-sm mb-3"><div className="card-body">
        <h5 className="card-title">Document catalogue</h5>
        <label className="form-label small fw-semibold" htmlFor="ai-guidance">Guidance for the next generation (optional, max 4000 characters)</label>
        <textarea title="Extra instructions for the AI, for example your industry, company size or tone." id="ai-guidance" className="form-control form-control-sm mb-3" rows={2} maxLength={4000} value={guidance} onChange={(e) => setGuidance(e.target.value)} />
        <LoadState state={catalogue} />
        {catalogue.data && <CatalogueTable entries={catalogue.data} usable={usable} busy={act.busy} onGenerate={start} />}
      </div></div>
      <div className="card shadow-sm mb-3"><div className="card-body"><h5 className="card-title">Jobs</h5><JobsTable jobs={jobs.jobs} /></div></div>
      <AiAnalysisPanel refreshKey={analysisKey} />
    </IsmsPage>
  );
};

export default IsmsAi;
