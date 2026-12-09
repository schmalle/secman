/*
 * ISMS navigation as data: the sidebar entries of the ISMS header workspace
 * (assembled in ../workspaceNav.ts) and the role gate shared with the pages.
 * Kept free of JSX so the node:test tier can import it.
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

/** Builds a sidebar section; keeps the data below to one call per group. */
const navGroup = (key: string, label: string, items: IsmsNavItem[]): IsmsNavGroup => ({ key, label, items });

export const ISMS_NAV: IsmsNavGroup[] = [
    navGroup('overview', 'Overview', [{ label: 'Dashboard', href: '/isms', icon: 'bi-speedometer2' }]),
    navGroup('plan', 'Plan (Cl. 4-6)', [
        { label: 'Context & Scope', href: '/isms/context', icon: 'bi-bullseye' },
        { label: 'Scope Document', href: '/isms/scope-document', icon: 'bi-file-earmark-richtext' },
        { label: 'Roles & Responsibilities', href: '/isms/responsibilities', icon: 'bi-person-badge' },
        { label: 'Policies & Documents', href: '/isms/documents', icon: 'bi-file-earmark-text' },
        { label: 'Statement of Applicability', href: '/isms/soa', icon: 'bi-journal-check' },
        { label: 'Risk Treatment', href: '/isms/risk-treatment', icon: 'bi-shield-exclamation' },
        { label: 'Security Objectives', href: '/isms/objectives', icon: 'bi-flag' },
    ]),
    navGroup('support', 'Support (Cl. 7)', [{ label: 'Competence & Awareness', href: '/isms/awareness', icon: 'bi-mortarboard' }]),
    navGroup('check', 'Check (Cl. 9)', [
        { label: 'Internal Audits', href: '/isms/audits', icon: 'bi-clipboard-check' },
        { label: 'Management Review', href: '/isms/management-reviews', icon: 'bi-people' },
    ]),
    navGroup('act', 'Act (Cl. 10)', [{ label: 'Nonconformities & Improvement', href: '/isms/corrective-actions', icon: 'bi-arrow-repeat' }]),
    navGroup('tools', 'Audit & AI', [
        { label: 'Auditor Export', href: '/isms/auditor-export', icon: 'bi-file-earmark-zip' },
        { label: 'AI Assistant', href: '/isms/ai', icon: 'bi-stars' },
    ]),
];

/** Whether the user may see the ISMS workspace (mirrors the backend @Secured list). */
export function canSeeIsms(roles: readonly string[] | null | undefined): boolean {
    if (!roles) return false;
    return ISMS_ROLES.some((r) => roles.includes(r));
}
