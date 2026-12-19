import React, { useEffect, useState } from 'react';
import { formatServerDate } from '../utils/dateUtils';
import {
  createGithubIdentityLink,
  deleteGithubIdentityLink,
  getGithubIdentityLinks,
  uploadGithubIdentityLinksCsv,
} from '../services/githubReposService';
import { importSummaryText, validateIdentityForm, type GithubIdentityLink } from '../utils/githubOwners';
import { useClientHasRole } from '../utils/useClientAuth';
import Pagination from './Pagination';

const PAGE_SIZE = 50;

interface IdentityForm {
  instance: string;
  login: string;
  email: string;
}

/** Add form plus the CSV upload button. */
const IdentityAddForm: React.FC<{
  form: IdentityForm;
  saving: boolean;
  uploading: boolean;
  onChange: (form: IdentityForm) => void;
  onSubmit: (event: React.FormEvent) => void;
  onUpload: (event: React.ChangeEvent<HTMLInputElement>) => void;
}> = ({ form, saving, uploading, onChange, onSubmit, onUpload }) => (
  <form className="row g-2 mb-3" onSubmit={onSubmit}>
    <div className="col-md-3">
      <input className="form-control" aria-label="Instance" value={form.instance} onChange={(e) => onChange({ ...form, instance: e.target.value })} placeholder="github.com" />
    </div>
    <div className="col-md-3">
      <input className="form-control" aria-label="GitHub login" value={form.login} onChange={(e) => onChange({ ...form, login: e.target.value })} placeholder="GitHub login" />
    </div>
    <div className="col-md-3">
      <input className="form-control" aria-label="E-mail" type="email" value={form.email} onChange={(e) => onChange({ ...form, email: e.target.value })} placeholder="name@corp.example" />
    </div>
    <div className="col-auto">
      <button className="btn btn-primary" type="submit" disabled={saving}>Add link</button>
    </div>
    <div className="col-auto">
      <label className="btn btn-outline-secondary mb-0" title="CSV with the columns instance,login,email">
        {uploading ? <span className="spinner-border spinner-border-sm"></span> : <><i className="bi bi-upload me-1"></i>CSV upload</>}
        <input type="file" accept=".csv" hidden onChange={onUpload} disabled={uploading} />
      </label>
    </div>
  </form>
);

/** The links of one page with a remove button each. */
const IdentityTable: React.FC<{ links: GithubIdentityLink[]; onRemove: (link: GithubIdentityLink) => void }> = ({ links, onRemove }) => (
  <table className="table table-striped table-hover align-middle">
    <thead>
      <tr><th>Instance</th><th>Login</th><th>E-mail</th><th>Source</th><th>Updated</th><th></th></tr>
    </thead>
    <tbody>
      {links.length === 0 && <tr><td colSpan={6} className="text-muted">No identity links yet.</td></tr>}
      {links.map((link) => (
        <tr key={link.linkId}>
          <td>{link.instance}</td>
          <td>{link.login}</td>
          <td>{link.email}</td>
          <td><span className="badge bg-light text-dark border">{link.source}</span></td>
          <td className="small text-muted">{formatServerDate(link.updatedAt, undefined, '—')}</td>
          <td className="text-end">
            <button className="btn btn-outline-danger btn-sm" onClick={() => onRemove(link)} title="Remove this link">
              <i className="bi bi-trash"></i>
            </button>
          </td>
        </tr>
      ))}
    </tbody>
  </table>
);

/** Page state, loading and the three mutations (add, remove, CSV) of the identity link list. */
function useIdentityLinks(enabled: boolean) {
  const [links, setLinks] = useState<GithubIdentityLink[]>([]);
  const [page, setPage] = useState(0);
  const [totalPages, setTotalPages] = useState(0);
  const [totalElements, setTotalElements] = useState(0);
  const [search, setSearch] = useState('');
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [info, setInfo] = useState<string | null>(null);

  const load = (targetPage: number, term: string) => {
    setLoading(true);
    getGithubIdentityLinks(targetPage, PAGE_SIZE, term)
      .then((data) => {
        setLinks(data.content);
        setTotalPages(data.totalPages);
        setTotalElements(data.totalElements);
        setError(null);
      })
      .catch((err) => setError(err instanceof Error ? err.message : 'Failed to load identity links'))
      .finally(() => setLoading(false));
  };

  useEffect(() => {
    if (enabled) load(page, search);
  }, [enabled, page]);

  /** Runs a mutation, reports its outcome and shows the first page again. */
  const mutate = async (action: () => Promise<string | null>, failure: string) => {
    setError(null);
    try {
      const message = await action();
      if (message) setInfo(message);
      setPage(0);
      load(0, search);
    } catch (err) {
      setError(err instanceof Error ? err.message : failure);
    }
  };

  return { links, page, setPage, totalPages, totalElements, search, setSearch, loading, error, setError, info, load, mutate };
}

