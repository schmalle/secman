import React, { useEffect, useState } from 'react';
import { downloadIntegrationAttachment, getIntegrationRun, getRunScreenshot, type IntegrationRunDetail } from '../services/integrationsService';
import { safeEvidenceUrl, cweUrl, enumLabel } from '../services/integrationPresentation';
import { formatServerDate } from '../utils/dateUtils';
import { useIntegrationLoad } from './useIntegrationLoad';
import { PersonalDataFacts } from './IntegrationPersonalData';

function Section({ title, children }: { title: string; children: React.ReactNode }) {
  return <section className="mb-3"><h3 className="h6">{title}</h3>{children}</section>;
}

function Facts({ rows }: { rows: [string, React.ReactNode][] }) {
  return <dl className="row small mb-0">{rows.filter(([, value]) => value !== undefined && value !== null && value !== '').map(([label, value]) =>
    <React.Fragment key={label}><dt className="col-sm-3">{label}</dt><dd className="col-sm-9 text-break mb-1">{value}</dd></React.Fragment>)}</dl>;
}

function Diagnostics({ value }: { value: NonNullable<IntegrationRunDetail['diagnostics']> }) {
  return <Section title="Diagnostics">
    <Facts rows={[
      ['Engines', value.engines?.map(e => `${e.engine}: ${e.status}${e.files === undefined || e.files === null ? '' : ` (${e.files} files)`}`).join(', ')],
      ['Coverage', Object.entries(value.coverage ?? {}).map(([name, count]) => `${name}: ${count}`).join(', ')],
      ['Browser', value.browser?.status],
      ['Redirected to', value.browser?.redirectHost],
      ['Redirect hops', value.browser?.hops?.join(' → ')],
      ['Findings left out', value.truncatedFindings],
      ['Components left out', value.truncatedComponents],
    ]} />
  </Section>;
}

function Pqc({ value }: { value: NonNullable<IntegrationRunDetail['pqc']> }) {
  const yesNo = (flag?: boolean | null) => flag === undefined || flag === null ? null : flag ? 'Yes' : 'No';
  return <Section title="Post-quantum TLS">
    <Facts rows={[
      ['Endpoint', value.endpoint], ['Result', enumLabel(value.status)], ['Reason', value.reason], ['IP address', value.ip],
      ['TLS 1.3', yesNo(value.tls13)], ['Post-quantum group', value.pqGroup], ['Preferred group', value.preferredGroup],
      ['Draft Kyber', yesNo(value.draftKyber)], ['Certificate key', value.certificateKey],
      ['Certificate signature', value.certificateSignature], ['Certificate quantum-vulnerable', yesNo(value.certificateQuantumVulnerable)],
    ]} />
  </Section>;
}

function Inventory({ value }: { value: NonNullable<IntegrationRunDetail['inventory']> }) {
  const exposure = value.exposure;
  return <Section title="Exposure and components">
    {exposure && <Facts rows={[
      ['Configured URL', exposure.configuredUrl], ['Effective URL', exposure.effectiveUrl], ['Reachability', enumLabel(exposure.reachability)],
      ['HTTP status', exposure.httpStatus], ['Redirects', exposure.redirectCount], ['Seen from', exposure.vantagePoint],
    ]} />}
    {value.components?.length ? <div className="table-responsive mt-2"><table className="table table-sm">
      <thead><tr><th>Component</th><th>Version</th><th>Category</th><th>Confidence</th></tr></thead>
      <tbody>{value.components.map(c => <tr key={c.componentKey}>
        <td className="text-break">{c.name}</td><td>{c.version || 'Unknown'}</td><td>{enumLabel(c.category)}</td><td>{Math.round(c.confidence * 100)}%</td>
      </tr>)}</tbody>
    </table></div> : <p className="small text-muted mb-0">No components reported.</p>}
  </Section>;
}

/** Loaded through the authenticated endpoint on request; the object URL is released when hidden or unmounted. */
function Screenshot({ runId, id, fileName }: { runId: number; id: number; fileName: string }) {
  const [url, setUrl] = useState('');
  const [wanted, setWanted] = useState(false);
  const [error, setError] = useState('');
  useEffect(() => {
    if (!wanted) return;
    let active = true;
    let objectUrl = '';
    setError('');
    getRunScreenshot(runId, id)
      .then(blob => { if (active) { objectUrl = URL.createObjectURL(blob); setUrl(objectUrl); } })
      .catch(err => { if (active) setError(err instanceof Error ? err.message : 'Could not load the screenshot.'); });
    return () => { active = false; setUrl(''); if (objectUrl) URL.revokeObjectURL(objectUrl); };
  }, [wanted, runId, id]);
  return <div className="mb-2">
    <button type="button" className="btn btn-sm btn-outline-secondary" aria-expanded={wanted} onClick={() => setWanted(value => !value)}>{wanted ? 'Hide' : 'Show'} {fileName}</button>
    {wanted && !url && !error && <p role="status" className="small">Loading screenshot…</p>}
    {error && <p role="alert" className="text-danger small">{error}</p>}
    {url && <img src={url} alt={`Screenshot ${fileName} taken during run ${runId}`} className="img-fluid border rounded d-block mt-2" />}
  </div>;
}

