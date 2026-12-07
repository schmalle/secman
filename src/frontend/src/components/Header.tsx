import React, { useState, useEffect } from 'react';
import { canSeeIsms, isIsmsPath } from './isms/ismsNav';

interface User {
    id: number;
    username: string;
    email: string;
    roles: string[];
    hasProfilePicture?: boolean;
    profilePictureUpdatedAt?: string | null;
}

// Window.currentUser is declared globally in src/utils/auth-init.ts.
// dispatchEvent is built into lib.dom.d.ts and doesn't need re-declaring.

const Header = () => {
    const [user, setUser] = useState<User | null | undefined>(undefined); // undefined initially, null if not logged in, User if logged in
    // Guards against a cross-tab race (picture removed elsewhere) leaving a broken image. In the
    // common path this never fires: the avatar is only requested when hasProfilePicture is true,
    // so users without a picture produce no request and therefore no 404.
    const [avatarFailed, setAvatarFailed] = useState(false);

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

    // Pathname is read at render time on the client only; the Loading branch above renders on the
    // server, and this component re-renders once the user loads, so no hydration mismatch.
    const showIsmsTabs = !!user && canSeeIsms(user.roles);
    const onIsms = typeof window !== 'undefined' && isIsmsPath(window.location.pathname);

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
                    {showIsmsTabs && (
                        <ul className="nav nav-pills ms-3" aria-label="Workspace">
                            <li className="nav-item">
                                <a className={`nav-link py-1${onIsms ? '' : ' active'}`} href="/" aria-current={onIsms ? undefined : 'page'}>Operations</a>
                            </li>
                            <li className="nav-item">
                                <a className={`nav-link py-1${onIsms ? ' active' : ''}`} href="/isms" aria-current={onIsms ? 'page' : undefined}>ISMS</a>
                            </li>
                        </ul>
                    )}
                    <ul className="navbar-nav ms-auto">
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
                                    <li><a className="dropdown-item" href="#">Settings</a></li> {/* Placeholder */}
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
