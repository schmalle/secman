// Authentication utility functions
//
// Authentication is handled via the HttpOnly secman_auth cookie set by the backend.
// The cookie is sent automatically with credentials: 'include' on fetch requests
// and withCredentials: true on axios requests. No JavaScript token access needed.

export interface User {
    id: number;
    username: string;
    email: string;
    roles: string[];
}

/**
 * Get the stored user information
 */
export function getUser(): User | null {
    if (typeof window === 'undefined') return null;
    const userStr = sessionStorage.getItem('user');
    if (!userStr) return null;

    try {
        return JSON.parse(userStr);
    } catch (e) {
        return null;
    }
}

/**
 * Check if user is currently authenticated.
 * With HttpOnly cookies, we check for user data in localStorage instead of the token.
 * The actual authentication is validated by the server using the HttpOnly cookie.
 */
export function isAuthenticated(): boolean {
    // Check for user data (stored on successful login)
    // The actual token is in an HttpOnly cookie, not accessible via JS
    return getUser() !== null;
}

/**
 * Check if user has a specific role or any of the specified roles
 * @param role Single role string or array of roles to check
 * @returns true if user has the role (or any of the roles if array)
 */
export function hasRole(role: string | string[]): boolean {
    const user = getUser();
    if (!user?.roles) return false;

    if (Array.isArray(role)) {
        return role.some(r => user.roles.includes(r));
    }
    return user.roles.includes(role);
}

/**
 * Check if user is admin
 */
export function isAdmin(): boolean {
    return hasRole('ADMIN');
}

/**
 * Check if user has vulnerability management access (ADMIN, VULN, or SECCHAMPION role)
 */
export function hasVulnAccess(): boolean {
    return hasRole('ADMIN') || hasRole('VULN') || hasRole('SECCHAMPION');
}

/**
 * Turn the SECCHAMPION "user view" on or off. The backend reads this session cookie and
 * drops the elevated roles; it can only remove rights, so a script-set cookie is safe.
 */
export function setUserView(on: boolean): void {
    const secure = window.location.protocol === 'https:' ? '; Secure' : '';
    const value = on ? 'secman_view=user' : 'secman_view=; Max-Age=0';
    document.cookie = `${value}; Path=/; SameSite=Lax${secure}`;
}

/**
 * Clear authentication data (logout).
 * Note: The HttpOnly cookie is cleared by the /api/auth/logout endpoint.
 * This function clears client-side data (user info and legacy token storage).
 */
export function clearAuth(): void {
    if (typeof window === 'undefined') return;
    // Clear user data (stored in sessionStorage for XSS protection)
    sessionStorage.removeItem('user');
    setUserView(false);
    // Clean up any legacy token storage from previous versions
    localStorage.removeItem('authToken');
    localStorage.removeItem('user'); // Clean up legacy localStorage usage
    document.cookie = 'authToken=; path=/; expires=Thu, 01 Jan 1970 00:00:00 GMT';
}

/**
 * Redirect an expired authenticated request to login while preserving the
 * same-origin page the user was trying to use.
 */
export function redirectToLogin(): void {
    if (typeof window === 'undefined') return;
    const target = window.location.pathname + window.location.search;
    const suffix = target && target !== '/'
        ? `?redirect=${encodeURIComponent(target)}`
        : '';
    window.location.replace(`/login${suffix}`);
}

/**
 * Make an authenticated API request.
 * Authentication is handled via the HttpOnly secman_auth cookie sent automatically.
 */
export async function authenticatedFetch(url: string, options: RequestInit = {}): Promise<Response> {
    const response = await fetch(url, {
        ...options,
        headers: {
            'Content-Type': 'application/json',
            ...options.headers,
        },
        credentials: 'include',
    });

    // If we get 401, clear auth data and redirect to login
    if (response.status === 401) {
        clearAuth();
        redirectToLogin();
    }

    return response;
}

/**
 * Convenience method for GET requests
 */
export async function authenticatedGet(url: string, options: RequestInit = {}): Promise<Response> {
    return authenticatedFetch(url, { ...options, method: 'GET' });
}

/**
 * Convenience method for POST requests
 */
export async function authenticatedPost(url: string, data?: any): Promise<Response> {
    // Handle FormData (file uploads) differently - don't set Content-Type, let browser handle it
    if (data instanceof FormData) {
        const response = await fetch(url, {
            method: 'POST',
            body: data,
            credentials: 'include',
        });

        if (response.status === 401) {
            clearAuth();
            redirectToLogin();
        }

        return response;
    }

    // For regular JSON data
    return authenticatedFetch(url, {
        method: 'POST',
        body: data ? JSON.stringify(data) : undefined,
    });
}