export default function IntegrationRunEvidence({ id, revision }: { id: number; revision?: number }) {
  const { data: detail, error } = useIntegrationLoad(() => getIntegrationRun(id), String(id), revision);
  const [downloadError, setDownloadError] = useState('');
  const errors = detail?.diagnostics?.errors ?? [];
  return <section aria-label="Historical run evidence">
    {error && <p role="alert" className="text-danger">{error}</p>}
    {!detail && !error && <p role="status">Loading historical evidence…</p>}
    {detail && <>
      <p className="mb-1"><strong>{enumLabel(detail.run.status)}</strong> · {detail.run.scannerName} · {detail.run.subjectName} · {formatServerDate(detail.run.completedAt)} · {detail.run.completeCoverage ? 'Complete coverage' : 'Incomplete coverage'}</p>
      <p className="small text-muted">Evidence as submitted in this run, independent of the finding’s current state.</p>
      {errors.length > 0 && <div className="alert alert-warning"><strong>Errors reported by the scanner</strong>
        <ul className="mb-0 text-break">{errors.map((message, index) => <li key={index}>{message}</li>)}</ul></div>}
      {detail.diagnostics && <Diagnostics value={detail.diagnostics} />}
      {detail.pqc && <Pqc value={detail.pqc} />}
      {detail.inventory && <Inventory value={detail.inventory} />}
      {detail.personalData && <Section title="Personal data"><PersonalDataFacts summary={detail.personalData} /></Section>}
      {!!detail.screenshots?.length && <Section title="Screenshots">{detail.screenshots.map(shot => <Screenshot key={shot.id} runId={id} id={shot.id} fileName={shot.fileName} />)}</Section>}
      <Section title={`Findings (${detail.findings.length})`}>
        {detail.findings.map(finding => {
          const cwe = cweUrl(finding.cwe);
          return <details key={finding.externalId} className="border rounded p-2 mb-2">
            <summary>{finding.severity}: {finding.title}</summary>
            <p className="small text-muted mt-2 text-break">{finding.externalId} · {finding.filePath} {finding.lineRange}</p>
            <p className="small text-break">
              {[finding.ruleId && `Rule ${finding.ruleId}`, finding.owasp, finding.validation && enumLabel(finding.validation),
                finding.suppressed && 'Suppressed', finding.detectedBy?.length && `Detected by ${finding.detectedBy.join(', ')}`].filter(Boolean).join(' · ')}
              {cwe && <> · <a href={cwe} target="_blank" rel="noopener noreferrer">{finding.cwe}</a></>}
            </p>
            {(['description', 'recommendation', 'evidence'] as const).map(key => finding[key] && <div key={key}><strong>{enumLabel(key)}</strong><pre className="text-wrap text-break">{finding[key]}</pre></div>)}
            <p className="small">Engine: {finding.engine || '—'} · Model: {finding.model || '—'} · Confidence: {finding.confidence ?? '—'} · Commit: {finding.commitSha || '—'}</p>
            {([['url', 'Source page'], ['issueUrl', 'Issue'], ['fixPrUrl', 'Fix pull request']] as const).map(([key, label]) => {
              const url = safeEvidenceUrl(finding[key]);
              return url && <a key={key} href={url} target="_blank" rel="noopener noreferrer" className="me-3">{label}</a>;
            })}
          </details>;
        })}
        {!detail.findings.length && <p>No findings were submitted in this run. Check its status and coverage before treating it as clean.</p>}
        {detail.attachments.map(attachment => <button key={attachment.id} className="btn btn-sm btn-outline-secondary me-2 mb-2" onClick={() => {
          setDownloadError('');
          downloadIntegrationAttachment(attachment.findingId, attachment.id, attachment.fileName)
            .catch(err => setDownloadError(err instanceof Error ? err.message : 'Could not download evidence.'));
        }}>Download {attachment.fileName}</button>)}
        {downloadError && <p role="alert" className="text-danger">{downloadError}</p>}
      </Section>
      <details><summary>Raw metadata</summary><pre className="text-wrap text-break mt-2">{detail.run.metadataJson}</pre></details>
    </>}
  </section>;
}
