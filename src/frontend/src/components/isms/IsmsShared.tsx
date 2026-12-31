import React, { useCallback, useEffect, useRef, useState } from 'react';
import { hasRole } from '../../utils/auth';
import { ISMS_ROLES } from './ismsNav';
import { IsmsApiError, isForbidden, ismsApi } from '../../services/ismsService';
import { addPerson, badgeClass, humanize, isEmail, ownerOptions, splitPeople } from './ismsLogic';

/** Message for any thrown value; never logs (403 is an expected answer for non-ISMS users). */
export const errorMessage = (e: unknown, fallback = 'Something went wrong'): string =>
  e instanceof IsmsApiError || e instanceof Error ? e.message : fallback;

/**
 * Page frame: title, access gate and a shared error slot. The role check reads
 * sessionStorage like the sidebar; the backend remains the real boundary.
 */
export function IsmsPage({
  title, subtitle, actions, children, embedded, roles = ISMS_ROLES,
  denied = 'Access denied. The ISMS workspace requires the ADMIN, SECCHAMPION or ISMS_MANAGER role.',
}: {
  title: string; subtitle?: string; actions?: React.ReactNode; children: React.ReactNode; embedded?: boolean;
  roles?: readonly string[]; denied?: string;
}) {
  const [allowed, setAllowed] = useState<boolean | null>(null);
  useEffect(() => {
    const check = () => setAllowed(hasRole([...roles]));
    check();
    window.addEventListener('userLoaded', check);
    return () => window.removeEventListener('userLoaded', check);
  }, []);

  return (
    <div className={embedded ? '' : 'container-fluid py-3'}>
      <div className="d-flex flex-wrap align-items-start justify-content-between mb-3 gap-2">
        <div>
          {embedded ? <h5 className="mb-0">{title}</h5> : <h2 className="mb-0">{title}</h2>}
          {subtitle && <div className="text-muted small">{subtitle}</div>}
        </div>
        {allowed && <div className="d-flex gap-2">{actions}</div>}
      </div>
      {allowed === null && <div className="text-muted">Loading...</div>}
      {allowed === false && (
        <div className="alert alert-danger" role="alert">
          {denied}
        </div>
      )}
      {allowed && children}
    </div>
  );
}

/** State bag returned by `useLoad`; `forbidden` is kept apart from `error` because 403 is an expected answer. */
export interface Loaded<T> {
  data: T | null;
  loading: boolean;
  error: string | null;
  forbidden: boolean;
  reload: () => void;
}

