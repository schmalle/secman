import React, { useState } from 'react';
import GithubRepoManagement from './GithubRepoManagement';
import GithubOwnerEmailMappings from './GithubOwnerEmailMappings';
import GithubImportRuns from './GithubImportRuns';

type Tab = 'repositories' | 'owner-email-mappings' | 'import-runs';

/** Tab shell for the GitHub repos page: repository inventory, owner email mappings and import runs. */
const GithubRepoTabs: React.FC = () => {
  const [tab, setTab] = useState<Tab>('repositories');

  return (
    <div>
      <ul className="nav nav-tabs mb-3">
        <li className="nav-item">
          <button
            className={`nav-link ${tab === 'repositories' ? 'active' : ''}`}
            onClick={() => setTab('repositories')}
          >
            Repositories
          </button>
        </li>
        <li className="nav-item">
          <button
            className={`nav-link ${tab === 'owner-email-mappings' ? 'active' : ''}`}
            onClick={() => setTab('owner-email-mappings')}
          >
            Owner email mappings
          </button>
        </li>
        <li className="nav-item">
          <button
            className={`nav-link ${tab === 'import-runs' ? 'active' : ''}`}
            onClick={() => setTab('import-runs')}
          >
            Import runs
          </button>
        </li>
      </ul>
      {tab === 'repositories' && <GithubRepoManagement />}
      {tab === 'owner-email-mappings' && (
        <div className="container-fluid pb-4">
          <GithubOwnerEmailMappings />
        </div>
      )}
      {tab === 'import-runs' && <GithubImportRuns />}
    </div>
  );
};

export default GithubRepoTabs;
