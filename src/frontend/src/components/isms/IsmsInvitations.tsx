import React from 'react';
import { ismsApi } from '../../services/ismsService';
import type { MyInvitationDto } from '../../services/ismsService';
import { useLoad } from './IsmsShared';

/** One invitation row linking to the review; the link carries only the numeric id. */
const InvitationRow = ({ invitation }: { invitation: MyInvitationDto }) => (
  <li>
    <a href={`/isms/management-reviews?review=${encodeURIComponent(String(invitation.reviewId))}`}>{invitation.title}</a>
    {invitation.reviewDate && <span className="text-muted"> ({invitation.reviewDate})</span>}
    {invitation.responseDueDate && <span className="text-muted">, respond by {invitation.responseDueDate}</span>}
    {invitation.decision ? <span className="badge bg-success ms-2">Answered</span> : <span className="badge bg-warning text-dark ms-2">Response pending</span>}
  </li>
);

/** Dashboard banner for management reviews the caller was invited to; hidden when empty or when the call fails (403 included). */
export function PendingInvitations() {
  const state = useLoad(() => ismsApi.myReviewInvitations(), []);
  const items = state.data ?? [];
  if (state.error || state.forbidden || items.length === 0) return null;
  return (
    <div className="alert alert-info py-2" role="status">
      <div className="fw-semibold"><i className="bi bi-envelope-open me-2"></i>Your pending review invitations</div>
      <ul className="mb-0 small">{items.map((invitation) => <InvitationRow key={invitation.reviewId} invitation={invitation} />)}</ul>
    </div>
  );
}
