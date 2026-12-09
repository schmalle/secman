package com.secman.domain

/**
 * Enumeration of MCP (Model Context Protocol) permissions.
 * Defines what operations an MCP client is authorized to perform.
 */
enum class McpPermission {
    /**
     * Read security requirements - allows get_requirements tool
     */
    REQUIREMENTS_READ,

    /**
     * Create/update security requirements - allows create_requirement, update_requirement tools
     */
    REQUIREMENTS_WRITE,

    /**
     * Delete security requirements - allows requirement deletion operations
     */
    REQUIREMENTS_DELETE,

    /**
     * Read risk assessments - allows get_risk_assessments tool
     */
    ASSESSMENTS_READ,

    /**
     * Execute new risk assessments - allows execute_risk_assessment tool
     */
    ASSESSMENTS_EXECUTE,

    /**
     * Create/update risk assessments - allows create/update assessment operations
     */
    ASSESSMENTS_WRITE,

    /**
     * Read/download requirement files - allows get_requirement_files, download_file tools
     */
    FILES_READ,

    /**
     * Read tags and categories - allows get_tags tool
     */
    TAGS_READ,

    /**
     * Read system information - allows system info tools
     */
    SYSTEM_INFO,

    /**
     * Read user activity - allows user activity monitoring tools
     */
    USER_ACTIVITY,

    /**
     * Use translation services - allows translate_requirement tool
     */
    TRANSLATION_USE,

    /**
     * Read audit logs (admin only) - allows get_audit_log tool
     */
    AUDIT_READ,

    /**
     * Read asset inventory - allows get_assets, get_asset_profile tools
     */
    ASSETS_READ,

    PERSONAL_INVENTORY_READ,

    /**
     * Create and update assets - allows create_asset, update_asset tools
     */
    ASSETS_WRITE,

    /**
     * Read scan data - allows get_scans, get_scan_results, search_products tools
     */
    SCANS_READ,

    /**
     * Read vulnerability data - allows get_vulnerabilities tool
     */
    VULNERABILITIES_READ,

    /** Read asset-scoped scanner subjects, findings, runs, and health summaries. */
    INTEGRATIONS_READ,

    /** Submit terminal snapshots for scanners assigned to the delegated service user. */
    INTEGRATIONS_WRITE,

    /**
     * Manage workgroups - allows create_workgroup, delete_workgroup, assign_assets_to_workgroup,
     * assign_users_to_workgroup MCP tools (admin only)
     */
    WORKGROUPS_WRITE,

    /**
     * Send notifications - allows send_admin_summary tool (admin only)
     */
    NOTIFICATIONS_SEND,

    /** Submit and steer cyber-defence account tickets (role CYBERDEF). */
    TICKETS_SUBMIT,

    /** Read and answer the account tickets of the accounts the user can see. */
    TICKETS_RESPOND,

    /** Read the ISMS workspace: dashboard, SoA, documents, audits, corrective actions. */
    ISMS_READ,

    /** Change the ISMS scope document and its registers through MCP (never approves). */
    ISMS_WRITE,

    /** Approve the ISMS scope document through MCP; every approval still needs `confirm: true`. */
    ISMS_APPROVE;

    /**
     * Get display name for UI
     */
    fun getDisplayName(): String {
        return when (this) {
            REQUIREMENTS_READ -> "Read Requirements"
            REQUIREMENTS_WRITE -> "Write Requirements"
            REQUIREMENTS_DELETE -> "Delete Requirements"
            ASSESSMENTS_READ -> "Read Assessments"
            ASSESSMENTS_EXECUTE -> "Execute Assessments"
            ASSESSMENTS_WRITE -> "Write Assessments"
            FILES_READ -> "Read Files"
            TAGS_READ -> "Read Tags"
            SYSTEM_INFO -> "System Information"
            USER_ACTIVITY -> "User Activity"
            TRANSLATION_USE -> "Use Translations"
            AUDIT_READ -> "Read Audit Logs"
            PERSONAL_INVENTORY_READ -> "Read personal inventory"
            ASSETS_READ -> "Read Assets"
            ASSETS_WRITE -> "Write Assets"
            SCANS_READ -> "Read Scans"
            VULNERABILITIES_READ -> "Read Vulnerabilities"
            INTEGRATIONS_READ -> "Read Integration Results"
            INTEGRATIONS_WRITE -> "Submit Integration Runs"
            WORKGROUPS_WRITE -> "Manage Workgroups"
            NOTIFICATIONS_SEND -> "Send Notifications"
            TICKETS_SUBMIT -> "Submit Account Tickets"
            TICKETS_RESPOND -> "Respond to Account Tickets"
            ISMS_READ -> "Read ISMS"
            ISMS_WRITE -> "Edit ISMS scope document"
            ISMS_APPROVE -> "Approve ISMS scope document"
        }
    }

    /**
     * Get description for UI
     */
    fun getDescription(): String {
        return when (this) {
            REQUIREMENTS_READ -> "View and search security requirements"
            REQUIREMENTS_WRITE -> "Create and update security requirements"
            REQUIREMENTS_DELETE -> "Delete security requirements"
            ASSESSMENTS_READ -> "View risk assessments and results"
            ASSESSMENTS_EXECUTE -> "Run new risk assessments"
            ASSESSMENTS_WRITE -> "Create and update risk assessments"
            FILES_READ -> "Download requirement files and attachments"
            TAGS_READ -> "View tags and categories"
            SYSTEM_INFO -> "Access system information and statistics"
            USER_ACTIVITY -> "Monitor user activity and sessions"
            TRANSLATION_USE -> "Translate requirements to different languages"
            AUDIT_READ -> "View MCP server audit logs (admin only)"
            PERSONAL_INVENTORY_READ -> "Read visible accounts and assets"
            ASSETS_READ -> "View and search asset inventory"
            ASSETS_WRITE -> "Create and update assets in the inventory"
            SCANS_READ -> "View scan data and results"
            VULNERABILITIES_READ -> "View vulnerability information"
            INTEGRATIONS_READ -> "View asset-scoped scanner findings, runs, and health"
            INTEGRATIONS_WRITE -> "Submit scanner results for assigned integration subjects"
            WORKGROUPS_WRITE -> "Create, delete, and manage workgroup memberships (admin only)"
            NOTIFICATIONS_SEND -> "Send admin summary emails and trigger notifications (admin only)"
            TICKETS_SUBMIT -> "Create, track and close cyber-defence account tickets (CYBERDEF)"
            TICKETS_RESPOND -> "View and update the account tickets for your own accounts"
            ISMS_READ -> "View the ISMS dashboard, Statement of Applicability, documents, audits and corrective actions"
            ISMS_WRITE -> "Edit the ISMS scope document, its registers, context, roles and objectives"
            ISMS_APPROVE -> "Approve the ISMS scope document (same completeness and two-person rules as the UI)"
        }
    }

    /**
     * Check if permission requires admin role
     */
    fun requiresAdmin(): Boolean {
        return when (this) {
            AUDIT_READ, USER_ACTIVITY, SYSTEM_INFO, WORKGROUPS_WRITE, NOTIFICATIONS_SEND -> true
            else -> false
        }
    }
}
