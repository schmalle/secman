import React, { useEffect, useRef, useState } from 'react';
import { ismsApi } from '../../services/ismsService';
import type { Classification, DocType, DocumentDto, DocumentRequest, DocumentVersionDto } from '../../services/ismsService';
import { errorMessage, Field, Flash, FormFooter, IsmsPage, LoadState, Modal, Pager, SelectInput, StatusBadge, OverdueBadge, useAction, useLoad, PersonSelect } from './IsmsShared';
import { AiReviewStartModal, AiReviewsPanel } from './IsmsDocumentAi';
import { allowedDocumentActions, canConfirmReview, canDeleteDocument, canUploadVersion, humanize } from './ismsLogic';

const TYPES: DocType[] = ['POLICY', 'PROCEDURE', 'STANDARD', 'GUIDELINE', 'RECORD', 'OTHER'];
const CLASSES: Classification[] = ['PUBLIC', 'INTERNAL', 'CONFIDENTIAL', 'RESTRICTED'];
const STATUSES: string[] = ['DRAFT', 'IN_REVIEW', 'APPROVED', 'RETIRED'];
const SIZE = 25;
const blank: DocumentRequest = { docCode: '', title: '', docType: 'POLICY', classification: 'INTERNAL', owner: '', description: '', reviewIntervalMonths: 12 };
const ACTION_LABEL: Record<string, string> = { SUBMIT: 'Submit for review', APPROVE: 'Approve', REJECT: 'Reject', REVISE: 'Revise', RETIRE: 'Retire' };
const ACTION_CLASS: Record<string, string> = { SUBMIT: 'btn-primary', APPROVE: 'btn-success', REJECT: 'btn-warning', REVISE: 'btn-outline-primary', RETIRE: 'btn-outline-danger' };

/** Human-readable file size; anything under 1 KB is rounded up to 1 KB. */
const fmtSize = (bytes: number) => (bytes >= 1048576 ? `${(bytes / 1048576).toFixed(1)} MB` : `${Math.max(1, Math.round(bytes / 1024))} KB`);

/** Read-only metadata list of a document. */
function DocumentFacts({ doc }: { doc: DocumentDto }) {
  return (
    <dl className="row small mb-3">
      <dt className="col-sm-2">Type</dt><dd className="col-sm-4">{humanize(doc.docType)}</dd>
      <dt className="col-sm-2">Classification</dt><dd className="col-sm-4">{humanize(doc.classification)}</dd>
      <dt className="col-sm-2">Owner</dt><dd className="col-sm-4">{doc.owner}</dd>
      <dt className="col-sm-2">Review interval</dt><dd className="col-sm-4">{doc.reviewIntervalMonths} months</dd>
      <dt className="col-sm-2">Last reviewed</dt><dd className="col-sm-4">{doc.lastReviewedOn ?? '-'}</dd>
      <dt className="col-sm-2">Next review</dt><dd className="col-sm-4">{doc.nextReviewOn ?? '-'}</dd>
      <dt className="col-sm-2">Submitted by</dt><dd className="col-sm-4">{doc.submittedBy ?? '-'}</dd>
      <dt className="col-sm-2">Approved by</dt><dd className="col-sm-4">{doc.approvedBy ?? '-'}</dd>
      <dt className="col-sm-2">Description</dt><dd className="col-sm-10" style={{ whiteSpace: 'pre-wrap' }}>{doc.description}</dd>
    </dl>
  );
}

