/*
 * Workspace navigation, as data.
 *
 * The sidebar used to be one long rail. It is now split into workspaces chosen
 * from the header: Compliance, Vulnerabilities, ISMS (ADMIN, SECCHAMPION, ISMS_MANAGER),
 * Data Protection (ADMIN, DPMANAGER) and (ADMIN only) Administration.
 * Everything here is pure so the node:test tier can cover the role gates, the
 * path-to-workspace mapping and the "no link was lost" invariant. The header
 * and the sidebar are separate Astro islands; each derives the active workspace
 * from the URL with these functions, so no shared React state is needed.
 *
 * All gating is presentation only — every destination is RBAC-enforced at the
 * controller.
 */

import { ADMIN_NAV, activeHrefForPath, type AdminNavGroup, type AdminNavItem } from './adminNav';
import { DATA_PROTECTION_NAV, canSeeDataProtection } from './dataprotection/dataProtectionNav';
import { ISMS_NAV, canSeeIsms } from './isms/ismsNav';
import {
    canAccessAccountOnboarding,
    canAccessNormManagement,
    canAccessReleases,
    canAccessStandardManagement,
    canAccessUseCaseManagement,
    hasClassificationAccess,
    hasReqAccess,
    hasRiskAccess,
} from '../utils/permissions';

/** The header workspaces; each owns one sidebar. */
export type WorkspaceId = 'compliance' | 'vulnerabilities' | 'isms' | 'dataprotection' | 'administration';

export const WORKSPACE_STORAGE_KEY = 'secman.workspace';

export const WORKSPACE_LABELS: Record<WorkspaceId, string> = {
    compliance: 'Compliance',
    vulnerabilities: 'Vulnerabilities',
    isms: 'ISMS',
    dataprotection: 'Data Protection',
    administration: 'Administration',
};

/** What the gates need to know about the signed-in user. */
export interface NavContext {
    roles: string[];
    workgroupCount: number;
    accountVulnsAvailable: boolean;
    awsAccountCount: number;
    domainCount: number;
}

type Gate = (c: NavContext) => boolean;

/** One sidebar link, with the gate that decides who sees it. */
export interface WorkspaceItem extends AdminNavItem {
    visible?: Gate;
    /** Pages several workspaces list; they never make a workspace tab appear on their own. */
    shared?: boolean;
    badge?: 'pendingExceptions';
}

/** A labelled group of links, optionally folded shut. */
export interface WorkspaceSection extends AdminNavGroup {
    items: WorkspaceItem[];
    /** Starts closed and opens when the current page is inside it. */
    fold?: boolean;
}

const has = (c: NavContext, role: string) => c.roles.includes(role);
const isAdmin: Gate = (c) => has(c, 'ADMIN');
const isAdminOrChampion: Gate = (c) => has(c, 'ADMIN') || has(c, 'SECCHAMPION');
const hasVuln: Gate = (c) => has(c, 'ADMIN') || has(c, 'VULN') || has(c, 'SECCHAMPION');
const vulnAnd = (gate: Gate): Gate => (c) => hasVuln(c) && gate(c);

const ALL_ADMIN_ITEMS = ADMIN_NAV.flatMap((g) => g.items);

/** An entry of the admin list, so labels and icons stay single-sourced in adminNav.ts. */
function fromAdmin(href: string, extra: Partial<WorkspaceItem> = {}): WorkspaceItem {
    const hit = ALL_ADMIN_ITEMS.find((i) => i.href === href);
    if (!hit) throw new Error(`adminNav has no entry for ${href}`);
    return { ...hit, ...extra };
}

const ASSET_REGISTER: WorkspaceItem = { label: 'Asset Register', href: '/assets', icon: 'bi-server', shared: true };
const APPLICATION_REGISTER: WorkspaceItem = {
    label: 'Application Register', href: '/applications', icon: 'bi-window-stack', shared: true,
};