/**
 * Convenience method for PUT requests
 */
export async function authenticatedPut(url: string, data?: any): Promise<Response> {
    return authenticatedFetch(url, {
        method: 'PUT',
        body: data ? JSON.stringify(data) : undefined,
    });
}

/**
 * Convenience method for DELETE requests.
 * Optional body for bulk-delete endpoints that accept JSON payloads
 * (e.g. DELETE /api/workgroups/{id}/assets with { assetIds: [...] }).
 */
export async function authenticatedDelete(url: string, data?: any): Promise<Response> {
    return authenticatedFetch(url, {
        method: 'DELETE',
        body: data ? JSON.stringify(data) : undefined,
    });
}

// Session keep-alive configuration
const TOKEN_REFRESH_INTERVAL = 30 * 60 * 1000;  // 30 minutes
const HEARTBEAT_INTERVAL = 15 * 60 * 1000;       // 15 minutes

let refreshIntervalId: number | null = null;
let heartbeatIntervalId: number | null = null;

/**
 * Refresh the JWT token silently.
 * The token is stored in an HttpOnly cookie, so we use credentials: 'include'.
 * Returns true if successful, false otherwise.
 */
export async function refreshToken(): Promise<string | null> {
    // With HttpOnly cookies, we don't have direct access to the token
    // Check if user data exists (indicating a logged-in session)
    if (!isAuthenticated()) {
        return null;
    }

    try {
        const response = await fetch('/api/auth/refresh', {
            method: 'POST',
            headers: {
                'Content-Type': 'application/json',
            },
            credentials: 'include', // Send HttpOnly cookie for authentication
        });

        if (response.ok) {
            // Token is set in the HttpOnly cookie by the server, never exposed in response body
            return 'refreshed';
        } else if (response.status === 401) {
            // Token is invalid/expired, clear auth and redirect
            // Session expired
            clearAuth();
            redirectToLogin();
        }
    } catch (error) {
        console.error('[auth] Token refresh error:', error);
    }

    return null;
}

/**
 * Send a heartbeat to keep the session alive.
 * This validates the token without generating a new one.
 */
export async function sendHeartbeat(): Promise<boolean> {
    if (!isAuthenticated()) {
        return false;
    }

    try {
        const response = await fetch('/api/auth/heartbeat', {
            method: 'GET',
            credentials: 'include', // Send HttpOnly cookie for authentication
        });

        if (response.ok) {
            // Heartbeat OK
            return true;
        } else if (response.status === 401) {
            // Session expired, try to refresh
            // Heartbeat failed, attempting refresh
            const newToken = await refreshToken();
            return newToken !== null;
        }
    } catch (error) {
        console.error('[auth] Heartbeat error:', error);
    }

    return false;
}

/**
 * Start the session keep-alive service.
 * This runs periodic heartbeats and token refreshes to prevent session timeout.
 */
export function startSessionKeepAlive(): void {
    if (typeof window === 'undefined') return;

    // Stop any existing intervals
    stopSessionKeepAlive();

    // Only start if authenticated
    if (!isAuthenticated()) {
        return;
    }

    // Session keep-alive started

    // Periodic heartbeat to validate session
    heartbeatIntervalId = window.setInterval(async () => {
        if (isAuthenticated()) {
            await sendHeartbeat();
        } else {
            stopSessionKeepAlive();
        }
    }, HEARTBEAT_INTERVAL);

    // Periodic token refresh to extend session
    refreshIntervalId = window.setInterval(async () => {
        if (isAuthenticated()) {
            await refreshToken();
        } else {
            stopSessionKeepAlive();
        }
    }, TOKEN_REFRESH_INTERVAL);
}

/**
 * Stop the session keep-alive service.
 */
export function stopSessionKeepAlive(): void {
    if (typeof window === 'undefined') return;

    if (heartbeatIntervalId !== null) {
        window.clearInterval(heartbeatIntervalId);
        heartbeatIntervalId = null;
    }

    if (refreshIntervalId !== null) {
        window.clearInterval(refreshIntervalId);
        refreshIntervalId = null;
    }

    // Session keep-alive stopped
}

/**
 * Enhanced clearAuth that also stops keep-alive service.
 */
export function logout(): void {
    stopSessionKeepAlive();
    clearAuth();
}