/** Loads on mount and whenever `deps` change; stale responses are dropped. */
export function useLoad<T>(fn: () => Promise<T>, deps: unknown[]): Loaded<T> {
  const [data, setData] = useState<T | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [forbidden, setForbidden] = useState(false);
  const [tick, setTick] = useState(0);
  const seq = useRef(0);
  useEffect(() => {
    const mine = ++seq.current;
    setLoading(true);
    fn().then((d) => {
      if (mine !== seq.current) return;
      setData(d); setError(null); setForbidden(false);
    }).catch((e) => {
      if (mine !== seq.current) return;
      if (isForbidden(e)) setForbidden(true);
      else setError(errorMessage(e));
    }).finally(() => { if (mine === seq.current) setLoading(false); });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [...deps, tick]);
  const reload = useCallback(() => setTick((t) => t + 1), []);
  return { data, loading, error, forbidden, reload };
}

/** Renders the loading, error or access-denied notice for a `useLoad` result, or nothing once data is present. */
export function LoadState({ state }: { state: Loaded<unknown> }) {
  if (state.forbidden) return <div className="alert alert-danger">Access denied.</div>;
  if (state.error) return <div className="alert alert-warning">{state.error}</div>;
  if (state.loading && state.data === null) return <div className="text-muted">Loading...</div>;
  return null;
}

/** Dismissible success/error banner; error wins when both are set. */
export function Flash({ error, success, onClose }: { error?: string | null; success?: string | null; onClose?: () => void }) {
  if (!error && !success) return null;
  return (
    <div className={`alert ${error ? 'alert-danger' : 'alert-success'} alert-dismissible`} role="alert">
      {error || success}
      {onClose && <button type="button" className="btn-close" aria-label="Close" onClick={onClose}></button>}
    </div>
  );
}

/** Coloured, humanised badge for a status value; renders nothing for empty input. */
export function StatusBadge({ value, className = '' }: { value: string | null | undefined; className?: string }) {
  if (!value) return null;
  return <span className={`badge ${badgeClass(value)} ${className}`}>{humanize(value)}</span>;
}

export const OverdueBadge = () => <span className="badge bg-danger ms-1">Overdue</span>;

/** Bootstrap modal without the JS plugin; closes on Escape and shows its own backdrop. */
export function Modal({ title, onClose, children, footer, size = '' }: {
  title: string; onClose: () => void; children: React.ReactNode; footer?: React.ReactNode; size?: '' | 'lg' | 'xl';
}) {
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') onClose(); };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [onClose]);
  return (
    <>
      <div className="modal d-block" tabIndex={-1} role="dialog" aria-modal="true">
        <div className={`modal-dialog modal-dialog-scrollable ${size ? `modal-${size}` : ''}`}>
          <div className="modal-content">
            <div className="modal-header">
              <h5 className="modal-title">{title}</h5>
              <button type="button" className="btn-close" aria-label="Close" onClick={onClose}></button>
            </div>
            <div className="modal-body">{children}</div>
            {footer && <div className="modal-footer">{footer}</div>}
          </div>
        </div>
      </div>
      <div className="modal-backdrop show"></div>
    </>
  );
}

/** Save/Cancel footer shared by every edit modal. */
export function FormFooter({ onCancel, onSave, saving, saveLabel = 'Save', disabled }: {
  onCancel: () => void; onSave: () => void; saving: boolean; saveLabel?: string; disabled?: boolean;
}) {
  return (
    <>
      <button className="btn btn-outline-secondary" onClick={onCancel} disabled={saving}>Cancel</button>
      <button className="btn btn-primary" onClick={onSave} disabled={saving || disabled}>
        {saving ? 'Saving...' : saveLabel}
      </button>
    </>
  );
}

/** Labelled form row; `help` is the mouse-over explanation, `hint` is always-visible text. */
export function Field({ label, children, help, hint, className = 'mb-3' }: {
  label: string; children: React.ReactNode; help: string; hint?: string; className?: string;
}) {
  return (
    <div className={className} title={help}>
      <label className="form-label fw-semibold small mb-1">{label}<i className="bi bi-info-circle ms-1 text-muted" aria-hidden="true"></i></label>
      {children}
      {hint && <div className="form-text">{hint}</div>}
    </div>
  );
}

/** Select over a closed set of enum strings; `allowEmpty` adds a catch-all option with value ''. */
export function SelectInput<T extends string>({ value, onChange, options, allowEmpty, emptyLabel = 'Any', disabled, title }: {
  value: T | ''; onChange: (v: T | '') => void; options: readonly T[]; allowEmpty?: boolean; emptyLabel?: string; disabled?: boolean; title?: string;
}) {
  return (
    <select className="form-select form-select-sm" value={value} disabled={disabled} title={title} onChange={(e) => onChange(e.target.value as T | '')}>
      {allowEmpty && <option value="">{emptyLabel}</option>}
      {options.map((o) => <option key={o} value={o}>{humanize(o)}</option>)}
    </select>
  );
}

const BY_EMAIL = '__email__';

/**
 * One person: a SecMan user from the list, or an email address for anyone else. The stored value
 * is the username or the address; `fromList` tells a finished pick from typing.
 */
export function PersonSelect({ label, value, onChange }: {
  label: string; value: string | null; onChange: (person: string, fromList: boolean) => void;
}) {
  const users = useLoad(() => ismsApi.listUsers(), []);
  const [typing, setTyping] = useState(false);
  const current = value ?? '';
  const byEmail = typing || (current.includes('@') && !(users.data ?? []).includes(current));
  const pick = (choice: string) => {
    setTyping(choice === BY_EMAIL);
    onChange(choice === BY_EMAIL ? '' : choice, choice !== BY_EMAIL);
  };
  return (
    <>
      <select className="form-select form-select-sm" aria-label={label} value={byEmail ? BY_EMAIL : current} onChange={(e) => pick(e.target.value)}>
        <option value="">Not assigned</option>
        <option value={BY_EMAIL}>Enter an email address...</option>
        {ownerOptions(users.data ?? [], byEmail ? '' : current).map((name) => <option key={name} value={name}>{name}</option>)}
      </select>
      {byEmail && (
        <input type="email" className={`form-control form-control-sm mt-1 ${current && !isEmail(current) ? 'is-invalid' : ''}`}
          aria-label={`${label} email`} title="Email address of someone without a SecMan account." placeholder="name@example.com"
          value={current} onChange={(e) => { setTyping(true); onChange(e.target.value, false); }} />
      )}
      {users.error && <div className="form-text text-danger">{users.error}</div>}
    </>
  );
}

/** Several people, stored comma separated: a list pick adds at once, a typed address with "Add". */
export function PeopleSelect({ label, value, onChange, disabled }: {
  label: string; value: string | null; onChange: (people: string) => void; disabled?: boolean;
}) {
  const [draft, setDraft] = useState('');
  const [round, setRound] = useState(0);
  const people = splitPeople(value);
  const add = (person: string) => {
    onChange(addPerson(value, person));
    setDraft('');
    setRound((n) => n + 1);
  };
  return (
    <>
      <div>
        {people.map((name) => (
          <span key={name} className="badge bg-light text-dark border me-1 mb-1">
            {name}
            {!disabled && (
              <button type="button" className="btn-close ms-1" style={{ fontSize: '0.5rem' }} aria-label={`Remove ${name}`}
                onClick={() => onChange(people.filter((other) => other !== name).join(', '))}></button>
            )}
          </span>
        ))}
        {people.length === 0 && disabled && <span className="text-muted small">None</span>}
      </div>
      {!disabled && <PersonSelect key={round} label={label} value={draft} onChange={(person, fromList) => (fromList && person ? add(person) : setDraft(person))} />}
      {!disabled && isEmail(draft) && <button type="button" className="btn btn-outline-primary btn-sm mt-1" onClick={() => add(draft)}>Add</button>}
    </>
  );
}

/** Previous/next control for zero-based pages; `total` is the item count across all pages. */
export function Pager({ page, size, total, onPage }: { page: number; size: number; total: number; onPage: (p: number) => void }) {
  const pages = Math.max(1, Math.ceil(total / size));
  return (
    <div className="d-flex align-items-center justify-content-between mt-2 small text-muted">
      <span>{total} item{total === 1 ? '' : 's'}</span>
      <div className="btn-group btn-group-sm">
        <button className="btn btn-outline-secondary" disabled={page <= 0} onClick={() => onPage(page - 1)}>Previous</button>
        <span className="btn btn-outline-secondary disabled">Page {page + 1} / {pages}</span>
        <button className="btn btn-outline-secondary" disabled={page + 1 >= pages} onClick={() => onPage(page + 1)}>Next</button>
      </div>
    </div>
  );
}

/** Edit/delete icon buttons; a button is shown only when its handler is passed. */
export function RowActions({ onEdit, onDelete, extra }: { onEdit?: () => void; onDelete?: () => void; extra?: React.ReactNode }) {
  return (
    <div className="btn-group btn-group-sm">
      {extra}
      {onEdit && <button className="btn btn-outline-primary" title="Edit" aria-label="Edit" onClick={onEdit}><i className="bi bi-pencil"></i></button>}
      {onDelete && <button className="btn btn-outline-danger" title="Delete" aria-label="Delete" onClick={onDelete}><i className="bi bi-trash"></i></button>}
    </div>
  );
}

/** Runs an async mutation, surfacing the backend message; returns true on success. */
export function useAction(onDone?: () => void) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const run = useCallback(async (fn: () => Promise<unknown>): Promise<boolean> => {
    setBusy(true); setError(null);
    try { await fn(); onDone?.(); return true; }
    catch (e) { setError(errorMessage(e)); return false; }
    finally { setBusy(false); }
  }, [onDone]);
  return { busy, error, setError, run };
}