const COMPLIANCE: WorkspaceSection[] = [
    { key: 'assets', label: 'Assets', items: [ASSET_REGISTER, APPLICATION_REGISTER] },
    {
        key: 'requirements',
        label: 'Requirements',
        items: [
            { label: 'Requirements Overview', href: '/requirements', icon: 'bi-card-checklist', visible: (c) => hasReqAccess(c.roles) },
            { label: 'Requirement download', href: '/requirements/download', icon: 'bi-download', visible: (c) => hasReqAccess(c.roles) },
            { label: 'Norm Management', href: '/norms', icon: 'bi-bookmark-star', visible: (c) => hasReqAccess(c.roles) && canAccessNormManagement(c.roles) },
            { label: 'Standard Management', href: '/standards', icon: 'bi-list-check', visible: (c) => hasReqAccess(c.roles) && canAccessStandardManagement(c.roles) },
            { label: 'UseCase Management', href: '/usecases', icon: 'bi-diagram-3', visible: (c) => hasReqAccess(c.roles) && canAccessUseCaseManagement(c.roles) },
            { label: 'Releases', href: '/releases', icon: 'bi-tag', visible: (c) => hasReqAccess(c.roles) && canAccessReleases(c.roles) },
        ],
    },
    {
        key: 'risk',
        label: 'Risk',
        items: [
            // Users without risk access still reach the assessments they answer.
            { label: 'My assessments', href: '/riskassessment', icon: 'bi-clipboard-data', visible: (c) => !hasRiskAccess(c.roles) && c.roles.length > 0 },
            { label: 'Risk Management Overview', href: '/risks', icon: 'bi-exclamation-triangle-fill', visible: (c) => hasRiskAccess(c.roles) },
            { label: 'Risk Assessment', href: '/riskassessment', icon: 'bi-clipboard-data', visible: (c) => hasRiskAccess(c.roles) },
            { label: 'Reports', href: '/reports', icon: 'bi-bar-chart-fill', visible: (c) => hasRiskAccess(c.roles) },
            { label: 'Demand Management', href: '/demands', icon: 'bi-clipboard-plus', visible: (c) => hasRiskAccess(c.roles) },
            { label: 'Demand Classification', href: '/public-classification', icon: 'bi-funnel', visible: (c) => hasRiskAccess(c.roles) && hasClassificationAccess(c.roles) },
        ],
    },
    {
        key: 'compliance-admin',
        label: 'Administration',
        fold: true,
        items: [
            fromAdmin('/admin/requirements', { visible: isAdmin }),
            fromAdmin('/admin/requirement-export-templates', { visible: isAdmin }),
            fromAdmin('/admin/account-onboarding', { visible: (c) => canAccessAccountOnboarding(c.roles) }),
            fromAdmin('/import', { visible: isAdminOrChampion, shared: true }),
            fromAdmin('/export', { visible: isAdminOrChampion, shared: true }),
        ],
    },
];

