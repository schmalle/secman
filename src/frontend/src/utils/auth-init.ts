// Authentication initialization - call this on app startup

export interface User {
    id: number;
    username: string;
    email: string;
    roles: string[];
    workgroupCount?: number;
    awsAccountCount?: number;
    accountVulnsAvailable?: boolean;
    domainCount?: number;
    /**
     * Profile Picture Management. Supplied by GET /api/auth/status, which runs on every page
     * load. The header MUST gate its <img> on hasProfilePicture — requesting the picture
     * unconditionally would 404 on every page for users who have not set one.
     */
    hasProfilePicture?: boolean;
    /** Last-modified stamp, used as a cache-busting query parameter on the picture URL. */
    profilePictureUpdatedAt?: string | null;
    /** True while a SECCHAMPION is in user view; `roles` is then already reduced. */
    userView?: boolean;
    /** True for a SECCHAMPION, who may switch views. */
    canSwitchView?: boolean;
}

declare global {
    interface Window {
        currentUser?: User | null;
    }
}

/**
 * Initialize authentication state from localStorage
 * Should be called on app startup.
 *
 * Note: The JWT token is stored in an HttpOnly cookie (secman_auth)
 * for XSS protection. Only user data is stored in sessionStorage.
 */
export function initializeAuth(): void {
    try {
        const userStr = sessionStorage.getItem('user');

        if (userStr) {
            const user = JSON.parse(userStr);
            window.currentUser = user;
        } else {
            window.currentUser = null;
        }

        // Dispatch event to notify components
        window.dispatchEvent(new CustomEvent('userLoaded'));
    } catch (error) {
        console.error('Failed to initialize auth:', error);
        // Clear invalid data
        sessionStorage.removeItem('user');
        window.currentUser = null;
        window.dispatchEvent(new CustomEvent('userLoaded'));
    }
}

/**
 * Validate session by making a request to the backend.
 * Uses HttpOnly cookie for authentication (sent automatically with credentials: 'include').
 */
export async function validateToken(): Promise<boolean> {
    // Check if we have user data (indicates a logged-in session)
    const userStr = sessionStorage.getItem('user');
    if (!userStr) return false;

    try {
        const response = await fetch('/api/auth/status', {
            method: 'GET',
            headers: {
                'Content-Type': 'application/json',
            },
            credentials: 'include',  // Send HttpOnly cookie automatically
        });

        if (response.ok) {
            const userData = await response.json();
            // Update stored user data
            sessionStorage.setItem('user', JSON.stringify(userData));
            window.currentUser = userData;
            window.dispatchEvent(new CustomEvent('userLoaded'));
            return true;
        } else {
            // Session is invalid - clear user data
            sessionStorage.removeItem('user');
            window.currentUser = null;
            window.dispatchEvent(new CustomEvent('userLoaded'));
            return false;
        }
    } catch (error) {
        console.error('Token validation failed:', error);
        return false;
    }
}