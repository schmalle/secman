import React, { useState, useEffect } from 'react';
import { connectToBadgeUpdates } from '../services/exceptionBadgeService';
import { filterAdminNav, type AdminNavGroup } from './adminNav';
import {
    activeWorkspaceHref,
    availableWorkspaces,
    navContextFromUser,
    openFoldKey,
    readStoredWorkspace,
    resolveWorkspace,
    sectionsFor,
    storeWorkspace,
    type NavContext,
    type WorkspaceId,
    type WorkspaceItem,
    type WorkspaceSection,
} from './workspaceNav';

const EMPTY_CONTEXT: NavContext = navContextFromUser(null);
const LINK_CLASS = 'd-flex align-items-center p-2 text-dark text-decoration-none rounded hover-bg-secondary';

/** One Administration group. A filter overrides the fold: a hit is no use hidden behind a closed group. */
const AdminGroup = ({ group, activeHref, open, onToggle }: {
    group: AdminNavGroup;
    activeHref: string | null;
    open: boolean;
    onToggle: () => void;
}) => (
    <>
        {group.label && (
            <li>
                <button type="button" className="admin-nav-group" aria-expanded={open} onClick={onToggle}>
                    <span>{group.label}</span>
                    {!open && <span className="admin-nav-count">{group.items.length}</span>}
                </button>
            </li>
        )}
        {open && group.items.map((item) => (
            <li key={item.href}>
                <a
                    href={item.href}
                    title={item.title}
                    className={
                        'admin-nav-item d-flex align-items-center p-2 text-decoration-none'
                        + (item.href === activeHref ? ' sidebar-item-active' : '')
                    }
                    aria-current={item.href === activeHref ? 'page' : undefined}
                >
                    <i className={`bi ${item.icon} me-2`}></i> {item.label}
                </a>
            </li>
        ))}
    </>
);

/** The Administration workspace: a filter field and a fold with one open group at a time. */
const AdminWorkspaceNav = ({ sections, activeHref }: { sections: WorkspaceSection[]; activeHref: string | null }) => {
    const [adminQuery, setAdminQuery] = useState('');
    const [openAdminGroup, setOpenAdminGroup] = useState<string | null>(
        () => sections.find((s) => s.items.some((i) => i.href === activeHref))?.key ?? null,
    );
    const visibleAdminGroups = filterAdminNav(sections, adminQuery);

    return (
        <li className="admin-nav">
            <div className="admin-nav-filter">
                <i className="bi bi-search" aria-hidden="true"></i>
                <input
                    type="search"
                    value={adminQuery}
                    onChange={(e) => setAdminQuery(e.target.value)}
                    placeholder="Filter"
                    aria-label="Filter admin menu"
                />
            </div>
            <ul className="list-unstyled mb-0">
                {visibleAdminGroups.length === 0 && (
                    <li className="admin-nav-empty">Nothing matches “{adminQuery.trim()}”</li>
                )}
                {visibleAdminGroups.map((group) => (
                    <AdminGroup
                        key={group.key}
                        group={group}
                        activeHref={activeHref}
                        open={adminQuery.trim() !== '' || group.label === null || openAdminGroup === group.key}
                        onToggle={() => setOpenAdminGroup(openAdminGroup === group.key ? null : group.key)}
                    />
                ))}
            </ul>
        </li>
    );
};

/** One link; the Approve Exceptions entry carries the pending count. */
const SidebarLink = ({ item, active, pending }: { item: WorkspaceItem; active: boolean; pending: number }) => (
    <li>
        <a
            href={item.href}
            title={item.title}
            className={LINK_CLASS + (active ? ' sidebar-item-active' : '')}
            aria-current={active ? 'page' : undefined}
        >
            <i className={`bi ${item.icon} me-2`}></i> {item.label}
            {item.badge === 'pendingExceptions' && pending > 0 && (
                <span className="badge bg-danger ms-auto" title={`${pending} pending approval${pending > 1 ? 's' : ''}`}>
                    {pending}
                </span>
            )}
        </a>
    </li>
);

/** A labelled group of links, or a closed-by-default fold for the Administration entries. */
const SidebarSection = ({ section, activeHref, pending, open, onToggle }: {
    section: WorkspaceSection;
    activeHref: string | null;
    pending: number;
    open: boolean;
    onToggle: () => void;
}) => {
    const links = (
        <ul className="list-unstyled ps-2">
            {section.items.map((item) => (
                <SidebarLink key={item.href} item={item} active={item.href === activeHref} pending={pending} />
            ))}
        </ul>
    );
    if (!section.fold) {
        return (
            <li>
                {section.label && <div className="sidebar-subsection-header">{section.label}</div>}
                {links}
            </li>
        );
    }
    return (
        <li>
            <button type="button" className="admin-nav-group" aria-expanded={open} onClick={onToggle}>
                <span>{section.label}</span>
                {!open && <span className="admin-nav-count">{section.items.length}</span>}
                <i className={`bi ${open ? 'bi-chevron-down' : 'bi-chevron-right'} ms-auto`}></i>
            </button>
            {open && links}
        </li>
    );
};

