import React, { useState, useEffect } from 'react';
import { setUserView } from '../utils/auth';
import { validateToken } from '../utils/auth-init';
import {
    WORKSPACE_LABELS,
    availableWorkspaces,
    navContextFromUser,
    readStoredWorkspace,
    resolveWorkspace,
    showWorkspaceTabs,
    storeWorkspace,
    workspaceLanding,
    type WorkspaceId,
} from './workspaceNav';

interface User {
    id: number;
    username: string;
    email: string;
    roles: string[];
    hasProfilePicture?: boolean;
    profilePictureUpdatedAt?: string | null;
    workgroupCount?: number;
    accountVulnsAvailable?: boolean;
    awsAccountCount?: number;
    domainCount?: number;
}

// Window.currentUser is declared globally in src/utils/auth-init.ts.
// dispatchEvent is built into lib.dom.d.ts and doesn't need re-declaring.

type WorkspaceLinkProps = { href: string; onClick: () => void; 'aria-current': 'page' | undefined };

/** Navigation links (not a tablist) for the domain workspaces; the badge mirrors pending exceptions. */
const WorkspaceTabs = ({ tabs, workspace, pendingExceptions, linkFor }: {
    tabs: WorkspaceId[];
    workspace: WorkspaceId | null;
    pendingExceptions: number;
    linkFor: (id: WorkspaceId) => WorkspaceLinkProps;
}) => (
    <nav aria-label="Workspaces" className="workspace-tabs">
        <ul className="navbar-nav">
            {tabs.map((id) => (
                <li className="nav-item" key={id}>
                    <a className={'nav-link workspace-tab' + (workspace === id ? ' active' : '')} {...linkFor(id)}>
                        {WORKSPACE_LABELS[id]}
                        {id === 'vulnerabilities' && pendingExceptions > 0 && (
                            <span
                                className="badge bg-danger ms-2"
                                title={`${pendingExceptions} exception${pendingExceptions > 1 ? 's' : ''} pending approval`}
                            >
                                {pendingExceptions}
                            </span>
                        )}
                    </a>
                </li>
            ))}
        </ul>
    </nav>
);

