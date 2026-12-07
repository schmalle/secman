import React, { useEffect, useRef, useState } from 'react';
import { ismsApi } from '../../services/ismsService';
import type { Classification, DocType, DocumentDto, DocumentRequest, DocumentVersionDto } from '../../services/ismsService';
import { errorMessage, Field, Flash, FormFooter, IsmsPage, LoadState, Modal, Pager, SelectInput, StatusBadge, OverdueBadge, useAction, useLoad } from './IsmsShared';
import { allowedDocumentActions, canConfirmReview, canDeleteDocument, canUploadVersion, humanize } from './ismsLogic';

const TYPES: DocType[] = ['POLICY', 'PROCEDURE', 'STANDARD', 'GUIDELINE', 'RECORD', 'OTHER'];
const CLASSES: Classification[] = ['PUBLIC', 'INTERNAL', 'CONFIDENTIAL', 'RESTRICTED'];
const STATUSES: string[] = ['DRAFT', 'IN_REVIEW', 'APPROVED', 'RETIRED'];
const SIZE = 25;
const blank: DocumentRequest = { docCode: '', title: '', docType: 'POLICY', classification: 'INTERNAL', owner: '', description: '', reviewIntervalMonths: 12 };
const ACTION_LABEL: Record<string, string> = { SUBMIT: 'Submit for review', APPROVE: 'Approve', REJECT: 'Reject', REVISE: 'Revise', RETIRE: 'Retire' };
const ACTION_CLASS: Record<string, string> = { SUBMIT: 'btn-primary', APPROVE: 'btn-success', REJECT: 'btn-warning', REVISE: 'btn-outline-primary', RETIRE: 'btn-outline-danger' };

const fmtSize = (n: number) => (n >= 1048576 ? `${(n / 1048576).toFixed(1)} MB` : `${Math.max(1, Math.round(n / 1024))} KB`);

function DetailModal({ id, onClose, onChanged, onEdit }: { id: number; onClose: () => void; onChanged: () => void; onEdit: (d: DocumentDto) => void }) {
  const doc = useLoad(() => ismsApi.getDocument(id), [id]);
  const versions = useLoad(() => ismsApi.listDocumentVersions(id), [id]);
  const refresh = () => { doc.reload(); versions.reload(); onChanged(); };
  const act = useAction(refresh);
  const [notice, setNotice] = useState<string | null>(null);
  const [label, setLabel] = useState('');
  const [note, setNote] = useState('');
  const fileRef = useRef<HTMLInputElement>(null);
  const d = doc.data;

  const upload = async () => {
    const file = fileRef.current?.files?.[0];
    if (!file) { act.setError('Choose a file to upload.'); return; }
    if (await act.run(() => ismsApi.uploadDocumentVersion(id, file, label, note))) {
      setLabel(''); setNote(''); if (fileRef.current) fileRef.current.value = ''; setNotice('Version uploaded.');
    }
  };
  const download = (v: DocumentVersionDto) => act.run(() => ismsApi.downloadDocumentVersion(id, v.id, v.filename));

  return (
    <Modal size="xl" title={d ? `${d.docCode} - ${d.title}` : 'Document'} onClose={onClose}>
      <LoadState state={doc} />
      <Flash error={act.error} success={notice} onClose={() => { setNotice(null); act.setError(null); }} />
      {d && (
        <>
          <div className="d-flex flex-wrap gap-2 align-items-center mb-3">
            <StatusBadge value={d.status} />
            {d.reviewOverdue && <OverdueBadge />}
            <span className="small text-muted">Current version: {d.currentVersion ?? 'none'}</span>
            <div className="ms-auto d-flex flex-wrap gap-2">
              {allowedDocumentActions(d.status).map((a) => (
                <button key={a} className={`btn btn-sm ${ACTION_CLASS[a]}`} disabled={act.busy} onClick={() => act.run(() => ismsApi.transitionDocument(id, a))}>{ACTION_LABEL[a]}</button>
              ))}
              {canConfirmReview(d.status) && <button className="btn btn-sm btn-outline-success" disabled={act.busy} onClick={() => act.run(() => ismsApi.confirmDocumentReview(id))}>Confirm review</button>}
              <button className="btn btn-sm btn-outline-secondary" onClick={() => onEdit(d)}>Edit details</button>
            </div>
          </div>
          <dl className="row small mb-3">
            <dt className="col-sm-2">Type</dt><dd className="col-sm-4">{humanize(d.docType)}</dd>
            <dt className="col-sm-2">Classification</dt><dd className="col-sm-4">{humanize(d.classification)}</dd>
            <dt className="col-sm-2">Owner</dt><dd className="col-sm-4">{d.owner}</dd>
            <dt className="col-sm-2">Review interval</dt><dd className="col-sm-4">{d.reviewIntervalMonths} months</dd>
            <dt className="col-sm-2">Last reviewed</dt><dd className="col-sm-4">{d.lastReviewedOn ?? '-'}</dd>
            <dt className="col-sm-2">Next review</dt><dd className="col-sm-4">{d.nextReviewOn ?? '-'}</dd>
            <dt className="col-sm-2">Submitted by</dt><dd className="col-sm-4">{d.submittedBy ?? '-'}</dd>
            <dt className="col-sm-2">Approved by</dt><dd className="col-sm-4">{d.approvedBy ?? '-'}</dd>
            <dt className="col-sm-2">Description</dt><dd className="col-sm-10" style={{ whiteSpace: 'pre-wrap' }}>{d.description}</dd>
          </dl>
          <h6>Versions</h6>
          <table className="table table-sm align-middle">
            <thead><tr><th>Version</th><th>File</th><th>Size</th><th>Change note</th><th>Uploaded</th><th></th></tr></thead>
            <tbody>
              {(versions.data ?? []).length === 0 && <tr><td colSpan={6} className="text-muted">No version uploaded yet.</td></tr>}
              {(versions.data ?? []).map((v) => (
                <tr key={v.id}>
                  <td>{v.versionLabel}</td><td>{v.filename}</td><td>{fmtSize(v.sizeBytes)}</td><td>{v.changeNote}</td>
                  <td className="small">{v.uploadedBy}, {v.uploadedAt.slice(0, 10)}</td>
                  <td><button className="btn btn-outline-primary btn-sm" onClick={() => download(v)} aria-label={`Download ${v.filename}`}><i className="bi bi-download"></i></button></td>
                </tr>
              ))}
            </tbody>
          </table>
          {canUploadVersion(d.status) && (
            <div className="border rounded p-2">
              <div className="fw-semibold small mb-2">Upload new version</div>
              <div className="row g-2 align-items-end">
                <div className="col-md-4"><input ref={fileRef} type="file" className="form-control form-control-sm" accept=".pdf,.docx,.xlsx,.pptx,.txt" aria-label="Document file" /></div>
                <div className="col-md-2"><input className="form-control form-control-sm" placeholder="Version label" value={label} onChange={(e) => setLabel(e.target.value)} /></div>
                <div className="col-md-4"><input className="form-control form-control-sm" placeholder="Change note" value={note} onChange={(e) => setNote(e.target.value)} /></div>
                <div className="col-md-2"><button className="btn btn-primary btn-sm w-100" onClick={upload} disabled={act.busy}>Upload</button></div>
              </div>
            </div>
          )}
        </>
      )}
    </Modal>
  );
}