const VULNERABILITIES: WorkspaceSection[] = [
    {
        key: 'assets',
        label: 'Assets',
        items: [
            ASSET_REGISTER,
            APPLICATION_REGISTER,
            { label: 'Integration Results', href: '/integrations', icon: 'bi-plugin' },
        ],
    },
    {
        key: 'tickets',
        label: 'Security Tickets',
        items: [
            { label: 'Security Tickets', href: '/security-tickets', icon: 'bi-shield-exclamation' },
        ],
    },
    {
        key: 'analyze',
        label: 'Analyze',
        items: [
            { label: 'Analytics', href: '/analytics', icon: 'bi-graph-up', title: 'Overview, Lense and Heatmap in one place', visible: hasVuln },
            { label: 'Account Aging', href: '/account-finding-age', icon: 'bi-hourglass-bottom', title: 'AWS accounts ranked by the age of their oldest still-open finding', visible: vulnAnd(isAdmin) },
        ],
    },
    {
        key: 'inventory',
        label: 'Inventory',
        items: [
            { label: 'System vulns', href: '/vulnerabilities/system', icon: 'bi-hdd', visible: vulnAnd(isAdminOrChampion) },
            { label: 'Domain vulns', href: '/vulnerabilities/domain', icon: 'bi-globe', visible: vulnAnd((c) => !has(c, 'ADMIN') && (has(c, 'SECCHAMPION') || c.domainCount > 0)) },
            { label: 'Account vulns', href: '/account-vulns', icon: 'bi-cloud', title: 'View vulnerabilities for your AWS accounts', visible: vulnAnd((c) => !has(c, 'ADMIN') && c.accountVulnsAvailable) },
            { label: 'WG vulns', href: '/wg-vulns', icon: 'bi-people-fill', title: 'View vulnerabilities for your workgroups', visible: vulnAnd((c) => !has(c, 'ADMIN') && (has(c, 'SECCHAMPION') || c.workgroupCount > 0)) },
            { label: 'Vulnerable products', href: '/products', icon: 'bi-box-seam', visible: hasVuln },
            { label: 'Installed products', href: '/installed-products', icon: 'bi-boxes', visible: hasVuln },
            { label: 'Outdated assets', href: '/outdated-assets', icon: 'bi-hourglass-split', visible: hasVuln },
            { label: 'End of life', href: '/vulnerabilities/eol', icon: 'bi-calendar-x', title: 'Operating systems and software on your systems that are end of life or approaching it', visible: hasVuln },
            { label: 'Internet-facing addresses', href: '/aws-public-ips', icon: 'bi-globe2', title: 'Register of imported AWS public IPs', visible: hasVuln },
            { label: 'PQC readiness', href: '/vulnerabilities/pqc', icon: 'bi-shield-lock', title: 'Post-quantum key exchange and certificate readiness of scanned TLS endpoints', visible: hasVuln },
            { label: 'GitHub', href: '/github-repos', icon: 'bi-github', title: 'GitHub repositories with their open high/critical Dependabot alerts', visible: hasVuln },
        ],
    },
    {
        key: 'workflow',
        label: 'Workflow',
        items: [
            { label: 'Exceptions', href: '/vulnerabilities/exceptions', icon: 'bi-x-circle', visible: hasVuln },
            { label: 'My Exception Requests', href: '/my-exception-requests', icon: 'bi-clipboard-check', visible: hasVuln },
            { label: 'Approve Exceptions', href: '/exception-approvals', icon: 'bi-shield-check', badge: 'pendingExceptions', visible: vulnAnd(isAdminOrChampion) },
            { label: 'AWS Sharing', href: '/admin/aws-account-sharing', icon: 'bi-share-fill', title: 'View and manage AWS account sharing rules across all users', visible: hasVuln },
            // Self-service view for users who own AWS accounts but have no vulnerability role.
            { label: 'AWS Sharing', href: '/aws-account-sharing', icon: 'bi-share-fill', title: 'Manage sharing of your AWS accounts with other users', visible: (c) => !hasVuln(c) && c.awsAccountCount > 0 },
        ],
    },
    {
        key: 'vuln-admin',
        label: 'Administration',
        fold: true,
        items: [
            fromAdmin('/admin/vulnerability-config', { visible: isAdmin }),
            fromAdmin('/admin/falcon-config', { visible: isAdmin }),
            fromAdmin('/admin/classification-rules', { visible: isAdmin }),
            fromAdmin('/scans', { visible: isAdmin }),
            fromAdmin('/admin/add-system', { visible: isAdmin }),
            fromAdmin('/import', { visible: isAdminOrChampion, shared: true }),
            fromAdmin('/export?type=assets', { visible: isAdminOrChampion, shared: true }),
            fromAdmin('/admin/ec2-compliance', { visible: isAdmin }),
        ],
    },
];

