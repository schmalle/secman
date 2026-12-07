import React from 'react';
import { ismsApi } from '../../services/ismsService';
import type { DashboardDto } from '../../services/ismsService';
import { IsmsPage, LoadState, StatusBadge, useLoad } from './IsmsShared';
import { PendingInvitations } from './IsmsInvitations';
import { clampPercent, formatPercent } from './ismsLogic';

/** Clickable summary tile linking to a module page. */
function Card({ href, icon, title, children }: { href: string; icon: string; title: string; children: React.ReactNode }) {
  return (
    <div className="col-md-6 col-xl-4 mb-3">
      <a href={href} className="text-decoration-none text-reset">
        <div className="card h-100 shadow-sm">
          <div className="card-body">
            <h6 className="card-title text-muted text-uppercase small"><i className={`bi ${icon} me-2`}></i>{title}</h6>
            {children}
          </div>
        </div>
      </a>
    </div>
  );
}

/** Label/value row inside a card; `warn` paints the value red. */
const Stat = ({ label, value, warn }: { label: string; value: React.ReactNode; warn?: boolean }) => (
  <div className="d-flex justify-content-between small">
    <span>{label}</span>
    <strong className={warn ? 'text-danger' : ''}>{value}</strong>
  </div>
);

type Dashboard = DashboardDto;

/** Scope, SoA, documents and corrective-action cards. */
function ComplianceCards({ dashboard: d }: { dashboard: Dashboard }) {
  return (
    <>
      <Card href="/isms/context" icon="bi-bullseye" title="Scope">
        <StatusBadge value={d.scope.status} />
        <div className="small text-muted mt-2">{d.scope.approvedAt ? `Approved ${d.scope.approvedAt.slice(0, 10)}` : 'Not approved'}</div>
      </Card>
      <Card href="/isms/soa" icon="bi-journal-check" title="Statement of Applicability">
        <div className="fs-4">{formatPercent(d.soa.implementationPercent)}</div>
        <div className="progress mb-2" style={{ height: '8px' }}>
          <div className="progress-bar bg-success" style={{ width: `${clampPercent(d.soa.implementationPercent)}%` }}></div>
        </div>
        <Stat label="Applicable / total" value={`${d.soa.applicable} / ${d.soa.total}`} />
        <Stat label="Implemented" value={d.soa.implemented} />
        <Stat label="Partial / planned / not started" value={`${d.soa.partial} / ${d.soa.planned} / ${d.soa.notStarted}`} />
      </Card>
      <Card href="/isms/documents" icon="bi-file-earmark-text" title="Documents">
        <Stat label="Total" value={d.documents.total} />
        <Stat label="Approved" value={d.documents.approved} />
        <Stat label="Draft / in review" value={`${d.documents.draft} / ${d.documents.inReview}`} />
        <Stat label="Review overdue" value={d.documents.reviewOverdue} warn={d.documents.reviewOverdue > 0} />
      </Card>
      <Card href="/isms/corrective-actions" icon="bi-arrow-repeat" title="Corrective actions">
        <Stat label="Open" value={d.correctiveActions.open} />
        <Stat label="Overdue" value={d.correctiveActions.overdue} warn={d.correctiveActions.overdue > 0} />
        <Stat label="Major open" value={d.correctiveActions.majorOpen} warn={d.correctiveActions.majorOpen > 0} />
      </Card>
    </>
  );
}

/** Audit, objective, awareness, risk-treatment and management-review cards. */
function PerformanceCards({ dashboard: d }: { dashboard: Dashboard }) {
  return (
    <>
      <Card href="/isms/audits" icon="bi-clipboard-check" title="Internal audits">
        <Stat label="Planned / in progress" value={`${d.audits.planned} / ${d.audits.inProgress}`} />
        <Stat label="Reported / closed" value={`${d.audits.reported} / ${d.audits.closed}`} />
        <div className="small mt-2 text-muted">
          {d.audits.nextPlanned ? `Next: ${d.audits.nextPlanned.title} (${d.audits.nextPlanned.plannedStart})` : 'No audit planned'}
        </div>
      </Card>
      <Card href="/isms/objectives" icon="bi-flag" title="Security objectives">
        <Stat label="On track" value={d.objectives.onTrack} />
        <Stat label="Off track" value={d.objectives.offTrack} warn={d.objectives.offTrack > 0} />
        <Stat label="No data" value={d.objectives.noData} />
      </Card>
      <Card href="/isms/awareness" icon="bi-mortarboard" title="Awareness">
        <div className="fs-4">{formatPercent(d.awareness.averageCompletionPercent)}</div>
        <div className="progress mb-2" style={{ height: '8px' }}>
          <div className="progress-bar" style={{ width: `${clampPercent(d.awareness.averageCompletionPercent)}%` }}></div>
        </div>
        <Stat label="Completed / total" value={`${d.awareness.completed} / ${d.awareness.total}`} />
      </Card>
      <Card href="/isms/risk-treatment" icon="bi-shield-exclamation" title="Risk treatment">
        <Stat label="Open" value={d.riskTreatments.open} />
        <Stat label="Overdue" value={d.riskTreatments.overdue} warn={d.riskTreatments.overdue > 0} />
        <Stat label="Pending acceptance" value={d.riskTreatments.pendingAcceptance} />
      </Card>
      <Card href="/isms/management-reviews" icon="bi-people" title="Management review">
        <div>{d.lastManagementReview ?? 'No review yet'}</div>
        <div className="small text-muted">Last review date</div>
      </Card>
    </>
  );
}

/** ISMS landing page: one summary card per module, read from the single dashboard endpoint. */
const IsmsDashboard = () => {
  const state = useLoad(() => ismsApi.dashboard(), []);
  const dashboard = state.data;
  return (
    <IsmsPage title="ISMS Dashboard" subtitle="ISO/IEC 27001:2022 status at a glance"
      actions={<a className="btn btn-primary btn-sm" href="/isms/auditor-export"><i className="bi bi-file-earmark-zip me-1"></i>Auditor export</a>}>
      <PendingInvitations />
      <LoadState state={state} />
      {dashboard && (
        <>
          {dashboard.overdueItems > 0 && (
            <div className="alert alert-warning py-2"><i className="bi bi-exclamation-triangle me-2"></i>{dashboard.overdueItems} overdue item{dashboard.overdueItems === 1 ? '' : 's'} need attention.</div>
          )}
          <div className="row">
            <ComplianceCards dashboard={dashboard} />
            <PerformanceCards dashboard={dashboard} />
          </div>
        </>
      )}
    </IsmsPage>
  );
};

export default IsmsDashboard;