export const emptyToNull = (v: string): string | null => (v.trim() === '' ? null : v);
export const numOrNull = (v: string): number | null => (v.trim() === '' || Number.isNaN(Number(v)) ? null : Number(v));

/** Generic search-and-pick multi select for link pickers. */
export function MultiPicker({ label, help, options, selected, onChange, loading }: {
  label: string; help: string; options: Array<{ id: number; label: string }>; selected: number[]; onChange: (ids: number[]) => void; loading?: boolean;
}) {
  const [q, setQ] = useState('');
  const known = new Map(options.map((o) => [o.id, o.label]));
  const shown = options.filter((o) => !selected.includes(o.id) && o.label.toLowerCase().includes(q.toLowerCase())).slice(0, 8);
  return (
    <Field label={label} help={help}>
      <div className="mb-1">
        {selected.map((id) => (
          <span key={id} className="badge bg-light text-dark border me-1 mb-1">
            {known.get(id) ?? `#${id}`}
            <button type="button" className="btn-close btn-close-sm ms-1" style={{ fontSize: '0.5rem' }} aria-label="Remove" onClick={() => onChange(selected.filter((s) => s !== id))}></button>
          </span>
        ))}
      </div>
      <input className="form-control form-control-sm" placeholder={loading ? 'Loading...' : 'Search to add'} value={q} onChange={(e) => setQ(e.target.value)} />
      {q && (
        <ul className="list-group list-group-flush border mt-1">
          {shown.length === 0 && <li className="list-group-item small text-muted">No matches</li>}
          {shown.map((o) => (
            <li key={o.id} className="list-group-item list-group-item-action small py-1" style={{ cursor: 'pointer' }} onClick={() => { onChange([...selected, o.id]); setQ(''); }}>
              {o.label}
            </li>
          ))}
        </ul>
      )}
    </Field>
  );
}
