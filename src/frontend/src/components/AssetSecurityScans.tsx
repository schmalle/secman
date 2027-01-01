import React, { type ReactNode } from 'react';
import {
  getIntegrationFindings, getIntegrationRuns, getPrivacySummaries, getWebComponents, getWebExposures,
} from '../services/integrationsService';
import { getPqcObservations } from '../services/pqcService';
import { enumLabel, severityClass } from '../services/integrationPresentation';
import { componentCategoryLabel, reachabilityClass } from '../services/webInventoryPresentation';
import { formatEndpoint, statusBadgeClass, statusLabel, verdictBadgeClass, verdictLabel } from '../utils/pqcReadiness';
import {
  assetPqcVerdict, canReadScanDetail, FINDING_SEVERITIES, integrationsLink, pqcEndpointsLink,
} from '../utils/assetSecurityScans';
import { formatServerDate } from '../utils/dateUtils';
import { useClientRoles } from '../utils/useClientAuth';
import { PersonalDataFacts } from './IntegrationPersonalData';
import { useIntegrationLoad } from './useIntegrationLoad';

const SHOWN_COMPONENTS = 5;

function Section({ id, title, loading, error, link, children }: {
  id: string; title: string; loading: boolean; error: string; link?: { href: string; label: string }; children: ReactNode;
}) {
  return <section className="col-12 col-md-6 col-xl-4" aria-labelledby={id}>
    <h3 className="h6" id={id}>{title}</h3>
    {loading && <p className="small text-muted" role="status">Loading {title.toLowerCase()}…</p>}
    {error && <div className="alert alert-warning py-1 px-2 small" role="alert">{title} could not be loaded. {error}</div>}
    {!loading && !error && children}
    {link && <a className="small" href={link.href}>{link.label}</a>}
  </section>;
}

function LatestScans({ assetId }: { assetId: number }) {
  const { data, error, loading } = useIntegrationLoad(() => getIntegrationRuns({ assetId, size: 5 }), `runs|${assetId}`);
  return <Section id="asset-scans-runs" title="Latest scans" loading={loading} error={error}
    link={{ href: integrationsLink('history', assetId), label: 'Scan history' }}>
    {data && (data.content.length ? <ul className="list-unstyled small mb-1">
      {data.content.map(run => <li key={run.id} className="text-break">
        {run.scannerName} · {enumLabel(run.status)} · {formatServerDate(run.completedAt)}
      </li>)}
    </ul> : <p className="small text-muted mb-1">This asset has not been scanned yet.</p>)}
  </Section>;
}

function loadFindingCounts(assetId: number) {
  return Promise.all(FINDING_SEVERITIES.map(async severity => {
    const page = await getIntegrationFindings({ assetId, severity, state: 'OPEN', includeHistorical: true, size: 1 });
    return { severity, count: page.totalElements };
  }));
}

function OpenFindings({ assetId }: { assetId: number }) {
  const { data, error, loading } = useIntegrationLoad(() => loadFindingCounts(assetId), `findings|${assetId}`);
  const found = data?.filter(entry => entry.count > 0) ?? [];
  return <Section id="asset-scans-findings" title="Open findings" loading={loading} error={error}
    link={{ href: integrationsLink('findings', assetId), label: 'All findings' }}>
    {found.length ? <ul className="list-inline mb-1">
      {found.map(({ severity, count }) => <li className="list-inline-item" key={severity}>
        <span className={`badge ${severityClass(severity)}`}>{enumLabel(severity)}: {count}</span>
      </li>)}
    </ul> : <p className="small text-muted mb-1">No open scan findings.</p>}
  </Section>;
}