/** The ADMIN-only workspace: the global items the two domain workspaces did not take. */
const ADMINISTRATION: WorkspaceSection[] = [
    { key: 'overview', label: null, items: [fromAdmin('/admin')] },
    {
        key: 'users',
        label: 'Users & Access',
        items: [
            '/admin/user-management', '/workgroups', '/admin/user-mappings',
            '/admin/identity-providers', '/admin/mcp-api-keys',
        ].map((href) => fromAdmin(href)),
    },
    {
        key: 'system',
        label: 'System Configuration',
        items: [
            '/admin/email-config', '/admin/notification-settings', '/admin/chat-config',
            '/admin/github-config', '/admin/translation-config',
        ].map((href) => fromAdmin(href)),
    },
    { key: 'io', label: 'I/O', items: [fromAdmin('/admin/config-bundle')] },
    {
        key: 'monitoring',
        label: 'Monitoring',
        items: ['/notification-preferences', '/notification-logs'].map((href) => fromAdmin(href)),
    },
];

// The ISMS pages keep their own nav data in isms/ismsNav.ts; every entry carries the same
// role gate as the backend's @Secured list on /api/isms/**.
const canSeeIsmsGate: Gate = (c) => canSeeIsms(c.roles);
const ISMS: WorkspaceSection[] = ISMS_NAV.map((group) => ({
    ...group,
    items: group.items.map((item) => ({ ...item, visible: canSeeIsmsGate })),
}));

const DATA_PROTECTION: WorkspaceSection[] = DATA_PROTECTION_NAV.map((group) => ({
    ...group,
    items: group.items.map((item) => ({ ...item, visible: (c: NavContext) => canSeeDataProtection(c.roles) })),
}));

export const WORKSPACES: Record<WorkspaceId, WorkspaceSection[]> = {
    compliance: COMPLIANCE,
    vulnerabilities: VULNERABILITIES,
    isms: ISMS,
    dataprotection: DATA_PROTECTION,
    administration: ADMINISTRATION,
};

// Tab order: Vulnerabilities leads for everyone who can use it.
const ORDER: WorkspaceId[] = ['vulnerabilities', 'compliance', 'isms', 'dataprotection', 'administration'];

/** Sections of one workspace holding only what `ctx` may see; emptied sections drop out. */
export function sectionsFor(workspace: WorkspaceId, ctx: NavContext): WorkspaceSection[] {
    if (workspace === 'administration' && !isAdmin(ctx)) return [];
    return WORKSPACES[workspace]
        .map((section) => ({ ...section, items: section.items.filter((i) => !i.visible || i.visible(ctx)) }))
        .filter((section) => section.items.length > 0);
}

/** Workspaces whose tab shows: at least one visible page that is not shared. */
export function availableWorkspaces(ctx: NavContext): WorkspaceId[] {
    return ORDER.filter((id) => sectionsFor(id, ctx).some((s) => s.items.some((i) => !i.shared)));
}

/** The tab bar is pointless with a single choice. */
export function showWorkspaceTabs(available: WorkspaceId[]): boolean {
    return available.length > 1;
}

// Longest matching prefix wins, so /admin/requirements is Compliance while the
// rest of /admin is Administration. Paths not listed belong to no workspace.
const PATH_PREFIXES: Array<[string, WorkspaceId]> = [
    ['/requirements', 'compliance'], ['/norms', 'compliance'], ['/standards', 'compliance'],
    ['/usecases', 'compliance'], ['/releases', 'compliance'], ['/risks', 'compliance'],
    ['/riskassessment', 'compliance'], ['/risk-assessments', 'compliance'], ['/reports', 'compliance'],
    ['/demands', 'compliance'], ['/public-classification', 'compliance'],
    ['/admin/requirements', 'compliance'], ['/admin/requirement-export-templates', 'compliance'],
    ['/admin/account-onboarding', 'compliance'],
    ['/integrations', 'vulnerabilities'], ['/security-tickets', 'vulnerabilities'],
    ['/cyberdef', 'vulnerabilities'], ['/analytics', 'vulnerabilities'],
    ['/account-finding-age', 'vulnerabilities'], ['/vulnerabilities', 'vulnerabilities'],
    ['/vulnerability-statistics', 'vulnerabilities'], ['/vulnerability-heatmap', 'vulnerabilities'],
    ['/account-vulns', 'vulnerabilities'], ['/wg-vulns', 'vulnerabilities'],
    ['/products', 'vulnerabilities'], ['/installed-products', 'vulnerabilities'],
    ['/outdated-assets', 'vulnerabilities'], ['/github-repos', 'vulnerabilities'],
    ['/my-exception-requests', 'vulnerabilities'], ['/exception-approvals', 'vulnerabilities'],
    ['/aws-account-sharing', 'vulnerabilities'], ['/admin/aws-account-sharing', 'vulnerabilities'],
    ['/admin/vulnerability-config', 'vulnerabilities'], ['/admin/falcon-config', 'vulnerabilities'],
    ['/admin/classification-rules', 'vulnerabilities'], ['/scans', 'vulnerabilities'],
    ['/admin/add-system', 'vulnerabilities'], ['/admin/ec2-compliance', 'vulnerabilities'],
    ['/isms', 'isms'],
    ['/data-protection', 'dataprotection'],
    ['/admin', 'administration'],
];

