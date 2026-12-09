import React from 'react';
import { ismsApi } from '../../services/ismsService';
import type { DashboardDto } from '../../services/ismsService';
import { IsmsPage, LoadState, StatusBadge, useLoad } from './IsmsShared';
import { PendingInvitations } from './IsmsInvitations';
import { clampPercent, formatPercent } from './ismsLogic';

/** Clickable summary tile linking to a module page. */
function Card({ href, icon, title, help, children }: { href: string; icon: string; title: string; help: string; children: React.ReactNode }) {
  return (
    <div className="col-md-6 col-xl-4 mb-3">
      <a href={href} className="text-decoration-none text-reset">
        <div className="card h-100 shadow-sm" title={help}>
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
const Stat = ({ label, value, help, warn }: { label: string; value: React.ReactNode; help: string; warn?: boolean }) => (
  <div className="d-flex justify-content-between small" title={help}>
    <span>{label}</span>
    <strong className={warn ? 'text-danger' : ''}>{value}</strong>
  </div>
);

type Dashboard = DashboardDto;

/** Scope, SoA, documents and corrective-action cards. */
function ComplianceCards({ dashboard: d }: { dashboard: Dashboard }) {
  return (
    <>
      <Card href="/isms/context" icon="bi-bullseye" title="Scope"
        help="Clause 4.3. Missing: no scope recorded yet. Draft: saved but not approved. Any change to an approved scope makes it a draft again.">
        <StatusBadge value={d.scope.status} />
        <div className="small text-muted mt-2">{d.scope.approvedAt ? `Approved ${d.scope.approvedAt.slice(0, 10)}` : 'Not approved'}</div>
      </Card>
      <Card href="/isms/soa" icon="bi-journal-check" title="Statement of Applicability"
        help="Which of the Annex A controls apply to you and how far each is implemented.">
        <div className="fs-4" title="Implemented controls as a share of applicable controls. Partial ones do not count.">{formatPercent(d.soa.implementationPercent)}</div>
        <div className="progress mb-2" style={{ height: '8px' }}>
          <div className="progress-bar bg-success" style={{ width: `${clampPercent(d.soa.implementationPercent)}%` }}></div>
        </div>
        <Stat help="Controls that apply, out of all Annex A controls." label="Applicable / total" value={`${d.soa.applicable} / ${d.soa.total}`} />
        <Stat help="Applicable controls marked Implemented." label="Implemented" value={d.soa.implemented} />
        <Stat help="The other applicable controls, by implementation status." label="Partial / planned / not started" value={`${d.soa.partial} / ${d.soa.planned} / ${d.soa.notStarted}`} />
      </Card>
      <Card href="/isms/documents" icon="bi-file-earmark-text" title="Documents"
        help="Controlled policies, procedures and records, by lifecycle status.">
        <Stat help="All documents, including retired ones." label="Total" value={d.documents.total} />
        <Stat help="Documents currently approved." label="Approved" value={d.documents.approved} />
        <Stat help="Drafts being written, and documents waiting for approval by someone other than the submitter." label="Draft / in review" value={`${d.documents.draft} / ${d.documents.inReview}`} />
        <Stat help="Approved documents whose next review date has passed." label="Review overdue" value={d.documents.reviewOverdue} warn={d.documents.reviewOverdue > 0} />
      </Card>
      <Card href="/isms/corrective-actions" icon="bi-arrow-repeat" title="Corrective actions"
        help="Clause 10. Nonconformities and improvements that are being worked on.">
        <Stat help="Actions in any status except Closed." label="Open" value={d.correctiveActions.open} />
        <Stat help="Open actions whose due date has passed." label="Overdue" value={d.correctiveActions.overdue} warn={d.correctiveActions.overdue > 0} />
        <Stat help="Open actions with severity Major." label="Major open" value={d.correctiveActions.majorOpen} warn={d.correctiveActions.majorOpen > 0} />
      </Card>
    </>
  );
}

/** Audit, objective, awareness, risk-treatment and management-review cards. */
function PerformanceCards({ dashboard: d }: { dashboard: Dashboard }) {
  return (
    <>
      <Card href="/isms/audits" icon="bi-clipboard-check" title="Internal audits"
        help="Clause 9.2. Audits by status.">
        <Stat help="Audits not started yet, and audits under way." label="Planned / in progress" value={`${d.audits.planned} / ${d.audits.inProgress}`} />
        <Stat help="Audits with a recorded conclusion, and audits that are finished." label="Reported / closed" value={`${d.audits.reported} / ${d.audits.closed}`} />
        <div className="small mt-2 text-muted">
          {d.audits.nextPlanned ? `Next: ${d.audits.nextPlanned.title} (${d.audits.nextPlanned.plannedStart})` : 'No audit planned'}
        </div>
      </Card>
      <Card href="/isms/objectives" icon="bi-flag" title="Security objectives"
        help="Clause 6.2. Each objective compares a measured value with its target.">
        <Stat help="The measured value meets the target." label="On track" value={d.objectives.onTrack} />
        <Stat help="The measured value misses the target." label="Off track" value={d.objectives.offTrack} warn={d.objectives.offTrack > 0} />
        <Stat help="Nothing has been measured yet." label="No data" value={d.objectives.noData} />
      </Card>
      <Card href="/isms/awareness" icon="bi-mortarboard" title="Awareness"
        help="Clause 7. Training, campaigns, phishing simulations and briefings.">
        <div className="fs-4" title="Average participant completion over activities that have a target number.">{formatPercent(d.awareness.averageCompletionPercent)}</div>
        <div className="progress mb-2" style={{ height: '8px' }}>
          <div className="progress-bar" style={{ width: `${clampPercent(d.awareness.averageCompletionPercent)}%` }}></div>
        </div>
        <Stat help="Activities with a completion date, out of all activities." label="Completed / total" value={`${d.awareness.completed} / ${d.awareness.total}`} />
      </Card>
      <Card href="/isms/risk-treatment" icon="bi-shield-exclamation" title="Risk treatment"
        help="Clause 6.1.3. Plans for handling assessed risks.">
        <Stat help="Treatments that are planned or in progress." label="Open" value={d.riskTreatments.open} />
        <Stat help="Open treatments whose due date has passed." label="Overdue" value={d.riskTreatments.overdue} warn={d.riskTreatments.overdue > 0} />
        <Stat help="Treatments with option Accept that have no recorded risk acceptance yet." label="Pending acceptance" value={d.riskTreatments.pendingAcceptance} />
      </Card>
      <Card href="/isms/management-reviews" icon="bi-people" title="Management review"
        help="Clause 9.3. Date of the most recent finalised review. Drafts do not count.">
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
      actions={<a className="btn btn-primary btn-sm" href="/isms/auditor-export" title="Download a ZIP for auditors: registers, document files, final review minutes and checksums."><i className="bi bi-file-earmark-zip me-1"></i>Auditor export</a>}>
      <PendingInvitations />
      <LoadState state={state} />
      {dashboard && (
        <>
          {dashboard.overdueItems > 0 && (
            <div className="alert alert-warning py-2" title="Overdue document reviews, corrective actions and risk treatments added together."><i className="bi bi-exclamation-triangle me-2"></i>{dashboard.overdueItems} overdue item{dashboard.overdueItems === 1 ? '' : 's'} need attention.</div>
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
