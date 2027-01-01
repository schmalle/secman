import React, { useEffect, useState } from 'react';
import { getIntegrationSummary, getScanners } from '../services/integrationsService';
import { activeTab, idParam, patchParams, tabParams, visibleTabs, type ParamPatch } from '../services/integrationsUrlState';
import { hasRole } from '../utils/auth';
import { useIntegrationLoad } from './useIntegrationLoad';
import IntegrationScanHealth from './IntegrationScanHealth';
import IntegrationFindingList from './IntegrationFindingList';
import IntegrationTargets from './IntegrationTargets';
import IntegrationHistory from './IntegrationHistory';
import IntegrationPersonalData from './IntegrationPersonalData';
import IntegrationScannerConfig from './IntegrationScannerConfig';

const SCANNER_TABS = ['findings', 'targets', 'history', 'settings'];

export default function IntegrationDashboard() {
  const [view, setView] = useState<{ search: string; roles: string[] } | null>(null);
  const [refresh, setRefresh] = useState(0);
  const summary = useIntegrationLoad(getIntegrationSummary, 'summary', refresh);
  const scanners = useIntegrationLoad(getScanners, 'scanners', refresh);

  useEffect(() => {
    const roles = ['ADMIN', 'VULN', 'SECCHAMPION'].filter(role => hasRole(role));
    const read = () => setView({ search: window.location.search, roles });
    read();
    window.addEventListener('popstate', read);
    return () => window.removeEventListener('popstate', read);
  }, []);

  function navigate(search: string, replace = false) {
    const url = `${window.location.pathname}?${search}`;
    if (replace) window.history.replaceState(null, '', url);
    else window.history.pushState(null, '', url);
    setView(previous => previous && { ...previous, search });
  }

  if (!view) return <p className="container-fluid py-4" role="status">Loading integration results…</p>;
  const params = new URLSearchParams(view.search);
  const tab = activeTab(view.search, view.roles);
  const admin = view.roles.includes('ADMIN');
  const onParams = (patch: ParamPatch, replace = false) => navigate(patchParams(window.location.search, { tab, ...patch }), replace);
  const scannerId = idParam(params, 'scannerId');
  const current = scanners.data?.find(scanner => scanner.id === scannerId);
  const scope = (['subjectId', 'assetId'] as const).filter(key => idParam(params, key));
  const cards: [string, number][] = summary.data ? [
    ['Open findings', summary.data.openFindings], ['Registered targets', summary.data.totalSubjects],
    ['Current', summary.data.healthySubjects], ['Failed', summary.data.failedSubjects],
    ['Stale', summary.data.staleSubjects], ['Not scanned', summary.data.unscannedSubjects],
  ] : [];
  const error = summary.error || scanners.error;
  const shared = { params, onParams, refresh };

  return <div className="container-fluid py-4">
    <header className="d-flex flex-wrap gap-2 justify-content-between align-items-center mb-4">
      <div><h1 className="h3">Integration results</h1><p className="text-muted mb-0">Findings, evidence and scan coverage from your security scanners.</p></div>
      <button className="btn btn-outline-primary" onClick={() => setRefresh(value => value + 1)}>Refresh</button>
    </header>
    {error && <div className="alert alert-danger" role="alert">{error}</div>}
    <nav aria-label="Integration views"><ul className="nav nav-tabs mb-3">
      {visibleTabs(view.roles).map(([key, title]) => <li className="nav-item" key={key}>
        <button type="button" className={`nav-link ${tab === key ? 'active' : ''}`} aria-current={tab === key ? 'page' : undefined}
          onClick={() => navigate(tabParams(window.location.search, key))}>{title}</button>
      </li>)}
    </ul></nav>
    {SCANNER_TABS.includes(tab) && <>
      {summary.loading ? <p role="status">Loading scanner coverage…</p> : <div className="row g-3 mb-3">
        {cards.map(([label, count]) => <div className="col-6 col-lg-2" key={label}><div className="card h-100"><div className="card-body"><div className="fs-3 fw-semibold">{count}</div><div className="text-muted small">{label}</div></div></div></div>)}
      </div>}
      <p className="small text-muted">An empty finding list does not prove a clean scan. Review target coverage and failed or incomplete runs. These counts cover only assets observed in the last 24 hours; stale and failed may overlap.</p>
      <label className="form-label mb-3">Scanner<select className="form-select" value={scannerId || ''} onChange={e => onParams({ scannerId: e.target.value, subjectId: null, runId: null, findingId: null })}>
        <option value="">All scanners</option>{scanners.data?.map(scanner => <option key={scanner.id} value={scanner.id}>{scanner.name}{scanner.enabled ? '' : ' (disabled)'}</option>)}
      </select></label>
    </>}
    {scope.length > 0 && ['findings', 'history', 'privacy'].includes(tab) && <div className="mb-3 d-flex flex-wrap gap-2">
      {scope.map(key => <button key={key} type="button" className="btn btn-sm btn-outline-secondary" onClick={() => onParams({ [key]: null })}>
        {key === 'assetId' ? 'Asset' : 'Target'} {idParam(params, key)} only. Clear
      </button>)}
    </div>}
    {tab === 'health' && <IntegrationScanHealth {...shared} />}
    {tab === 'findings' && <IntegrationFindingList view={{ params, onParams }} refresh={refresh} />}
    {tab === 'targets' && <IntegrationTargets {...shared} admin={admin} />}
    {tab === 'history' && <IntegrationHistory {...shared} />}
    {tab === 'privacy' && <IntegrationPersonalData {...shared} />}
    {tab === 'settings' && admin && !scanners.loading && <IntegrationScannerConfig key={scannerId || 'new'} scanner={current} onSaved={() => setRefresh(value => value + 1)} />}
  </div>;
}