/** Roles, resolved workspace, open fold and pending-exception count for the sidebar. */
const useSidebarState = () => {
    const [ctx, setCtx] = useState<NavContext>(EMPTY_CONTEXT);
    const [workspace, setWorkspace] = useState<WorkspaceId>('compliance');
    const [path, setPath] = useState<string>('');
    const [openFold, setOpenFold] = useState<string | null>(null);
    const [pendingExceptionCount, setPendingExceptionCount] = useState<number>(0);

    const rolesKey = ctx.roles.join(',');

    // Roles come from the same payload the header reads. `window` does not exist
    // during Astro's server render, hence the effect.
    useEffect(() => {
        const load = () => setCtx(navContextFromUser((window as any).currentUser));
        load();
        window.addEventListener('userLoaded', load);
        return () => window.removeEventListener('userLoaded', load);
    }, []);

    // The header derives the workspace from the same URL, so the two always agree.
    useEffect(() => {
        const current = window.location.pathname;
        const resolved = resolveWorkspace(current, availableWorkspaces(ctx), readStoredWorkspace());
        setPath(current);
        setWorkspace(resolved);
        setOpenFold(openFoldKey(sectionsFor(resolved, ctx), current));
    }, [rolesKey, ctx.workgroupCount, ctx.domainCount, ctx.awsAccountCount, ctx.accountVulnsAvailable]);

    // A page that names its workspace becomes the remembered one.
    useEffect(() => {
        if (path && availableWorkspaces(ctx).includes(workspace)) storeWorkspace(workspace);
    }, [workspace, path]);

    // One SSE connection serves the sidebar badge and, via a window event, the header tab.
    useEffect(() => {
        const canApprove = ctx.roles.includes('ADMIN') || ctx.roles.includes('SECCHAMPION');
        if (!canApprove) {
            setPendingExceptionCount(0);
            return;
        }
        return connectToBadgeUpdates((count) => setPendingExceptionCount(count));
    }, [rolesKey]);

    useEffect(() => {
        (window as any).secmanPendingExceptions = pendingExceptionCount;
        window.dispatchEvent(new CustomEvent('secman:pending-exceptions', { detail: pendingExceptionCount }));
    }, [pendingExceptionCount]);

    return { ctx, workspace, path, openFold, setOpenFold, pendingExceptionCount };
};

/** The workspace's pages, chosen by the URL and the user's roles. */
const Sidebar = () => {
    const { ctx, workspace, path, openFold, setOpenFold, pendingExceptionCount } = useSidebarState();
    const isAdmin = ctx.roles.includes('ADMIN');
    const sections = sectionsFor(workspace, ctx);
    const activeHref = activeWorkspaceHref(sections, path);

    return (
        <nav id="sidebar" className="bg-light border-end" aria-label="Section navigation">
            <div className="sidebar-header p-3">
                <h3> </h3>
            </div>

            <ul className="list-unstyled components p-2">
                {workspace === 'administration'
                    ? <AdminWorkspaceNav sections={sections} activeHref={activeHref} />
                    : sections.map((section) => (
                        <SidebarSection
                            key={section.key}
                            section={section}
                            activeHref={activeHref}
                            pending={pendingExceptionCount}
                            open={openFold === section.key}
                            onToggle={() => setOpenFold(openFold === section.key ? null : section.key)}
                        />
                    ))}

                {/* Self-service Workgroups link for non-admins; admins reach it in the Administration workspace. */}
                {!isAdmin && (
                    <li>
                        <a href="/workgroups" className={LINK_CLASS + (path === '/workgroups' ? ' sidebar-item-active' : '')}
                            title="Create a workgroup or manage workgroups you are a member of">
                            <i className="bi bi-diagram-2 me-2"></i> Workgroups
                            {ctx.workgroupCount > 0 && (
                                <span className="badge bg-secondary ms-auto">{ctx.workgroupCount}</span>
                            )}
                        </a>
                    </li>
                )}
                <li>
                    <a href="/about" className={LINK_CLASS + (path === '/about' ? ' sidebar-item-active' : '')}>
                        <i className="bi bi-info-circle me-2"></i> About
                    </a>
                </li>
            </ul>
        </nav>
    );
};

export default Sidebar;

