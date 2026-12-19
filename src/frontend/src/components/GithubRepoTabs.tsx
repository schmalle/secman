import React, { useState } from 'react';
import GithubRepoManagement from './GithubRepoManagement';
import GithubOwnerEmailMappings from './GithubOwnerEmailMappings';
import GithubImportRuns from './GithubImportRuns';
import GithubIdentityLinks from './GithubIdentityLinks';
import GithubNotifications from './GithubNotifications';
import { useClientHasRole } from '../utils/useClientAuth';
import { UnownedOnlyContext } from '../utils/githubOwnersContext';

type Tab = 'repositories' | 'unowned' | 'owner-email-mappings' | 'identity-links' | 'import-runs' | 'notifications';

/** Tab shell for the GitHub repos page: inventory, unowned repositories, owner email mappings, identity links (ADMIN), import runs and manual notifications. */
const GithubRepoTabs: React.FC = () => {
  const [tab, setTab] = useState<Tab>('repositories');
  const isAdmin = useClientHasRole('ADMIN');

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
            className={`nav-link ${tab === 'unowned' ? 'active' : ''}`}
            onClick={() => setTab('unowned')}
          >
            Unowned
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
        {isAdmin && (
          <li className="nav-item">
            <button
              className={`nav-link ${tab === 'identity-links' ? 'active' : ''}`}
              onClick={() => setTab('identity-links')}
            >
              Identity links
            </button>
          </li>
        )}
        <li className="nav-item">
          <button
            className={`nav-link ${tab === 'import-runs' ? 'active' : ''}`}
            onClick={() => setTab('import-runs')}
          >
            Import runs
          </button>
        </li>
        <li className="nav-item">
          <button
            className={`nav-link ${tab === 'notifications' ? 'active' : ''}`}
            onClick={() => setTab('notifications')}
          >
            Notifications
          </button>
        </li>
      </ul>
      {tab === 'repositories' && <GithubRepoManagement />}
      {tab === 'unowned' && (
        <UnownedOnlyContext.Provider value={true}>
          <GithubRepoManagement />
        </UnownedOnlyContext.Provider>
      )}
      {tab === 'identity-links' && isAdmin && <GithubIdentityLinks />}
      {tab === 'owner-email-mappings' && (
        <div className="container-fluid pb-4">
          <GithubOwnerEmailMappings />
        </div>
      )}
      {tab === 'import-runs' && <GithubImportRuns />}
      {tab === 'notifications' && <GithubNotifications />}
    </div>
  );
};

export default GithubRepoTabs;