const Header = () => {
    const [user, setUser] = useState<User | null | undefined>(undefined); // undefined initially, null if not logged in, User if logged in
    // Guards against a cross-tab race (picture removed elsewhere) leaving a broken image. In the
    // common path this never fires: the avatar is only requested when hasProfilePicture is true,
    // so users without a picture produce no request and therefore no 404.
    const [avatarFailed, setAvatarFailed] = useState(false);

    const [workspace, setWorkspace] = useState<WorkspaceId | null>(null);
    // Mirrors the count the sidebar streams; the header opens no connection of its own.
    const [pendingExceptions, setPendingExceptions] = useState<number>(0);

    const navCtx = navContextFromUser(user);
    const available = availableWorkspaces(navCtx);
    const tabsShown = showWorkspaceTabs(available);
    const tabs = available.filter((id) => id !== 'administration');
    const rolesKey = navCtx.roles.join(',');

    useEffect(() => {
        if (!user) return;
        setWorkspace(resolveWorkspace(window.location.pathname, available, readStoredWorkspace()));
    }, [rolesKey, user === undefined]);

    useEffect(() => {
        const onCount = (event: Event) => setPendingExceptions(Number((event as CustomEvent).detail) || 0);
        setPendingExceptions(Number((window as any).secmanPendingExceptions) || 0);
        window.addEventListener('secman:pending-exceptions', onCount);
        return () => window.removeEventListener('secman:pending-exceptions', onCount);
    }, []);

    const workspaceLink = (id: WorkspaceId) => ({
        href: workspaceLanding(id, navCtx),
        onClick: () => storeWorkspace(id),
        'aria-current': workspace === id ? ('page' as const) : undefined,
    });

    const toggleUserView = async () => {
        setUserView(!user?.userView);
        await validateToken(); // stores the roles of the new view before the page reloads
        window.location.reload();
    };

    const handleLogout = async () => {
        try {
            const response = await fetch('/api/auth/logout', {
                method: 'POST',
                headers: {
                    'Content-Type': 'application/json',
                },
                credentials: 'include', // Send HttpOnly cookie for authentication
            });
            if (response.ok) {
                // Clear client-side authentication data
                // Note: The HttpOnly secman_auth cookie is cleared by the server response
                sessionStorage.removeItem('user');
                setUserView(false);
                // Clean up legacy token storage from previous versions
                localStorage.removeItem('authToken');
                document.cookie = 'authToken=; path=/; expires=Thu, 01 Jan 1970 00:00:00 GMT';

                window.currentUser = null;
                setUser(null);
                window.dispatchEvent(new CustomEvent('userLoggedOut'));
                window.location.href = '/login';
            } else {
                const errorData = await response.json().catch(() => ({ message: 'Logout failed. Please try again.' }));
                console.error('Logout failed:', response.status, errorData);
                alert(errorData.message || 'Logout failed. Please try again.');
            }
        } catch (error) {
            console.error('Logout request failed:', error);
            alert('An error occurred during logout.');
        }
    };

    useEffect(() => {
        const updateUserState = () => {
            setUser(window.currentUser);
            setAvatarFailed(false);
        };

        // Initial check
        if (typeof window !== 'undefined') {
            updateUserState();

            // Listen for userLoaded event (e.g., after login or initial auth check)
            window.addEventListener('userLoaded', updateUserState);
            // Listen for userLoggedOut event (e.g., after explicit logout)
            window.addEventListener('userLoggedOut', updateUserState);

            return () => {
                window.removeEventListener('userLoaded', updateUserState);
                window.removeEventListener('userLoggedOut', updateUserState);
            };
        }
    }, []);

    if (user === undefined) {
        // Still loading or initial state before first check
        return (
            <nav className="navbar navbar-expand-lg navbar-light fixed-top" style={{minHeight: '3.75rem', backgroundColor: 'var(--scand-bg-page)', borderBottom: '1px solid var(--scand-border)'}}>
                <div className="container-fluid">
                    <a className="navbar-brand" href="/" style={{marginLeft: '1cm'}}>
                    <img src="/SecManLogo.png" alt="SecMan" height="64" style={{padding: '5px', borderRadius: '4px'}} />
                </a>
                    <div className="ms-auto">
                        <span className="navbar-text" style={{color: 'var(--scand-text-secondary)'}}>Loading...</span>
                    </div>
                </div>
            </nav>
        );
    }

    return (
        <nav className="navbar navbar-expand-lg navbar-light fixed-top" style={{minHeight: '3.75rem', backgroundColor: 'var(--scand-bg-page)', borderBottom: '1px solid var(--scand-border)'}}>
            <div className="container-fluid">
                <a className="navbar-brand" href="/" style={{marginLeft: '1cm'}}>
                    <img src="/SecManLogo.png" alt="SecMan" height="64" style={{padding: '5px', borderRadius: '4px'}} />
                </a>
                <button className="navbar-toggler" type="button" data-bs-toggle="collapse" data-bs-target="#navbarNavDropdown" aria-controls="navbarNavDropdown" aria-expanded="false" aria-label="Toggle navigation">
                    <span className="navbar-toggler-icon"></span>
                </button>
                <div className="collapse navbar-collapse" id="navbarNavDropdown">
                    {tabsShown && (
                        <WorkspaceTabs tabs={tabs} workspace={workspace} pendingExceptions={pendingExceptions} linkFor={workspaceLink} />
                    )}
                    <ul className="navbar-nav ms-auto align-items-lg-center">
                        {tabsShown && available.includes('administration') && (
                            <li className="nav-item">
                                <a
                                    className={'nav-link workspace-tab workspace-gear' + (workspace === 'administration' ? ' active' : '')}
                                    title="Administration"
                                    aria-label="Administration"
                                    {...workspaceLink('administration')}
                                >
                                    <i className="bi bi-gear-fill"></i>
                                </a>
                            </li>
                        )}
                        {user?.canSwitchView && (
                            <li className="nav-item me-lg-2">
                                <button
                                    type="button"
                                    className={'btn btn-sm ' + (user.userView ? 'btn-warning' : 'btn-outline-secondary')}
                                    onClick={toggleUserView}
                                    title={user.userView
                                        ? 'You see only what is granted to you personally'
                                        : 'See SecMan with your personal grants only'}
                                >
                                    <i className={'bi me-1 ' + (user.userView ? 'bi-eye-fill' : 'bi-eye')}></i>
                                    {user.userView ? 'User view: switch back' : 'Switch to user view'}
                                </button>
                            </li>
                        )}
                        {user ? (
                            <li className="nav-item dropdown">
                                <a className="nav-link dropdown-toggle" href="#" id="navbarDropdownMenuLink" role="button" data-bs-toggle="dropdown" aria-expanded="false">
                                    {user.hasProfilePicture && !avatarFailed ? (
                                        <img
                                            src={`/api/users/profile/picture${user.profilePictureUpdatedAt ? `?v=${encodeURIComponent(user.profilePictureUpdatedAt)}` : ''}`}
                                            alt=""
                                            width={24}
                                            height={24}
                                            className="rounded-circle me-1"
                                            style={{ width: '24px', height: '24px', objectFit: 'cover' }}
                                            onError={() => setAvatarFailed(true)}
                                        />
                                    ) : (
                                        <i className="bi bi-person-circle me-1"></i>
                                    )}
                                    {' '}{user.username}
                                </a>
                                <ul className="dropdown-menu dropdown-menu-end" aria-labelledby="navbarDropdownMenuLink">
                                    <li><a className="dropdown-item" href="/profile"><i className="bi bi-person-circle me-2"></i>Profile</a></li>
                                    {/* Every authenticated user configures their own Slack/Telegram
                                        destination and picks which events they want, so this is role-independent. */}
                                    <li><a className="dropdown-item" href="/chat-notifications"><i className="bi bi-chat-dots me-2"></i>Chat Notifications</a></li>
                                    {/* Same destination as the gear icon, which is hidden in the collapsed mobile menu's
                                        top row; only users who have the Administration workspace get the entry. */}
                                    {available.includes('administration') && (
                                        <li><a className="dropdown-item" {...workspaceLink('administration')}><i className="bi bi-gear me-2"></i>Settings</a></li>
                                    )}
                                    <li><hr className="dropdown-divider" /></li>
                                    <li>
                                        <button className="dropdown-item" type="button" onClick={handleLogout}>
                                            <i className="bi bi-box-arrow-right me-2"></i>Logout
                                        </button>
                                    </li>
                                </ul>
                            </li>
                        ) : (
                            <li className="nav-item">
                                <a className="nav-link" href="/login">
                                    <i className="bi bi-box-arrow-in-right me-2"></i>Login
                                </a>
                            </li>
                        )}
                    </ul>
                </div>
            </div>
        </nav>
    );
};

export default Header;