/** Uploaded versions with a download button each. */
function VersionsTable({ versions, onDownload, onAiReview }: { versions: DocumentVersionDto[]; onDownload: (version: DocumentVersionDto) => void; onAiReview: (version: DocumentVersionDto) => void }) {
  return (
    <table className="table table-sm align-middle">
      <thead><tr><th>Version</th><th>File</th><th>Size</th><th>Change note</th><th>Uploaded</th><th></th></tr></thead>
      <tbody>
        {versions.length === 0 && <tr><td colSpan={6} className="text-muted">No version uploaded yet.</td></tr>}
        {versions.map((version) => (
          <tr key={version.id}>
            <td>{version.versionLabel}</td><td>{version.filename}</td><td>{fmtSize(version.sizeBytes)}</td><td>{version.changeNote}</td>
            <td className="small">{version.uploadedBy}, {version.uploadedAt.slice(0, 10)}</td>
            <td><button className="btn btn-outline-primary btn-sm" onClick={() => onDownload(version)} aria-label={`Download ${version.filename}`}><i className="bi bi-download"></i></button>
              <button className="btn btn-outline-secondary btn-sm ms-1" onClick={() => onAiReview(version)} title="Review this version with AI"><i className="bi bi-stars me-1"></i>AI review</button></td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}

/** File picker plus label and note; clears itself only when `onUpload` reports success. The server validates the file type, `accept` is a hint. */
function UploadForm({ busy, onUpload }: { busy: boolean; onUpload: (file: File | undefined, label: string, note: string) => Promise<boolean> }) {
  const [label, setLabel] = useState('');
  const [note, setNote] = useState('');
  const fileRef = useRef<HTMLInputElement>(null);
  const submit = async () => {
    if (await onUpload(fileRef.current?.files?.[0], label, note)) {
      setLabel(''); setNote(''); if (fileRef.current) fileRef.current.value = '';
    }
  };
  return (
    <div className="border rounded p-2">
      <div className="fw-semibold small mb-2">Upload new version</div>
      <div className="row g-2 align-items-end">
        <div className="col-md-4"><input title="The file for this version: PDF, Word, Excel, PowerPoint or text." ref={fileRef} type="file" className="form-control form-control-sm" accept=".pdf,.docx,.xlsx,.pptx,.txt" aria-label="Document file" /></div>
        <div className="col-md-2"><input title="Your name for this version, for example 1.1." className="form-control form-control-sm" placeholder="Version label" value={label} onChange={(e) => setLabel(e.target.value)} /></div>
        <div className="col-md-4"><input title="What changed compared with the previous version." className="form-control form-control-sm" placeholder="Change note" value={note} onChange={(e) => setNote(e.target.value)} /></div>
        <div className="col-md-2"><button className="btn btn-primary btn-sm w-100" onClick={submit} disabled={busy}>Upload</button></div>
      </div>
    </div>
  );
}

/** Status badge row with the lifecycle buttons valid for the current status. */
function DocumentToolbar({ doc, busy, onTransition, onConfirmReview, onEdit }: {
  doc: DocumentDto; busy: boolean; onTransition: (action: string) => void; onConfirmReview: () => void; onEdit: () => void;
}) {
  return (
    <div className="d-flex flex-wrap gap-2 align-items-center mb-3">
      <StatusBadge value={doc.status} />
      {doc.reviewOverdue && <OverdueBadge />}
      <span className="small text-muted">Current version: {doc.currentVersion ?? 'none'}</span>
      <div className="ms-auto d-flex flex-wrap gap-2">
        {allowedDocumentActions(doc.status).map((action) => (
          <button key={action} className={`btn btn-sm ${ACTION_CLASS[action]}`} disabled={busy} onClick={() => onTransition(action)}>{ACTION_LABEL[action]}</button>
        ))}
        {canConfirmReview(doc.status) && <button className="btn btn-sm btn-outline-success" disabled={busy} onClick={onConfirmReview}>Confirm review</button>}
        <button className="btn btn-sm btn-outline-secondary" onClick={onEdit}>Edit details</button>
      </div>
    </div>
  );
}

/** Document detail with lifecycle actions and version history; uploads are allowed only for drafts. */
function DetailModal({ id, onClose, onChanged, onEdit }: { id: number; onClose: () => void; onChanged: () => void; onEdit: (doc: DocumentDto) => void }) {
  const doc = useLoad(() => ismsApi.getDocument(id), [id]);
  const versions = useLoad(() => ismsApi.listDocumentVersions(id), [id]);
  const refresh = () => { doc.reload(); versions.reload(); onChanged(); };
  const act = useAction(refresh);
  const [notice, setNotice] = useState<string | null>(null);
  const [aiVersion, setAiVersion] = useState<DocumentVersionDto | null>(null);
  const [aiKey, setAiKey] = useState(0);
  const current = doc.data;

  const upload = async (file: File | undefined, label: string, note: string) => {
    if (!file) { act.setError('Choose a file to upload.'); return false; }
    const ok = await act.run(() => ismsApi.uploadDocumentVersion(id, file, label, note));
    if (ok) setNotice('Version uploaded.');
    return ok;
  };
  const download = (version: DocumentVersionDto) => act.run(() => ismsApi.downloadDocumentVersion(id, version.id, version.filename));

  return (
    <Modal size="xl" title={current ? `${current.docCode} - ${current.title}` : 'Document'} onClose={onClose}>
      <LoadState state={doc} />
      <Flash error={act.error} success={notice} onClose={() => { setNotice(null); act.setError(null); }} />
      {current && (
        <>
          <DocumentToolbar doc={current} busy={act.busy} onEdit={() => onEdit(current)}
            onTransition={(action) => act.run(() => ismsApi.transitionDocument(id, action))}
            onConfirmReview={() => act.run(() => ismsApi.confirmDocumentReview(id))} />
          <DocumentFacts doc={current} />
          <h6>Versions</h6>
          <VersionsTable versions={versions.data ?? []} onDownload={download} onAiReview={setAiVersion} />
          {canUploadVersion(current.status) && <UploadForm busy={act.busy} onUpload={upload} />}
          <AiReviewsPanel documentId={id} refreshKey={aiKey} />
        </>
      )}
      {aiVersion && <AiReviewStartModal documentId={id} version={aiVersion} onClose={() => setAiVersion(null)}
        onStarted={() => { setNotice('AI review queued. Track it on the AI assistant page; refresh the reviews below when it finishes.'); setAiKey((k) => k + 1); }} />}
    </Modal>
  );
}

type DocumentEdit = { id: number | null; form: DocumentRequest };

/** Status, type and free-text filters; every change goes through the parent, which resets paging. */
function DocumentFilters({ status, docType, search, onStatus, onDocType, onSearch }: {
  status: string; docType: string; search: string; onStatus: (value: string) => void; onDocType: (value: string) => void; onSearch: (value: string) => void;
}) {
  return (
    <div className="row g-2 mb-3">
      <div className="col-md-3"><SelectInput title="Show only documents in this lifecycle status." value={status} options={STATUSES} allowEmpty emptyLabel="All statuses" onChange={onStatus} /></div>
      <div className="col-md-3"><SelectInput<string> title="Show only documents of this type." value={docType} options={TYPES} allowEmpty emptyLabel="All types" onChange={onDocType} /></div>
      <div className="col-md-6"><input title="Matches the document code, title or owner." className="form-control form-control-sm" placeholder="Search code, title or owner" value={search} onChange={(e) => onSearch(e.target.value)} /></div>
    </div>
  );
}

/** Document list; delete is offered per `canDeleteDocument`. */
function DocumentTable({ documents, onOpen, onDelete }: {
  documents: DocumentDto[]; onOpen: (doc: DocumentDto) => void; onDelete: (doc: DocumentDto) => void;
}) {
  return (
    <div className="table-responsive">
      <table className="table table-sm table-hover align-middle">
        <thead><tr><th>Code</th><th>Title</th><th>Type</th><th>Classification</th><th>Owner</th><th>Version</th><th>Status</th><th>Next review</th><th></th></tr></thead>
        <tbody>
          {documents.length === 0 && <tr><td colSpan={9} className="text-muted">No documents found.</td></tr>}
          {documents.map((doc) => (
            <tr key={doc.id}>
              <td className="fw-semibold">{doc.docCode}</td>
              <td><button className="btn btn-link p-0 text-start" onClick={() => onOpen(doc)}>{doc.title}</button></td>
              <td>{humanize(doc.docType)}</td>
              <td>{humanize(doc.classification)}</td>
              <td>{doc.owner}</td>
              <td>{doc.currentVersion ?? '-'}</td>
              <td><StatusBadge value={doc.status} /></td>
              <td>{doc.nextReviewOn ?? '-'}{doc.reviewOverdue && <OverdueBadge />}</td>
              <td>
                <div className="btn-group btn-group-sm">
                  <button className="btn btn-outline-primary" aria-label="Open" title="Open" onClick={() => onOpen(doc)}><i className="bi bi-folder2-open"></i></button>
                  {canDeleteDocument(doc.status) && <button className="btn btn-outline-danger" aria-label="Delete" title="Delete" onClick={() => onDelete(doc)}><i className="bi bi-trash"></i></button>}
                </div>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

/** Create/edit form for document metadata; the code format is validated by the backend. */
function DocumentEditModal({ editing, set, error, busy, onSave, onClose }: {
  editing: DocumentEdit; set: (patch: Partial<DocumentRequest>) => void; error: string | null; busy: boolean; onSave: () => void; onClose: () => void;
}) {
  return (
    <Modal title={editing.id ? 'Edit document' : 'New document'} onClose={onClose}
      footer={<FormFooter onCancel={onClose} onSave={onSave} saving={busy} disabled={!editing.form.docCode.trim() || !editing.form.title.trim()} />}>
      <Flash error={error} />
      <div className="row">
        <Field help="Unique identifier used in lists and exports, for example POL-ISMS-01." className="col-md-4 mb-3" label="Document code" hint="A-Z a-z 0-9 . _ - (max 40)"><input className="form-control form-control-sm" maxLength={40} value={editing.form.docCode} onChange={(e) => set({ docCode: e.target.value })} /></Field>
        <Field help="Name of the document." className="col-md-8 mb-3" label="Title"><input className="form-control form-control-sm" value={editing.form.title} onChange={(e) => set({ title: e.target.value })} /></Field>
        <Field help="Policy states intent, procedure states how, standard sets mandatory rules, record is evidence." className="col-md-4 mb-3" label="Type"><SelectInput value={editing.form.docType} options={TYPES} onChange={(v) => v && set({ docType: v })} /></Field>
        <Field help="Who may see the content. Confidential documents are not sent to the AI service unless an administrator allows it." className="col-md-4 mb-3" label="Classification"><SelectInput value={editing.form.classification} options={CLASSES} onChange={(v) => v && set({ classification: v })} /></Field>
        <Field help="How often the document must be re-confirmed. It sets the next review date after approval." className="col-md-4 mb-3" label="Review interval (months)"><input type="number" min={1} max={60} className="form-control form-control-sm" value={editing.form.reviewIntervalMonths} onChange={(e) => set({ reviewIntervalMonths: Number(e.target.value) })} /></Field>
      </div>
      <Field help="Person accountable for keeping the document correct." label="Owner"><PersonSelect label="Owner" value={editing.form.owner} onChange={(owner) => set({ owner })} /></Field>
      <Field help="Short summary of what the document regulates." label="Description"><textarea className="form-control" rows={3} value={editing.form.description} onChange={(e) => set({ description: e.target.value })} /></Field>
    </Modal>
  );
}

/** Policies and documents page; the search box is debounced 300 ms before it reloads the list. */
const IsmsDocuments = () => {
  const [page, setPage] = useState(0);
  const [status, setStatus] = useState('');
  const [docType, setDocType] = useState('');
  const [search, setSearch] = useState('');
  const [debounced, setDebounced] = useState('');
  useEffect(() => { const timer = setTimeout(() => { setDebounced(search); setPage(0); }, 300); return () => clearTimeout(timer); }, [search]);
  const state = useLoad(() => ismsApi.listDocuments({ page, size: SIZE, status, docType, search: debounced }), [page, status, docType, debounced]);
  const [editing, setEditing] = useState<DocumentEdit | null>(null);
  const [detailId, setDetailId] = useState<number | null>(null);
  const [exportError, setExportError] = useState<string | null>(null);
  const act = useAction(state.reload);
  const set = (patch: Partial<DocumentRequest>) => setEditing((current) => (current ? { ...current, form: { ...current.form, ...patch } } : current));

  const open = (doc?: DocumentDto) => {
    act.setError(null);
    setEditing(doc ? { id: doc.id, form: { docCode: doc.docCode, title: doc.title, docType: doc.docType, classification: doc.classification, owner: doc.owner ?? '', description: doc.description ?? '', reviewIntervalMonths: doc.reviewIntervalMonths } } : { id: null, form: blank });
  };
  const save = async () => {
    if (!editing) return;
    const { id, form } = editing;
    if (await act.run(() => (id ? ismsApi.updateDocument(id, form) : ismsApi.createDocument(form)))) setEditing(null);
  };
  const remove = async (doc: DocumentDto) => {
    if (window.confirm(`Delete document ${doc.docCode}?`)) await act.run(() => ismsApi.deleteDocument(doc.id));
  };

  return (
    <IsmsPage title="Policies & Documents" subtitle="Clauses 5.2 and 7.5"
      actions={<>
        <button className="btn btn-outline-secondary btn-sm" onClick={() => ismsApi.exportDocuments().then(() => setExportError(null)).catch((e) => setExportError(errorMessage(e)))}><i className="bi bi-file-earmark-excel me-1"></i>Export .xlsx</button>
        <button className="btn btn-primary btn-sm" onClick={() => open()}><i className="bi bi-plus-lg me-1"></i>New document</button>
      </>}>
      <DocumentFilters status={status} docType={docType} search={search}
        onStatus={(value) => { setStatus(value); setPage(0); }} onDocType={(value) => { setDocType(value); setPage(0); }} onSearch={setSearch} />
      <LoadState state={state} />
      <Flash error={editing || detailId ? exportError : act.error || exportError} onClose={() => { setExportError(null); act.setError(null); }} />
      {state.data && (
        <>
          <DocumentTable documents={state.data.items} onOpen={(doc) => setDetailId(doc.id)} onDelete={remove} />
          <Pager page={page} size={SIZE} total={state.data.total} onPage={setPage} />
        </>
      )}
      {detailId !== null && <DetailModal id={detailId} onClose={() => setDetailId(null)} onChanged={state.reload} onEdit={(doc) => { setDetailId(null); open(doc); }} />}
      {editing && <DocumentEditModal editing={editing} set={set} error={act.error} busy={act.busy} onSave={save} onClose={() => setEditing(null)} />}
    </IsmsPage>
  );
};

export default IsmsDocuments;
