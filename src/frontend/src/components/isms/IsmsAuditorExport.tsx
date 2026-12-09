import React, { useState } from 'react';
import { ismsApi } from '../../services/ismsService';
import type { AuditPackageScope } from '../../services/ismsService';
import { Flash, IsmsPage, useAction } from './IsmsShared';
import { auditScopeLabel } from './ismsAiLogic';

const SCOPES: AuditPackageScope[] = ['approved', 'all'];

/** What the ZIP holds, so the requester knows what leaves the system before downloading. */
const CONTENTS: Array<[string, string]> = [
  ['README.txt', 'Generation time, requesting user, scope statement and status, chosen document option and an integrity note.'],
  ['registers/isms_registers.xlsx', 'One workbook with a sheet per register: scope, context, interested parties, responsibilities, documents, SoA, risk treatments, objectives, awareness, audits, findings, management reviews, corrective actions and document AI reviews.'],
  ['documents/<code>/<version>/<file>', 'The stored document files, as chosen below.'],
  ['management-reviews/<id>_<date>.txt', 'Minutes of every finalized management review, including participant responses.'],
  ['MANIFEST.csv', 'Path, size and SHA-256 of every other file so the auditor can verify integrity.'],
];

/** Radio choice between the current approved versions and every stored version. */
function ScopeChoice({ value, onChange, disabled }: { value: AuditPackageScope; onChange: (next: AuditPackageScope) => void; disabled: boolean }) {
  return (
    <fieldset className="mb-3" disabled={disabled}>
      <legend className="fs-6 fw-semibold">Documents to include</legend>
      {SCOPES.map((scope) => (
        <div className="form-check" key={scope}>
          <input title="Choose whether the ZIP holds only the approved versions or every stored version." className="form-check-input" type="radio" name="scope" id={`scope-${scope}`} checked={value === scope} onChange={() => onChange(scope)} />
          <label className="form-check-label" htmlFor={`scope-${scope}`}>{auditScopeLabel(scope)}</label>
        </div>
      ))}
    </fieldset>
  );
}

/** Auditor export page: the server streams the ZIP, so the button only shows a spinner until the save dialog opens. */
const IsmsAuditorExport = () => {
  const [scope, setScope] = useState<AuditPackageScope>('approved');
  const [done, setDone] = useState<string | null>(null);
  const act = useAction();

  const start = async () => {
    setDone(null);
    if (await act.run(() => ismsApi.auditPackage(scope))) setDone('The package was generated and the download started.');
  };

  return (
    <IsmsPage title="Auditor export" subtitle="One ZIP with everything an external auditor needs">
      <Flash error={act.error} success={done} onClose={() => { act.setError(null); setDone(null); }} />
      <div className="card shadow-sm mb-3"><div className="card-body">
        <h6 className="card-title">Package contents</h6>
        <table className="table table-sm small mb-0">
          <tbody>{CONTENTS.map(([path, text]) => <tr key={path}><td className="fw-semibold text-nowrap"><code>{path}</code></td><td>{text}</td></tr>)}</tbody>
        </table>
      </div></div>
      <div className="card shadow-sm"><div className="card-body">
        <ScopeChoice value={scope} onChange={setScope} disabled={act.busy} />
        <button className="btn btn-primary" onClick={start} disabled={act.busy}>
          {act.busy ? <><span className="spinner-border spinner-border-sm me-2" role="status" aria-hidden="true"></span>Building package...</> : <><i className="bi bi-file-earmark-zip me-2"></i>Download auditor package</>}
        </button>
        <div className="form-text mt-2">Large packages can take a while to build. The package is refused when it exceeds the configured size limit.</div>
      </div></div>
    </IsmsPage>
  );
};

export default IsmsAuditorExport;