function PqcVerdictSection({ assetId }: { assetId: number }) {
  const { data, error, loading } = useIntegrationLoad(() => getPqcObservations({ assetId, size: 25 }), `pqc|${assetId}`);
  const verdict = data && assetPqcVerdict(data.content.map(row => row.status), data.totalElements);
  return <Section id="asset-scans-pqc" title="Post-quantum TLS" loading={loading} error={error}
    link={{ href: pqcEndpointsLink(assetId), label: 'PQC endpoints' }}>
    {data && (data.content.length ? <>
      {verdict && <p className="mb-1"><span className={`badge ${verdictBadgeClass(verdict)}`}>{verdictLabel(verdict)}</span></p>}
      <ul className="list-unstyled small mb-1">
        {data.content.map(row => <li key={row.id} className="text-break">
          {formatEndpoint(row.host, row.port)} <span className={`badge ${statusBadgeClass(row.status)}`}>{statusLabel(row.status)}</span>
        </li>)}
      </ul>
      {data.totalElements > data.content.length && <p className="small text-muted mb-1">Showing {data.content.length} of {data.totalElements} endpoints.</p>}
    </> : <p className="small text-muted mb-1">No TLS endpoint of this asset has been scanned yet.</p>)}
  </Section>;
}

function Exposure({ assetId }: { assetId: number }) {
  const { data, error, loading } = useIntegrationLoad(() => getWebExposures(0, { assetId }), `exposure|${assetId}`);
  return <Section id="asset-scans-exposure" title="Web exposure" loading={loading} error={error}>
    {data && (data.content.length ? <ul className="list-unstyled small mb-1">
      {data.content.map(row => <li key={row.id} className="text-break">
        <span className={`badge ${reachabilityClass(row.reachability)}`}>{enumLabel(row.reachability)}</span>{' '}
        {row.configuredUrl}{row.httpStatus != null && ` · HTTP ${row.httpStatus}`} · {formatServerDate(row.observedAt)}
      </li>)}
    </ul> : <p className="small text-muted mb-1">No web exposure is recorded for this asset in the current inventory.</p>)}
  </Section>;
}

function Components({ assetId }: { assetId: number }) {
  const { data, error, loading } = useIntegrationLoad(
    () => getWebComponents(0, { assetId, state: 'OPEN', includeHistorical: true }), `components|${assetId}`);
  return <Section id="asset-scans-components" title="Detected components" loading={loading} error={error}>
    {data && (data.content.length ? <>
      <p className="small mb-1">{data.totalElements} detected</p>
      <ul className="list-unstyled small mb-1">
        {data.content.slice(0, SHOWN_COMPONENTS).map(row => <li key={row.id} className="text-break">
          {row.name} {row.version} <span className="text-muted">({componentCategoryLabel(row.category)})</span>
        </li>)}
      </ul>
      {data.totalElements > SHOWN_COMPONENTS && <p className="small text-muted mb-1">and {data.totalElements - SHOWN_COMPONENTS} more</p>}
    </> : <p className="small text-muted mb-1">No components have been detected yet.</p>)}
  </Section>;
}

/** Only repositories have an inventory, so the section stays hidden until there is one to show. */
function PersonalData({ assetId }: { assetId: number }) {
  const { data, error } = useIntegrationLoad(() => getPrivacySummaries({ assetId }), `privacy|${assetId}`);
  if (!error && !data?.content.length) return null;
  return <Section id="asset-scans-privacy" title="Personal data" loading={false} error={error}
    link={{ href: integrationsLink('privacy', assetId), label: 'Personal-data summary' }}>
    {data?.content.map(row => <div key={row.subjectId} className="small mb-1">
      <PersonalDataFacts summary={row} /><div className="text-muted">Reported {formatServerDate(row.observedAt)}</div>
    </div>)}
  </Section>;
}

/** Scan results of one asset. Every section loads on its own, so one failure leaves the others readable. */
export default function AssetSecurityScans({ assetId }: { assetId: number }) {
  const reader = canReadScanDetail(useClientRoles());
  return <section className="card my-3" aria-labelledby="asset-scans-title">
    <div className="card-body">
      <h2 className="h5 card-title" id="asset-scans-title">Security scans</h2>
      <div className="row g-3">
        <LatestScans assetId={assetId} />
        <OpenFindings assetId={assetId} />
        {reader && <>
          <PqcVerdictSection assetId={assetId} />
          <Exposure assetId={assetId} />
          <Components assetId={assetId} />
          <PersonalData assetId={assetId} />
        </>}
      </div>
    </div>
  </section>;
}
