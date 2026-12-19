package com.secman.mcp

import com.secman.domain.McpPermission
import com.secman.domain.McpPermission.*

/**
 * Declarative tool -> permission mappings for MCP authorization.
 *
 * Both maps use "any of" semantics: a caller is authorized for a tool when its
 * effective permission set contains **at least one** of the permissions mapped to
 * that tool. A tool absent from a map is denied by that map.
 *
 * Two maps, deliberately, because the two gates have never been identical:
 *
 * - [LISTING] gates `tools/list` (via `McpToolRegistry.getAuthorizedTools`).
 * - [CALLING] gates `tools/call` (via `McpToolPermissionService.hasPermissionWithSet`).
 *
 * A tool must pass both to be usable end-to-end. They are colocated here so the
 * divergence is visible in one screen instead of spread over two 200-line `when`
 * blocks; the contents reproduce those blocks exactly.
 *
 * Coarse permission only — the fine-grained role check (ADMIN / VULN /
 * SECCHAMPION / ...) lives in each tool's `execute()`, see `McpToolGuards`.
 */
object McpToolPermissions {

    /**
     * Read-only ISMS tools. Both maps spell the names out so the OWASP gate can see each
     * registration; IsmsSupportTest fails if either map stops matching this list.
     */
    val ISMS_TOOLS = listOf(
        "get_isms_dashboard", "get_isms_statement_of_applicability",
        "list_isms_documents", "list_isms_corrective_actions", "list_isms_audits",
        "get_isms_scope_document", "preview_isms_scope_document",
    )

    /** ISMS scope document tools that change data; they need ISMS_WRITE and never approve. */
    val ISMS_WRITE_TOOLS = listOf(
        "update_isms_scope", "upsert_isms_scope_item", "delete_isms_scope_item",
        "upsert_isms_context_issue", "upsert_isms_interested_party", "upsert_isms_responsibility", "upsert_isms_objective",
        "suggest_isms_scope_items",
    )

    /** The one approval tool, behind its own permission. */
    val ISMS_APPROVE_TOOLS = listOf("approve_isms_scope_document")

    /** GitHub connection tools that change data; they need INTEGRATIONS_WRITE and ADMIN. */
    val GITHUB_CONNECTION_WRITE_TOOLS = listOf(
        "update_github_connection", "delete_github_connection", "set_github_connection_enabled",
    )

    private fun table(vararg groups: Pair<Set<McpPermission>, List<String>>): Map<String, Set<McpPermission>> =
        groups.flatMap { (permissions, tools) -> tools.map { it to permissions } }.toMap()

