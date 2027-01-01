import React, { useEffect, useState } from 'react';

import { getPqcSummary, type PqcSummary } from '../services/pqcService';
import { hasRole } from '../utils/auth';
import type { PqcTrendWeeks } from '../utils/pqcTrend';
import {
  PQC_TABS,
  adjacentPqcTab,
  buildPqcSearch,
  parsePqcLocation,
  type PqcLocation,
  type PqcTabKey,
} from '../utils/pqcUrl';
import PqcAssetsTab from './PqcAssetsTab';
import PqcEndpointsTab from './PqcEndpointsTab';
import PqcTrendTab from './PqcTrendTab';
import { describeError, type PqcLoadError } from './pqcErrors';

/** Tab list with arrow-key navigation; only the selected tab is in the tab order. */
function PqcTabs({ active, onSelect }: { active: PqcTabKey; onSelect: (key: PqcTabKey) => void }) {
  const onKeyDown = (event: React.KeyboardEvent) => {
    const next = adjacentPqcTab(active, event.key);
    if (!next) return;
    event.preventDefault();
    onSelect(next);
    document.getElementById(`pqc-tab-${next}`)?.focus();
  };
  return (
    <ul className="nav nav-tabs mb-3" role="tablist" onKeyDown={onKeyDown}>
      {PQC_TABS.map(([key, label]) => (
        <li className="nav-item" role="presentation" key={key}>
          <button
            type="button"
            role="tab"
            id={`pqc-tab-${key}`}
            aria-controls={`pqc-panel-${key}`}
            aria-selected={active === key}
            tabIndex={active === key ? 0 : -1}
            className={`nav-link ${active === key ? 'active' : ''}`}
            onClick={() => onSelect(key)}
          >
            {label}
          </button>
        </li>
      ))}
    </ul>
  );
}

/** Tab and asset filter live in the query string, so links and back/forward work. */
function usePqcLocation() {
  const [location, setLocation] = useState<PqcLocation>({ tab: 'assets', assetId: null });
  useEffect(() => {
    const read = () => setLocation(parsePqcLocation(window.location.search));
    read();
    window.addEventListener('popstate', read);
    return () => window.removeEventListener('popstate', read);
  }, []);
  const navigate = (next: PqcLocation) => {
    if (next.tab === location.tab && next.assetId === location.assetId) return;
    window.history.pushState(null, '', buildPqcSearch(window.location.search, next));
    setLocation(next);
  };
  return { ...location, navigate };
}

/** Says which tabs the asset filter reaches, and removes it. */
function AssetFilterNotice({ assetId, tab, onClear }: { assetId: number; tab: PqcTabKey; onClear: () => void }) {
  return (
    <div className="alert alert-info d-flex flex-wrap justify-content-between align-items-center gap-2">
      <span>
        {tab === 'assets'
          ? `The Assets tab shows all assets. Endpoints and Trend are filtered to asset ${assetId}.`
          : tab === 'endpoints'
            ? `The table shows asset ${assetId} only. The counts above it cover all your assets.`
            : `Showing asset ${assetId} only.`}
      </span>
      <button type="button" className="btn btn-outline-primary btn-sm" onClick={onClear}>Show all assets</button>
    </div>
  );
}

/** Page island: role gate, shared summary and the three tabs. */
export default function PqcReadiness() {
  const [allowed, setAllowed] = useState<boolean | null>(null);
  const [isAdmin, setIsAdmin] = useState(false);
  const { tab, assetId, navigate } = usePqcLocation();
  const [weeks, setWeeks] = useState<PqcTrendWeeks>(12);
  const [summary, setSummary] = useState<PqcSummary | null>(null);
  const [refresh, setRefresh] = useState(0);
  const [summaryError, setSummaryError] = useState<PqcLoadError | null>(null);

  // hasRole() reads sessionStorage, which does not exist during SSR.
  useEffect(() => {
    setAllowed(hasRole(['ADMIN', 'VULN', 'SECCHAMPION']));
    setIsAdmin(hasRole('ADMIN'));
  }, []);

  useEffect(() => {
    if (!allowed) return;
    let active = true;
    setSummaryError(null);
    getPqcSummary()
      .then((value) => { if (active) setSummary(value); })
      .catch((reason) => { if (active) setSummaryError(describeError(reason)); });
    return () => { active = false; };
  }, [allowed, refresh]);

  if (allowed === null) return <p role="status">Loading…</p>;
  if (!allowed) {
    return <div className="alert alert-warning" role="alert">You do not have permission to view PQC readiness.</div>;
  }

  const shared = { summary, summaryError, refresh };
  return (
    <section aria-labelledby="pqc-title">
      <header className="d-flex flex-wrap justify-content-between align-items-start gap-2 mb-3">
        <div>
          <h2 id="pqc-title" className="h4 mb-1">PQC readiness</h2>
          <p className="text-secondary mb-0">
            Post-quantum key exchange and certificate posture of scanned TLS endpoints, limited to your asset scope.
          </p>
        </div>
        <button type="button" className="btn btn-outline-primary btn-sm" onClick={() => setRefresh((value) => value + 1)}>
          Refresh
        </button>
      </header>

      <PqcTabs active={tab} onSelect={(next) => navigate({ tab: next, assetId })} />
      {assetId !== null && <AssetFilterNotice assetId={assetId} tab={tab} onClear={() => navigate({ tab, assetId: null })} />}
      <div role="tabpanel" id="pqc-panel-assets" aria-labelledby="pqc-tab-assets" hidden={tab !== 'assets'}>
        <PqcAssetsTab {...shared} isAdmin={isAdmin} />
      </div>
      <div role="tabpanel" id="pqc-panel-endpoints" aria-labelledby="pqc-tab-endpoints" hidden={tab !== 'endpoints'}>
        <PqcEndpointsTab key={assetId ?? 'all'} {...shared} assetId={assetId} />
      </div>
      <div role="tabpanel" id="pqc-panel-trend" aria-labelledby="pqc-tab-trend" hidden={tab !== 'trend'}>
        {tab === 'trend' && <PqcTrendTab weeks={weeks} onWeeks={setWeeks} assetId={assetId} refresh={refresh} />}
      </div>
    </section>
  );
}
