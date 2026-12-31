/*
 * Data Protection navigation as data: the sidebar of the header workspace (assembled in
 * ../workspaceNav.ts) and the role gate, which mirrors @Secured on /api/processing-activities.
 * Kept free of JSX so the node:test tier can import it.
 */

export const DATA_PROTECTION_ROLES = ['ADMIN', 'DPMANAGER'] as const;

export const DATA_PROTECTION_NAV = [
    {
        key: 'records',
        label: 'Records',
        items: [{ label: 'Records of Processing', href: '/data-protection', icon: 'bi-person-lock' }],
    },
];

/** Whether the user may see the Data Protection workspace. */
export function canSeeDataProtection(roles: readonly string[]): boolean {
    return DATA_PROTECTION_ROLES.some((r) => roles.includes(r));
}