const IsmsDocuments = () => {
  const [page, setPage] = useState(0);
  const [status, setStatus] = useState('');
  const [docType, setDocType] = useState('');
  const [search, setSearch] = useState('');
  const [debounced, setDebounced] = useState('');
  useEffect(() => { const t = setTimeout(() => { setDebounced(search); setPage(0); }, 300); return () => clearTimeout(t); }, [search]);
  const state = useLoad(() => ismsApi.listDocuments({ page, size: SIZE, status, docType, search: debounced }), [page, status, docType, debounced]);
  const [editing, setEditing] = useState<{ id: number | null; form: DocumentRequest } | null>(null);
  const [detailId, setDetailId] = useState<number | null>(null);
  const [exportError, setExportError] = useState<string | null>(null);
  const act = useAction(state.reload);
  const set = (patch: Partial<DocumentRequest>) => setEditing((e) => (e ? { ...e, form: { ...e.form, ...patch } } : e));

  const open = (d?: DocumentDto) => {
    act.setError(null);
    setEditing(d ? { id: d.id, form: { docCode: d.docCode, title: d.title, docType: d.docType, classification: d.classification, owner: d.owner ?? '', description: d.description ?? '', reviewIntervalMonths: d.reviewIntervalMonths } } : { id: null, form: blank });
  };
  const save = async () => {
    if (!editing) return;
    const { id, form } = editing;
    if (await act.run(() => (id ? ismsApi.updateDocument(id, form) : ismsApi.createDocument(form)))) setEditing(null);
  };
  const remove = async (d: DocumentDto) => {
    if (window.confirm(`Delete document ${d.docCode}?`)) await act.run(() => ismsApi.deleteDocument(d.id));
  };

  return (
    <IsmsPage title="Policies & Documents" subtitle="Clauses 5.2 and 7.5"
      actions={<>
        <button className="btn btn-outline-secondary btn-sm" onClick={() => ismsApi.exportDocuments().then(() => setExportError(null)).catch((e) => setExportError(errorMessage(e)))}><i className="bi bi-file-earmark-excel me-1"></i>Export .xlsx</button>
        <button className="btn btn-primary btn-sm" onClick={() => open()}><i className="bi bi-plus-lg me-1"></i>New document</button>
      </>}>
      <div className="row g-2 mb-3">
        <div className="col-md-3"><SelectInput value={status} options={STATUSES} allowEmpty emptyLabel="All statuses" onChange={(v) => { setStatus(v); setPage(0); }} /></div>
        <div className="col-md-3"><SelectInput<string> value={docType} options={TYPES} allowEmpty emptyLabel="All types" onChange={(v) => { setDocType(v); setPage(0); }} /></div>
        <div className="col-md-6"><input className="form-control form-control-sm" placeholder="Search code, title or owner" value={search} onChange={(e) => setSearch(e.target.value)} /></div>
      </div>
      <LoadState state={state} />
      <Flash error={editing || detailId ? exportError : act.error || exportError} onClose={() => { setExportError(null); act.setError(null); }} />
      {state.data && (
        <>
          <div className="table-responsive">
            <table className="table table-sm table-hover align-middle">
              <thead><tr><th>Code</th><th>Title</th><th>Type</th><th>Classification</th><th>Owner</th><th>Version</th><th>Status</th><th>Next review</th><th></th></tr></thead>
              <tbody>
                {state.data.items.length === 0 && <tr><td colSpan={9} className="text-muted">No documents found.</td></tr>}
                {state.data.items.map((d) => (
                  <tr key={d.id}>
                    <td className="fw-semibold">{d.docCode}</td>
                    <td><button className="btn btn-link p-0 text-start" onClick={() => setDetailId(d.id)}>{d.title}</button></td>
                    <td>{humanize(d.docType)}</td>
                    <td>{humanize(d.classification)}</td>
                    <td>{d.owner}</td>
                    <td>{d.currentVersion ?? '-'}</td>
                    <td><StatusBadge value={d.status} /></td>
                    <td>{d.nextReviewOn ?? '-'}{d.reviewOverdue && <OverdueBadge />}</td>
                    <td>
                      <div className="btn-group btn-group-sm">
                        <button className="btn btn-outline-primary" aria-label="Open" title="Open" onClick={() => setDetailId(d.id)}><i className="bi bi-folder2-open"></i></button>
                        {canDeleteDocument(d.status) && <button className="btn btn-outline-danger" aria-label="Delete" title="Delete" onClick={() => remove(d)}><i className="bi bi-trash"></i></button>}
                      </div>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <Pager page={page} size={SIZE} total={state.data.total} onPage={setPage} />
        </>
      )}
      {detailId !== null && <DetailModal id={detailId} onClose={() => setDetailId(null)} onChanged={state.reload} onEdit={(d) => { setDetailId(null); open(d); }} />}
      {editing && (
        <Modal title={editing.id ? 'Edit document' : 'New document'} onClose={() => setEditing(null)}
          footer={<FormFooter onCancel={() => setEditing(null)} onSave={save} saving={act.busy} disabled={!editing.form.docCode.trim() || !editing.form.title.trim()} />}>
          <Flash error={act.error} />
          <div className="row">
            <Field className="col-md-4 mb-3" label="Document code" hint="A-Z a-z 0-9 . _ - (max 40)"><input className="form-control form-control-sm" maxLength={40} value={editing.form.docCode} onChange={(e) => set({ docCode: e.target.value })} /></Field>
            <Field className="col-md-8 mb-3" label="Title"><input className="form-control form-control-sm" value={editing.form.title} onChange={(e) => set({ title: e.target.value })} /></Field>
            <Field className="col-md-4 mb-3" label="Type"><SelectInput value={editing.form.docType} options={TYPES} onChange={(v) => v && set({ docType: v })} /></Field>
            <Field className="col-md-4 mb-3" label="Classification"><SelectInput value={editing.form.classification} options={CLASSES} onChange={(v) => v && set({ classification: v })} /></Field>
            <Field className="col-md-4 mb-3" label="Review interval (months)"><input type="number" min={1} max={60} className="form-control form-control-sm" value={editing.form.reviewIntervalMonths} onChange={(e) => set({ reviewIntervalMonths: Number(e.target.value) })} /></Field>
          </div>
          <Field label="Owner"><input className="form-control form-control-sm" value={editing.form.owner} onChange={(e) => set({ owner: e.target.value })} /></Field>
          <Field label="Description"><textarea className="form-control" rows={3} value={editing.form.description} onChange={(e) => set({ description: e.target.value })} /></Field>
        </Modal>
      )}
    </IsmsPage>
  );
};

export default IsmsDocuments;
