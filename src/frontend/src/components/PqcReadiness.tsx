import React, { useEffect, useState } from 'react';

import { getPqcSummary, type PqcSummary } from '../services/pqcService';
import { hasRole } from '../utils/auth';
import PqcAssetsTab from './PqcAssetsTab';
import PqcEndpointsTab from './PqcEndpointsTab';
import { describeError, type PqcLoadError } from './pqcErrors';

const TABS = [['assets', 'Assets'], ['endpoints', 'Endpoints']] as const;
type TabKey = (typeof TABS)[number][0];

/** Tab list with arrow-key navigation; only the selected tab is in the tab order. */
function PqcTabs({ active, onSelect }: { active: TabKey; onSelect: (key: TabKey) => void }) {
  const onKeyDown = (event: React.KeyboardEvent) => {
    if (event.key !== 'ArrowLeft' && event.key !== 'ArrowRight') return;
    const next = active === 'assets' ? 'endpoints' : 'assets';
    onSelect(next);
    document.getElementById(`pqc-tab-${next}`)?.focus();
  };
  return (
    <ul className="nav nav-tabs mb-3" role="tablist" onKeyDown={onKeyDown}>
      {TABS.map(([key, label]) => (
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

/** Page island: role gate, shared summary and the two tabs. */
export default function PqcReadiness() {
  const [allowed, setAllowed] = useState<boolean | null>(null);
  const [isAdmin, setIsAdmin] = useState(false);
  const [tab, setTab] = useState<TabKey>('assets');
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

      <PqcTabs active={tab} onSelect={setTab} />
      <div role="tabpanel" id="pqc-panel-assets" aria-labelledby="pqc-tab-assets" hidden={tab !== 'assets'}>
        <PqcAssetsTab {...shared} isAdmin={isAdmin} />
      </div>
      <div role="tabpanel" id="pqc-panel-endpoints" aria-labelledby="pqc-tab-endpoints" hidden={tab !== 'endpoints'}>
        <PqcEndpointsTab {...shared} />
      </div>
    </section>
  );
}