    /**
     * Permissions required for a tool to appear in `tools/list`.
     *
     * Only names of registered tools appear here: `McpToolRegistry.isToolAuthorized`
     * resolves the tool first and denies unknown names before consulting this map,
     * so entries for tools that do not exist would be unreachable.
     *
     * `application_register` is intentionally absent — it has never been mapped.
     */
    val LISTING: Map<String, Set<McpPermission>> = table(
        setOf(INTEGRATIONS_WRITE) to listOf("submit_integration_run", "submit_github_dependabot_snapshot"),
        setOf(INTEGRATIONS_READ, ASSETS_READ, INTEGRATIONS_WRITE) to listOf("list_integration_subjects"),
        setOf(INTEGRATIONS_READ) to listOf(
            "get_integration_summary", "list_integration_findings", "get_integration_finding",
            "list_integration_runs", "get_integration_run", "get_web_exposure_summary",
            "list_web_exposures", "list_web_components",
            // GitHub App connections (ADMIN checked in execute()); the secret-free reads.
            "list_github_connections", "get_github_connection", "test_github_connection",
            // GitHub webhook queue reads (ADMIN checked in execute()); never a secret or a payload.
            "list_github_webhook_deliveries", "get_github_webhook_status",
            // Dependabot edge collectors (ADMIN checked in execute()).
            "list_github_collectors",
        ),
        setOf(INTEGRATIONS_WRITE) to GITHUB_CONNECTION_WRITE_TOOLS,
        // GitHub owner resolution writes; ADMIN/VULN/SECCHAMPION (ADMIN for identity links) checked in execute().
        setOf(INTEGRATIONS_WRITE) to listOf(
            "run_github_owner_discovery", "confirm_github_repo_contact", "reject_github_repo_contact",
            "set_github_repo_owner_email", "create_github_identity_link", "delete_github_identity_link",
            "import_github_identity_links",
            "update_github_owner_email_mapping", "import_github_owner_email_mappings",
            "create_github_repo_alert_exception", "delete_github_repo_alert_exception",
        ),
        setOf(REQUIREMENTS_READ) to listOf(
            "get_requirements", "list_use_cases", "export_requirements",
            // Releases and alignment — ADMIN/RELEASE_MANAGER/REQ role checked in execute()
            "list_releases", "get_release", "compare_releases",
            "create_release", "delete_release", "set_release_status",
            "start_alignment", "submit_review", "get_alignment_status", "finalize_alignment",
        ),
        setOf(REQUIREMENTS_WRITE) to listOf(
            "add_requirement", "update_requirement", "set_requirement_use_cases",
            "create_use_case", "update_use_case",
            "delete_all_requirements", // ADMIN role also checked in execute()
        ),
        setOf(REQUIREMENTS_DELETE) to listOf("delete_requirement", "delete_use_case"),
        setOf(ASSESSMENTS_READ) to listOf(
            "list_aws_account_risk_assessments", // ADMIN role checked in execute()
            "list_risk_assessments", "get_risk_assessment_questionnaire", "get_risk_assessment_answers",
            "evaluate_risk_assessment", "get_risk_assessment_statistics", "get_ai_risk_assessment_job",
            // Read-only views of the onboarding rule set. ADMIN/SECCHAMPION checked in execute().
            "list_account_onboarding_rules", "preview_account_onboarding_rules",
        ),
        setOf(ASSESSMENTS_WRITE) to listOf("create_risk_assessment", "start_ai_risk_assessment", "manage_assessment_assignment"),
        setOf(ASSESSMENTS_EXECUTE) to listOf("save_risk_assessment_answers", "submit_risk_assessment"),
        setOf(USER_ACTIVITY) to listOf(
            // ADMIN role checked in execute() for all of these
            "list_users", "add_user", "delete_user",
            "import_user_mappings", "list_user_mappings", "get_user_access_overview",
            "list_owner_mail_notifications", "retry_owner_mail_notification",
            // Same group as import_user_mappings because it has the same side effect: it
            // onboards an account owner, mail included. ADMIN/SECCHAMPION checked in execute().
            "simulate_account_onboarding",
        ),
        setOf(ASSETS_READ) to listOf(
            "get_assets", "get_asset_profile", "get_all_assets_detail", "get_asset_complete_profile",
            // ADMIN role checked in execute()
            "delete_all_assets", "delete_asset", "delete_asset_not_seen", "asset_match_clear",
        ),
        setOf(ASSETS_WRITE) to listOf(
            "create_asset", "update_asset",
        ),
        setOf(SCANS_READ) to listOf(
            "get_scans", "search_products", "get_asset_scan_results",
        ),
        setOf(VULNERABILITIES_READ) to listOf(
            "get_vulnerabilities", "get_all_vulnerabilities_detail", "get_all_accessible_vulnerabilities",
            "list_products", "get_my_security_statistics",
            // Exception workflow — ownership/role checked per tool in execute()
            "create_exception_request", "get_my_exception_requests", "get_pending_exception_requests",
            "approve_exception_request", "reject_exception_request", "cancel_exception_request",
            "get_exception_request", "get_my_exception_request_summary",
            "preview_product_exception_batch", "submit_product_exception_batch", "get_product_exception_batch",
            "get_exception_request_statistics", "delete_exception_request",
            "reconcile_exception_requests", "list_vulnerability_exceptions",
            "delete_all_vulnerability_exceptions",
            "add_vulnerability",
            "get_vulnerability_heatmap", "refresh_vulnerability_heatmap",
            "get_top_accounts_by_finding_age",
            "get_crowdstrike_last_import",
            "deduplicate_vulnerabilities",
            "list_github_owner_email_mappings",
            "create_github_owner_email_mapping", "delete_github_owner_email_mapping",
            "discover_github_owner_email_mappings",
            // GitHub repository reads; ADMIN/VULN/SECCHAMPION checked in execute().
            "list_github_repositories", "get_github_repository", "list_github_repo_alerts", "get_github_summary",
            "list_github_import_runs", "get_github_import_run",
            // Owner resolution reads: ADMIN/VULN/SECCHAMPION (ADMIN for identity links) checked in execute().
            "list_github_repo_contacts", "list_github_identity_links",
            // Manual notifications: preview and the log are reads, ADMIN/VULN/SECCHAMPION checked in execute().
            "preview_github_repo_notifications", "list_github_repo_notifications", "list_github_repo_alert_exceptions",
        ),
        // The import starts a background run. It keeps its old permission and also accepts
        // INTEGRATIONS_WRITE; the old one is dropped one release after the announcement in docs/MCP.md.
        setOf(VULNERABILITIES_READ, INTEGRATIONS_WRITE) to listOf("import_github_repos"),
        setOf(VULNERABILITIES_READ, ASSETS_READ) to listOf(
            "get_asset_most_vulnerabilities", "get_overdue_assets",
        ),
        setOf(WORKGROUPS_WRITE) to listOf(
            "list_aws_account_sharing", "create_aws_account_sharing", "delete_aws_account_sharing",
            // ADMIN role checked in execute() for all of these
            "create_workgroup", "delete_workgroup",
            "assign_assets_to_workgroup", "assign_users_to_workgroup",
            "list_workgroup_aws_accounts", "add_workgroup_aws_account", "remove_workgroup_aws_account",
            "list_workgroup_ad_domains", "add_workgroup_ad_domain", "remove_workgroup_ad_domain",
            // Links AWS accounts to the workgroup named after their display name.
            // Same permission as add_workgroup_aws_account because it has the same
            // effect — it grants a workgroup access to an account's assets (rule #9).
            "link_workgroup_aws_accounts",
        ),
        setOf(NOTIFICATIONS_SEND) to listOf(
            // ADMIN role checked in execute() for all of these
            "send_admin_summary", "send_patch_notifications",
            "notify_new_accounts", "send_exception_expiry_reminders",
            "send_outdated_notifications", "send_vulnerability_notifications",
            "send_application_register_reminders",
            "send_github_repo_alerts", "send_github_repo_notifications",
            "notify_risk_assessment_respondent",
        ),
        setOf(SYSTEM_INFO) to listOf("get_secman_statistics"),
        setOf(ASSETS_READ, PERSONAL_INVENTORY_READ) to listOf("get_assets", "list_visible_accounts"),
        // Account tickets. The submit tools also require a CYBERDEF/ADMIN delegated user in
        // execute(); the respond tools are scoped to the caller's AWS accounts in the service.
        setOf(TICKETS_SUBMIT) to listOf(
            "create_cyberdef_ticket", "create_cyberdef_tickets", "list_cyberdef_tickets",
            "get_cyberdef_ticket", "get_cyberdef_ticket_updates", "set_cyberdef_ticket_status",
        ),
        setOf(TICKETS_RESPOND) to listOf(
            "list_my_security_tickets", "get_my_security_ticket", "update_my_security_ticket_status",
        ),
        setOf(TICKETS_SUBMIT, TICKETS_RESPOND) to listOf("add_cyberdef_ticket_comment"),
        setOf(ISMS_READ) to listOf(
            "get_isms_dashboard", "get_isms_statement_of_applicability",
            "list_isms_documents", "list_isms_corrective_actions", "list_isms_audits",
            "get_isms_scope_document", "preview_isms_scope_document",
        ),
        setOf(ISMS_WRITE) to listOf(
            "update_isms_scope", "upsert_isms_scope_item", "delete_isms_scope_item",
            "upsert_isms_context_issue", "upsert_isms_interested_party", "upsert_isms_responsibility", "upsert_isms_objective",
            "suggest_isms_scope_items",
        ),
        setOf(ISMS_APPROVE) to listOf("approve_isms_scope_document"),
    )

