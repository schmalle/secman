/*
 * ISMS navigation as data: the header tab, the sidebar entries and the role
 * gate. Kept free of JSX so the node:test tier can import it.
 */

export interface IsmsNavItem {
    label: string;
    href: string;
    /** Bootstrap Icons class, without the leading `bi ` */
    icon: string;
}

/** A titled sidebar section holding its links. */
export interface IsmsNavGroup {
    key: string;
    label: string;
    items: IsmsNavItem[];
}

export const ISMS_ROLES = ['ADMIN', 'SECCHAMPION', 'ISMS_MANAGER'] as const;

export const ISMS_NAV: IsmsNavGroup[] = [
    {
        key: 'overview',
        label: 'Overview',
        items: [{ label: 'Dashboard', href: '/isms', icon: 'bi-speedometer2' }],
    },
    {
        key: 'plan',
        label: 'Plan (Cl. 4-6)',
        items: [
            { label: 'Context & Scope', href: '/isms/context', icon: 'bi-bullseye' },
            { label: 'Roles & Responsibilities', href: '/isms/responsibilities', icon: 'bi-person-badge' },
            { label: 'Policies & Documents', href: '/isms/documents', icon: 'bi-file-earmark-text' },
            { label: 'Statement of Applicability', href: '/isms/soa', icon: 'bi-journal-check' },
            { label: 'Risk Treatment', href: '/isms/risk-treatment', icon: 'bi-shield-exclamation' },
            { label: 'Security Objectives', href: '/isms/objectives', icon: 'bi-flag' },
        ],
    },
    {
        key: 'support',
        label: 'Support (Cl. 7)',
        items: [{ label: 'Competence & Awareness', href: '/isms/awareness', icon: 'bi-mortarboard' }],
    },
    {
        key: 'check',
        label: 'Check (Cl. 9)',
        items: [
            { label: 'Internal Audits', href: '/isms/audits', icon: 'bi-clipboard-check' },
            { label: 'Management Review', href: '/isms/management-reviews', icon: 'bi-people' },
        ],
    },
    {
        key: 'act',
        label: 'Act (Cl. 10)',
        items: [
            { label: 'Nonconformities & Improvement', href: '/isms/corrective-actions', icon: 'bi-arrow-repeat' },
        ],
    },
];

const normalize = (path: string): string => path.replace(/\/+$/, '') || '/';

/** True for `/isms` and anything beneath it, but not `/ismsfoo`. */
export function isIsmsPath(pathname: string): boolean {
    const p = normalize(pathname);
    return p === '/isms' || p.startsWith('/isms/');
}

/** Whether the user may see the ISMS workspace (mirrors the backend @Secured list). */
export function canSeeIsms(roles: readonly string[] | null | undefined): boolean {
    if (!roles) return false;
    return ISMS_ROLES.some((r) => roles.includes(r));
}

/** The sidebar entry to highlight: the longest matching href, or null. */
export function activeIsmsHref(pathname: string): string | null {
    const p = normalize(pathname);
    let best: string | null = null;
    for (const group of ISMS_NAV) {
        for (const item of group.items) {
            const matches = p === item.href || (item.href !== '/isms' && p.startsWith(item.href + '/'));
            if (matches && (best === null || item.href.length > best.length)) best = item.href;
        }
    }
    return best;
}
