import React, { useEffect, useState } from 'react';
import { formatServerDate } from '../utils/dateUtils';
import { decideGithubRepoContact, getGithubRepoContacts } from '../services/githubReposService';
import {
  availableDecisions,
  confidenceClass,
  contactIdentity,
  contactStatusBadge,
  sourceLabel,
  type GithubRepoContact,
} from '../utils/githubOwners';

interface Props {
  repositoryId: number;
  /** ADMIN, VULN or SECCHAMPION may confirm and reject; the controller enforces the same. */
  canReview: boolean;
  /** Called after a decision so the repository row can refresh its recipients. */
  onDecided: () => void;
}

/** One candidate with its evidence and, for reviewers, the decisions that are still open. */
const ContactRow: React.FC<{
  contact: GithubRepoContact;
  canReview: boolean;
  busy: boolean;
  onDecide: (decision: 'confirm' | 'reject') => void;
}> = ({ contact, canReview, busy, onDecide }) => {
  const status = contactStatusBadge(contact.status);
  return (
    <tr className={contact.current ? '' : 'text-muted'}>
      <td>{contactIdentity(contact)}</td>
      <td>{sourceLabel(contact.source)}</td>
      <td><span className={`badge ${confidenceClass(contact.confidence)}`}>{contact.confidence}</span></td>
      <td className="small">{contact.evidence ?? contact.evidenceKey}</td>
      <td className="small text-nowrap" title={contact.current ? '' : 'Not seen in the latest discovery; it no longer counts as a recipient'}>
        {formatServerDate(contact.lastSeenAt, undefined, '—')}
      </td>
      <td>
        <span className={`badge ${status.className}`}>{status.label}</span>
        {contact.decidedBy && <div className="small text-muted">{contact.decidedBy}</div>}
      </td>
      {canReview && (
        <td className="text-nowrap">
          {availableDecisions(contact).map((decision) => (
            <button
              key={decision}
              className={`btn btn-sm me-1 ${decision === 'confirm' ? 'btn-outline-success' : 'btn-outline-danger'}`}
              disabled={busy}
              onClick={() => onDecide(decision)}
            >
              {decision === 'confirm' ? 'Confirm' : 'Reject'}
            </button>
          ))}
        </td>
      )}
    </tr>
  );
};

/** Loads the contacts of a repository and keeps them in step with the decisions taken on them. */
function useRepoContacts(repositoryId: number, onDecided: () => void) {
  const [contacts, setContacts] = useState<GithubRepoContact[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busyId, setBusyId] = useState<number | null>(null);

  useEffect(() => {
    let active = true;
    getGithubRepoContacts(repositoryId)
      .then((rows) => active && setContacts(rows))
      .catch((err) => active && setError(err instanceof Error ? err.message : 'Failed to load the contacts'));
    return () => {
      active = false;
    };
  }, [repositoryId]);

  const decide = async (contact: GithubRepoContact, decision: 'confirm' | 'reject') => {
    setBusyId(contact.contactId);
    setError(null);
    try {
      const updated = await decideGithubRepoContact(repositoryId, contact.contactId, decision);
      setContacts((rows) => (rows ?? []).map((row) => (row.contactId === updated.contactId ? updated : row)));
      onDecided();
    } catch (err) {
      setError(err instanceof Error ? err.message : 'The decision failed');
    } finally {
      setBusyId(null);
    }
  };
  return { contacts, error, busyId, decide };
}

/**
 * The candidate owners of one repository with their evidence, in the expanded repository row. A
 * confirmed candidate counts as authoritative; a rejected one is never suggested again.
 */
const GithubRepoContacts: React.FC<Props> = ({ repositoryId, canReview, onDecided }) => {
  const { contacts, error, busyId, decide } = useRepoContacts(repositoryId, onDecided);
  return (
    <div className="mb-3">
      <h3 className="h6">Owner candidates</h3>
      {error && <div className="text-danger small py-1">{error}</div>}
      {contacts === null && !error && <div className="py-2"><span className="spinner-border spinner-border-sm me-2"></span>Loading...</div>}
      {contacts !== null && contacts.length === 0 && (
        <div className="text-muted small py-1">No candidates yet. Owner discovery has not found any evidence for this repository.</div>
      )}
      {contacts !== null && contacts.length > 0 && (
        <table className="table table-sm table-borderless mb-0">
          <thead>
            <tr className="text-muted small">
              <th>Candidate</th><th>Source</th><th>Confidence</th><th>Evidence</th><th>Seen</th><th>Status</th>
              {canReview && <th></th>}
            </tr>
          </thead>
          <tbody>
            {contacts.map((contact) => (
              <ContactRow key={contact.contactId} contact={contact} canReview={canReview} busy={busyId === contact.contactId} onDecide={(d) => decide(contact, d)} />
            ))}
          </tbody>
        </table>
      )}
    </div>
  );
};

export default GithubRepoContacts;