// Editorial Design System styling
const styles = `
#sidebar {
    min-width: 250px;
    max-width: 250px;
    min-height: 100vh;
    transition: all 0.3s;
    background-color: var(--scand-bg-sidebar);
    /* No divider. The rail sits on the same canvas as the content; separation
       comes from the left margin of the content column, not from a rule. */
    border-right: 0 !important;
}

#sidebar.active {
    margin-left: -250px;
}

.hover-bg-secondary:hover {
    background-color: var(--scand-sidebar-hover-bg);
}

/* Consistent font size for all top-level sidebar items */
#sidebar .components > li > a {
    font-size: var(--scand-label-size);
    font-weight: var(--scand-label-weight);
    text-transform: uppercase;
    letter-spacing: var(--scand-label-tracking);
    color: var(--scand-text-secondary);
}

.sidebar-section-header {
    font-size: var(--scand-label-size);
    font-weight: var(--scand-label-weight);
    text-transform: uppercase;
    color: var(--scand-text-secondary);
    padding: 12px 8px 6px 8px;
    margin-top: 8px;
    letter-spacing: var(--scand-label-tracking);
    background-color: var(--scand-sidebar-section-bg);
}

.sidebar-section-header:first-child {
    margin-top: 0;
}

.sidebar-section-header-clickable {
    font-size: 0.75rem;
    font-weight: 600;
    text-transform: uppercase;
    color: var(--scand-text-secondary);
    padding: 12px 8px 8px 8px;
    margin-top: 8px;
    letter-spacing: var(--scand-label-tracking);
    background-color: var(--scand-sidebar-section-bg);
    transition: all var(--scand-transition-normal);
}

.sidebar-section-header-clickable:hover {
    background-color: var(--scand-sidebar-hover-bg);
    color: var(--scand-text-primary);
}

/*
 * The active item — a blue tint with a left accent bar. This is the one place
 * the rail uses colour, so it reads as position rather than decoration.
 */
#sidebar a.sidebar-item-active {
    background-color: var(--scand-sidebar-active-bg);
    box-shadow: inset 3px 0 0 0 var(--scand-sidebar-active-bar);
    color: var(--scand-text-primary) !important;
    font-weight: var(--scand-font-weight-semibold);
}

/*
 * Subsection label inside an expanded section — Vulnerability Management's
 * Analyze / Inventory / Workflow groups. The ADMIN rail used to share this rule
 * under a second class name; its groups are now buttons (.admin-nav-group), so
 * only the generic name is left.
 */
.sidebar-subsection-header {
    font-size: 0.7rem;
    font-weight: 500;
    text-transform: uppercase;
    color: var(--scand-text-secondary);
    padding: 8px 8px 4px 8px;
    margin-top: 12px;
    letter-spacing: var(--scand-label-tracking);
    border-bottom: 1px solid var(--scand-border);
}

/* ========================================================================
   ADMIN rail — filter and fold (design 1b)
   ======================================================================== */

.admin-nav {
    padding-bottom: 8px;
}

/*
 * The filter field. A tinted well rather than a bordered input: the rail sits on
 * the page canvas, and a boxed control here would read as a form.
 */
.admin-nav-filter {
    display: flex;
    align-items: center;
    gap: 8px;
    background-color: var(--scand-bg-hover);
    padding: 6px 10px;
    margin: 8px 8px 6px 8px;
}

.admin-nav-filter i {
    font-size: 0.8rem;
    color: var(--scand-text-secondary);
}

.admin-nav-filter input {
    width: 100%;
    border: 0;
    background: transparent;
    outline: none;
    font-family: var(--scand-font-family);
    font-size: 0.9rem;
    color: var(--scand-text-primary);
}

.admin-nav-filter input::placeholder {
    color: var(--scand-text-secondary);
}

/* A group heading is now a control, so it is a <button> — stripped back to type. */
.admin-nav-group {
    display: flex;
    align-items: center;
    width: 100%;
    background: none;
    border: 0;
    text-align: left;
    cursor: pointer;
    font-size: 0.7rem;
    font-weight: 500;
    text-transform: uppercase;
    letter-spacing: var(--scand-label-tracking);
    color: var(--scand-text-secondary);
    padding: 14px 8px 5px 8px;
    transition: color var(--scand-transition-fast);
}

.admin-nav-group:hover,
.admin-nav-group:focus-visible {
    color: var(--scand-text-primary);
}

/* How many entries are folded away. Letterspacing off — it is a number, not a label. */
.admin-nav-count {
    margin-left: auto;
    letter-spacing: 0;
    font-size: 0.7rem;
    color: var(--scand-text-secondary);
}

.admin-nav-item {
    color: var(--scand-text-secondary);
    padding-left: 1rem !important;
}

.admin-nav-item i {
    color: var(--scand-text-secondary);
}

.admin-nav-item:hover {
    background-color: var(--scand-sidebar-hover-bg);
    color: var(--scand-text-primary);
}

/* The one place the rail uses colour, matching the active-row rule above. */
.admin-nav-item.sidebar-item-active i {
    color: var(--scand-sidebar-active-bar);
}

.admin-nav-empty {
    font-size: 0.85rem;
    font-style: italic;
    color: var(--scand-text-secondary);
    padding: 6px 8px 6px 16px;
}
`;

// Inject styles into the head
if (typeof window !== 'undefined') {
    const styleSheet = document.createElement("style");
    styleSheet.type = "text/css";
    styleSheet.innerText = styles;
    document.head.appendChild(styleSheet);
}