function normalisePath(path: string): string {
    return (path.split(/[?#]/)[0] || '/').replace(/\/+$/, '') || '/';
}

/** The workspace a path belongs to, or `null` for shared and workspace-less pages. */
export function workspaceForPath(path: string): WorkspaceId | null {
    const current = normalisePath(path);
    let best: WorkspaceId | null = null;
    let bestLength = -1;
    for (const [prefix, workspace] of PATH_PREFIXES) {
        const matches = current === prefix || current.startsWith(prefix + '/');
        if (matches && prefix.length > bestLength) {
            best = workspace;
            bestLength = prefix.length;
        }
    }
    return best;
}

/**
 * The workspace to show: the one the URL names, else the last one chosen, else
 * the first available. Anything the user cannot use is passed over.
 */
export function resolveWorkspace(
    path: string,
    available: WorkspaceId[],
    stored: string | null,
): WorkspaceId {
    const fromPath = workspaceForPath(path);
    if (fromPath && available.includes(fromPath)) return fromPath;
    const remembered = available.find((id) => id === stored);
    return remembered ?? available[0] ?? 'compliance';
}

/** Where a tab click goes. */
export function workspaceLanding(workspace: WorkspaceId, ctx: NavContext): string {
    if (workspace === 'administration') return '/admin';
    if (workspace === 'vulnerabilities') return '/assets';
    if (workspace === 'isms') return '/isms';
    if (workspace === 'dataprotection') return '/data-protection';
    if (hasReqAccess(ctx.roles)) return '/requirements';
    if (ctx.roles.length > 0) return '/riskassessment';
    return '/assets';
}

/** The item `path` is on, within the sections shown. */
export function activeWorkspaceHref(sections: WorkspaceSection[], path: string): string | null {
    return activeHrefForPath(sections, path);
}

/** Key of the fold section holding `path`, so it can start open. */
export function openFoldKey(sections: WorkspaceSection[], path: string): string | null {
    const href = activeHrefForPath(sections, path);
    if (!href) return null;
    return sections.find((s) => s.fold && s.items.some((i) => i.href === href))?.key ?? null;
}

/** Read the remembered workspace; a UI preference only, never auth data. */
export function readStoredWorkspace(): string | null {
    try {
        return window.localStorage.getItem(WORKSPACE_STORAGE_KEY);
    } catch {
        return null;
    }
}

/** Remember the chosen workspace for pages that belong to none. */
export function storeWorkspace(workspace: WorkspaceId): void {
    try {
        window.localStorage.setItem(WORKSPACE_STORAGE_KEY, workspace);
    } catch {
        // Storage can be blocked; the preference is optional.
    }
}

/** Build the gate context from the shared `window.currentUser` payload. */
export function navContextFromUser(user: any): NavContext {
    return {
        roles: Array.isArray(user?.roles) ? user.roles : [],
        workgroupCount: user?.workgroupCount || 0,
        accountVulnsAvailable: user?.accountVulnsAvailable ?? false,
        awsAccountCount: user?.awsAccountCount || 0,
        domainCount: user?.domainCount || 0,
    };
}