    /**
     * Permissions required to actually invoke a tool through `tools/call`.
     *
     * Unlike [LISTING] this map is consulted without a registry lookup, so entries
     * for tools that are not (yet) implemented are meaningful and kept.
     *
     * The [ToolCategories] defaults are written last so they win over any explicit
     * entry, and in reverse so the earliest category wins — together that reproduces
     * the top-to-bottom order of the `when` this replaced, where `list_users`
     * resolves to the ADMIN_TOOLS default rather than to USER_ACTIVITY.
     */
    val CALLING: Map<String, Set<McpPermission>> = buildMap {
        put("submit_integration_run", setOf(INTEGRATIONS_WRITE))
        put("submit_github_dependabot_snapshot", setOf(INTEGRATIONS_WRITE))
        put("list_integration_subjects", setOf(INTEGRATIONS_READ, ASSETS_READ, INTEGRATIONS_WRITE))
        putAll(listOf(
            "get_integration_summary", "list_integration_findings", "get_integration_finding",
            "list_integration_runs", "get_integration_run", "get_web_exposure_summary",
            "list_web_exposures", "list_web_components",
            "list_github_connections", "get_github_connection", "test_github_connection",
            "list_github_webhook_deliveries", "get_github_webhook_status", "list_github_collectors",
        ).associateWith { setOf(INTEGRATIONS_READ) })
        putAll(GITHUB_CONNECTION_WRITE_TOOLS.associateWith { setOf(INTEGRATIONS_WRITE) })
        putAll(listOf(
            "run_github_owner_discovery", "confirm_github_repo_contact", "reject_github_repo_contact",
            "set_github_repo_owner_email", "create_github_identity_link", "delete_github_identity_link",
            "import_github_identity_links",
            "update_github_owner_email_mapping", "import_github_owner_email_mappings",
            "create_github_repo_alert_exception", "delete_github_repo_alert_exception",
        ).associateWith { setOf(INTEGRATIONS_WRITE) })
        put("import_github_repos", setOf(VULNERABILITIES_READ, INTEGRATIONS_WRITE))
        putAll(table(
            setOf(ASSETS_READ) to listOf(
                "get_assets", "get_asset_profile", "search_assets",
                "get_all_assets_detail", "get_asset_complete_profile",
                "delete_all_assets", "delete_asset",
                // Same fail-closed gap as add_requirement/the six workgroup tools below:
                // present in LISTING, absent here, so tools/call denied them unconditionally.
                "asset_match_clear", "delete_asset_not_seen",
            ),
            setOf(ASSETS_WRITE) to listOf(
                "create_asset", "update_asset",
            ),
            // Was missing from CALLING entirely, so tools/call unconditionally denied
            // add_requirement regardless of caller — a fail-closed bug (functionality,
            // not authorization) uncovered while adding the role guard this tool was
            // also missing (see requireAnyRole call in AddRequirementTool.execute()).
            setOf(REQUIREMENTS_WRITE) to listOf(
                "add_requirement", "update_requirement", "set_requirement_use_cases",
                "create_use_case", "update_use_case",
                "delete_all_requirements", // ADMIN re-checked via context.isAdmin in execute()
            ),
            setOf(REQUIREMENTS_DELETE) to listOf("delete_requirement", "delete_use_case"),
            // Releases and alignment tools: same LISTING group as get_requirements.
            // They were listed but absent from CALLING, so tools/call denied them
            // unconditionally (visible in tools/list but uncallable) — the same
            // fail-closed shape as the add_requirement bug noted above. Each tool
            // re-checks its own roles in execute() (ADMIN/RELEASE_MANAGER, ADMIN/REQADMIN
            // for create+delete, REQ/ADMIN for submit_review) and calls requireDelegation.
            setOf(REQUIREMENTS_READ) to listOf(
                "get_requirements", "list_use_cases",
                "list_releases", "get_release", "compare_releases",
                "create_release", "delete_release", "set_release_status",
                "start_alignment", "submit_review", "get_alignment_status", "finalize_alignment",
            ),
            setOf(VULNERABILITIES_READ) to listOf(
                "get_vulnerabilities", "search_vulnerabilities",
                "get_all_vulnerabilities_detail", "get_asset_most_vulnerabilities",
                "get_all_accessible_vulnerabilities",
                "list_products", "get_my_security_statistics",
                "get_overdue_assets", "create_exception_request", "get_my_exception_requests",
                "get_pending_exception_requests", "approve_exception_request",
                "reject_exception_request", "cancel_exception_request",
                "get_exception_request", "get_my_exception_request_summary",
                "preview_product_exception_batch", "submit_product_exception_batch", "get_product_exception_batch",
                "get_exception_request_statistics", "delete_exception_request",
                "reconcile_exception_requests",
                "list_vulnerability_exceptions", "delete_all_vulnerability_exceptions",
                "add_vulnerability",
                "get_vulnerability_heatmap", "refresh_vulnerability_heatmap",
                "get_top_accounts_by_finding_age",
                "get_crowdstrike_last_import",
                "deduplicate_vulnerabilities",
                "list_github_owner_email_mappings",
                "create_github_owner_email_mapping", "delete_github_owner_email_mapping",
                "discover_github_owner_email_mappings",
                "list_github_repositories", "get_github_repository", "list_github_repo_alerts", "get_github_summary",
                "list_github_import_runs", "get_github_import_run",
                "list_github_repo_contacts", "list_github_identity_links",
                "preview_github_repo_notifications", "list_github_repo_notifications", "list_github_repo_alert_exceptions",
                // Also LISTING-only until now. refresh_ re-checks context.isAdmin;
                // get_ scopes every row through context.getFilterableAssetIds().
                "get_vulnerability_heatmap", "refresh_vulnerability_heatmap",
            ),
            // get_asset_scan_results moved here from ASSETS_READ so CALLING agrees with
            // LISTING. While they disagreed the tool was invisible in tools/list to a
            // caller holding only ASSETS_READ (a bare USER) yet fully callable by them —
            // a permission a reviewer reading tools/list would never think to check.
            setOf(SCANS_READ) to listOf(
                "get_scans", "get_scan_results", "search_products", "get_asset_scan_results",
            ),
            setOf(AUDIT_READ) to listOf(
                "get_audit_log", "search_audit_logs",
            ),
            setOf(TRANSLATION_USE) to listOf(
                "translate_requirement",
            ),
            setOf(FILES_READ) to listOf(
                "get_requirement_files", "download_file",
            ),
            setOf(USER_ACTIVITY) to listOf(
                "list_users", "add_user", "delete_user",
                "import_user_mappings", "list_user_mappings", "get_user_access_overview",
                "list_owner_mail_notifications", "retry_owner_mail_notification",
                "simulate_account_onboarding",
            ),
            setOf(ASSESSMENTS_READ) to listOf(
                "list_aws_account_risk_assessments",
                "list_risk_assessments", "get_risk_assessment_questionnaire", "get_risk_assessment_answers",
                "evaluate_risk_assessment", "get_risk_assessment_statistics", "get_ai_risk_assessment_job",
                "list_account_onboarding_rules", "preview_account_onboarding_rules",
            ),
            setOf(ASSESSMENTS_WRITE) to listOf("create_risk_assessment", "start_ai_risk_assessment", "manage_assessment_assignment"),
            setOf(ASSESSMENTS_EXECUTE) to listOf("save_risk_assessment_answers", "submit_risk_assessment"),
            setOf(WORKGROUPS_WRITE) to listOf(
                "list_aws_account_sharing", "create_aws_account_sharing", "delete_aws_account_sharing",
                "create_workgroup", "delete_workgroup",
                "assign_assets_to_workgroup", "assign_users_to_workgroup",
                // These six were in LISTING but absent here, so tools/call denied them
                // unconditionally — visible in tools/list yet uncallable. The same
                // fail-closed shape as the add_requirement bug noted above.
                "list_workgroup_aws_accounts", "add_workgroup_aws_account", "remove_workgroup_aws_account",
                "list_workgroup_ad_domains", "add_workgroup_ad_domain", "remove_workgroup_ad_domain",
                "link_workgroup_aws_accounts",
            ),
            setOf(NOTIFICATIONS_SEND) to listOf(
                "send_github_repo_alerts", "send_github_repo_notifications",
                // Same fail-closed gap: listed but never added to CALLING.
                "notify_new_accounts", "send_application_register_reminders",
                "send_exception_expiry_reminders", "send_outdated_notifications",
                "send_vulnerability_notifications",
                "notify_risk_assessment_respondent",
            ),
            setOf(SYSTEM_INFO) to listOf("get_secman_statistics"),
            setOf(TICKETS_SUBMIT) to listOf(
                "create_cyberdef_ticket", "create_cyberdef_tickets", "list_cyberdef_tickets",
                "get_cyberdef_ticket", "get_cyberdef_ticket_updates", "set_cyberdef_ticket_status",
            ),
            setOf(TICKETS_RESPOND) to listOf(
                "list_my_security_tickets", "get_my_security_ticket", "update_my_security_ticket_status",
            ),
            setOf(TICKETS_SUBMIT, TICKETS_RESPOND) to listOf("add_cyberdef_ticket_comment"),
            // ISMS reads; ADMIN/SECCHAMPION/ISMS_MANAGER is re-checked in each execute().
            setOf(ISMS_READ) to listOf(
                "get_isms_dashboard", "get_isms_statement_of_applicability",
                "list_isms_documents", "list_isms_corrective_actions", "list_isms_audits",
                "get_isms_scope_document", "preview_isms_scope_document",
            ),
            setOf(ISMS_WRITE) to listOf(
                "update_isms_scope", "upsert_isms_scope_item", "delete_isms_scope_item",
                "upsert_isms_context_issue", "upsert_isms_interested_party", "upsert_isms_responsibility", "upsert_isms_objective",
                "suggest_isms_scope_items",
            ),
            setOf(ISMS_APPROVE) to listOf("approve_isms_scope_document"),
        ))

        ToolCategories.CATEGORY_PERMISSIONS.reversed().forEach { (tools, unlocking) ->
            tools.forEach { put(it, unlocking) }
        }
        put("get_assets", setOf(ASSETS_READ, PERSONAL_INVENTORY_READ))
        put("list_visible_accounts", setOf(ASSETS_READ, PERSONAL_INVENTORY_READ))
    }

    /** True when [permissions] satisfies the "any of" requirement recorded in [table]. */
    fun allows(table: Map<String, Set<McpPermission>>, toolName: String, permissions: Set<McpPermission>): Boolean =
        table[toolName]?.any { it in permissions } == true
}