/** The add form, the CSV upload and the removal, each reported through the list state's [mutate]. */
function useIdentityActions(state: ReturnType<typeof useIdentityLinks>) {
  const [form, setForm] = useState<IdentityForm>({ instance: 'github.com', login: '', email: '' });
  const [saving, setSaving] = useState(false);
  const [uploading, setUploading] = useState(false);

  const add = async (event: React.FormEvent) => {
    event.preventDefault();
    const problem = validateIdentityForm(form);
    if (problem) return state.setError(problem);
    setSaving(true);
    await state.mutate(async () => {
      await createGithubIdentityLink({ instance: form.instance.trim(), login: form.login.trim(), email: form.email.trim() });
      setForm({ ...form, login: '', email: '' });
      return `Linked ${form.login.trim()} to ${form.email.trim()}.`;
    }, 'Failed to save the identity link');
    setSaving(false);
  };

  const upload = async (event: React.ChangeEvent<HTMLInputElement>) => {
    const file = event.target.files?.[0];
    event.target.value = '';
    if (!file) return;
    setUploading(true);
    await state.mutate(async () => importSummaryText(await uploadGithubIdentityLinksCsv(file)), 'CSV upload failed');
    setUploading(false);
  };

  const remove = (link: GithubIdentityLink) => {
    if (!window.confirm(`Remove the ${link.source} link of ${link.login}?`)) return;
    state.mutate(async () => {
      await deleteGithubIdentityLink(link.linkId);
      return null;
    }, 'Failed to delete the identity link');
  };
  return { form, setForm, saving, uploading, add, upload, remove };
}

/**
 * Vulnerability Management → GitHub → "Identity links" tab: which verified address belongs to a GitHub
 * login. Links come from GitHub sign-in (OAUTH), signed commits and SCIM automatically; admins add
 * MANUAL links here one by one or as a CSV (instance,login,email). ADMIN only, like the endpoints.
 */
const GithubIdentityLinks: React.FC = () => {
  const isAdmin = useClientHasRole('ADMIN');
  const state = useIdentityLinks(isAdmin);
  const actions = useIdentityActions(state);

  if (!isAdmin) {
    return <div className="container-fluid"><div className="alert alert-warning">Identity links are managed by administrators.</div></div>;
  }

  return (
    <div className="container-fluid pb-4">
      <p className="text-muted">
        A GitHub login becomes an owner address only through a verified link. Automatic sources: GitHub sign-in to SecMan, SCIM
        and signature-verified commits. Add the rest here.
      </p>
      {state.error && <div className="alert alert-danger" role="alert">{state.error}</div>}
      {state.info && <div className="alert alert-success" role="status">{state.info}</div>}
      <IdentityAddForm form={actions.form} saving={actions.saving} uploading={actions.uploading} onChange={actions.setForm} onSubmit={actions.add} onUpload={actions.upload} />
      <div className="input-group mb-3" style={{ maxWidth: '24rem' }}>
        <input
          className="form-control" aria-label="Search" placeholder="Search login or e-mail" value={state.search}
          onChange={(e) => state.setSearch(e.target.value)}
          onKeyDown={(e) => e.key === 'Enter' && (state.setPage(0), state.load(0, state.search))}
        />
        <button className="btn btn-outline-secondary" onClick={() => (state.setPage(0), state.load(0, state.search))}>Search</button>
      </div>
      <div className="card">
        <div className="card-body">
          <h5 className="card-title">Identity links ({state.totalElements})</h5>
          {state.loading ? <div className="py-3"><span className="spinner-border spinner-border-sm me-2"></span>Loading...</div> : <IdentityTable links={state.links} onRemove={actions.remove} />}
          <Pagination currentPage={state.page} totalPages={state.totalPages} totalElements={state.totalElements} pageSize={PAGE_SIZE} onPageChange={state.setPage} />
        </div>
      </div>
    </div>
  );
};

export default GithubIdentityLinks;
