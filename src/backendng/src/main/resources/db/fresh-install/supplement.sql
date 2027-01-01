-- Applied once, after Hibernate has created the tables of an EMPTY database
-- (see FreshInstallSchema). Holds what only the Flyway migrations would otherwise create.
--
-- A new migration that adds an index, a constraint, a delete rule or seed data must be
-- repeated here. FreshInstallSchemaTest fails until "covers" names the newest migration.
-- covers: V324
--
-- Lines starting with "fk:" add foreign keys and delete rules (table, column, referenced table
-- and column, rule). Every statement is safe to run again after an interrupted first boot.

-- fk: alignment_session initiated_by users id RESTRICT
-- fk: alignment_session baseline_release_id releases id SET NULL
-- fk: alignment_reviewer session_id alignment_session id CASCADE
-- fk: alignment_reviewer user_id users id CASCADE
-- fk: alignment_snapshot session_id alignment_session id CASCADE
-- fk: alignment_snapshot baseline_snapshot_id requirement_snapshot id SET NULL
-- fk: alignment_snapshot current_snapshot_id requirement_snapshot id SET NULL
-- fk: requirement_review session_id alignment_session id CASCADE
-- fk: requirement_review reviewer_id alignment_reviewer id CASCADE
-- fk: requirement_review snapshot_id alignment_snapshot id CASCADE
-- fk: review_decision review_id requirement_review id CASCADE
-- fk: review_decision session_id alignment_session id CASCADE
-- fk: review_decision decided_by users id RESTRICT
-- fk: asset_compliance_history asset_id asset id CASCADE
-- fk: aws_public_ip asset_id asset id CASCADE
-- fk: workgroup_aws_account workgroup_id workgroup id CASCADE
-- fk: workgroup_aws_account created_by_id users id SET NULL
-- fk: aws_account_sharing_account sharing_id aws_account_sharing id CASCADE
-- fk: ai_suggestion_job risk_assessment_id risk_assessment id CASCADE
-- fk: ai_suggestion_job triggered_by_user_id users id RESTRICT
-- fk: ai_answer_suggestion job_id ai_suggestion_job id CASCADE
-- fk: ai_answer_suggestion risk_assessment_id risk_assessment id CASCADE
-- fk: ai_answer_suggestion requirement_id requirement id RESTRICT
-- fk: response ai_suggestion_id ai_answer_suggestion id SET NULL
-- fk: application_register_asset application_register_id application_register id CASCADE
-- fk: application_register_asset asset_id asset id CASCADE
-- fk: workgroup created_by_id users id SET NULL
-- fk: workgroup_ad_domain workgroup_id workgroup id CASCADE
-- fk: workgroup_ad_domain created_by_id users id SET NULL
-- fk: installed_product asset_id asset id CASCADE
-- fk: requirement_export_template_usage template_id requirement_export_template id SET NULL
-- fk: aws_account_risk_assessment risk_assessment_id risk_assessment id CASCADE
-- fk: github_repo_finding_snapshot github_repository_id github_repository id CASCADE
-- fk: github_repo_alert_exception github_repository_id github_repository id CASCADE
-- fk: github_repo_dependabot_alert github_repository_id github_repository id CASCADE
-- fk: vulnerability_exception_expiry_reminder exception_id vulnerability_exception id CASCADE
-- fk: user_profile_picture user_id users id CASCADE
-- fk: account_onboarding_choice question_id account_onboarding_question id CASCADE
-- fk: account_onboarding_rule created_by users id SET NULL
-- fk: account_onboarding_rule_choice rule_id account_onboarding_rule id CASCADE
-- fk: account_onboarding_rule_choice choice_id account_onboarding_choice id CASCADE
-- fk: account_onboarding_rule_usecase rule_id account_onboarding_rule id CASCADE
-- fk: account_onboarding_rule_usecase usecase_id usecase id CASCADE
-- fk: account_onboarding_invite risk_assessment_id risk_assessment id SET NULL
-- fk: account_onboarding_invite requestor_id users id SET NULL
-- fk: integration_scanner service_user_id users id RESTRICT
-- fk: integration_subject scanner_id integration_scanner id RESTRICT
-- fk: integration_subject asset_id asset id RESTRICT
-- fk: integration_subject github_repository_id github_repository id RESTRICT
-- fk: integration_run scanner_id integration_scanner id RESTRICT
-- fk: integration_run subject_id integration_subject id RESTRICT
-- fk: integration_finding subject_id integration_subject id RESTRICT
-- fk: integration_finding last_run_id integration_run id RESTRICT
-- fk: integration_finding vulnerability_id vulnerability id SET NULL
-- fk: integration_attachment finding_id integration_finding id RESTRICT
-- fk: integration_attachment run_id integration_run id RESTRICT
-- fk: crowdstrike_asset_identity asset_id asset id CASCADE
-- fk: risk_assessment aws_account_id aws_account id RESTRICT
-- fk: web_exposure subject_id integration_subject id RESTRICT
-- fk: web_exposure last_run_id integration_run id RESTRICT
-- fk: web_component subject_id integration_subject id RESTRICT
-- fk: web_component last_run_id integration_run id RESTRICT
-- fk: asset_ip_address asset_id asset id CASCADE
-- fk: requirement_comment requirement_id requirement id CASCADE
-- fk: requirement_comment release_id releases id CASCADE
-- fk: requirement_comment snapshot_id requirement_snapshot id CASCADE
-- fk: requirement_comment author_id users id SET NULL
-- fk: user_cleanup_run_item run_id user_cleanup_run id CASCADE
-- fk: supplier_assessment_invitation assessment_id risk_assessment id CASCADE
-- fk: supplier_assessment_invitation release_id releases id RESTRICT
-- fk: product_exception_batch_account batch_id product_exception_batch id CASCADE
-- fk: product_exception_batch_decision batch_id product_exception_batch id CASCADE
-- fk: cyberdef_ticket_resource ticket_id cyberdef_ticket id CASCADE
-- fk: cyberdef_ticket_event ticket_id cyberdef_ticket id CASCADE
-- fk: cyberdef_ticket_recipient ticket_id cyberdef_ticket id CASCADE
-- fk: cyberdef_ticket_notification ticket_id cyberdef_ticket id CASCADE
-- fk: pqc_observation asset_id asset id RESTRICT
-- fk: pqc_observation scanner_id integration_scanner id RESTRICT
-- fk: pqc_observation last_run_id integration_run id RESTRICT
-- fk: pqc_status_period asset_id asset id RESTRICT
-- fk: integration_privacy_summary subject_id integration_subject id RESTRICT
-- fk: integration_privacy_summary run_id integration_run id RESTRICT
-- fk: integration_privacy_category summary_id integration_privacy_summary id RESTRICT
-- fk: isms_document_version document_id isms_document id CASCADE
-- fk: isms_document_file version_id isms_document_version id CASCADE
-- fk: isms_control_requirement control_id isms_control id CASCADE
-- fk: isms_control_requirement requirement_id requirement id CASCADE
-- fk: isms_control_risk control_id isms_control id CASCADE
-- fk: isms_control_risk risk_id risk id CASCADE
-- fk: isms_control_document control_id isms_control id CASCADE
-- fk: isms_control_document document_id isms_document id CASCADE
-- fk: isms_risk_treatment risk_id risk id CASCADE
-- fk: isms_risk_treatment_control treatment_id isms_risk_treatment id CASCADE
-- fk: isms_risk_treatment_control control_id isms_control id CASCADE
-- fk: isms_corrective_action management_review_id isms_management_review id SET NULL
-- fk: isms_corrective_action control_id isms_control id SET NULL
-- fk: isms_audit_finding audit_id isms_audit id CASCADE
-- fk: isms_audit_finding control_id isms_control id SET NULL
-- fk: isms_audit_finding corrective_action_id isms_corrective_action id SET NULL
-- fk: isms_ai_job document_id isms_document id SET NULL
-- fk: isms_document_ai_review document_id isms_document id CASCADE
-- fk: isms_document_ai_review version_id isms_document_version id CASCADE
-- fk: isms_review_participant review_id isms_management_review id CASCADE
-- fk: isms_review_participant user_id users id CASCADE
-- fk: risk application_id application_register id RESTRICT
-- fk: isms_process_objective process_id isms_process id CASCADE
-- fk: isms_process_objective objective_id isms_objective id CASCADE
-- fk: isms_scope_exclusion_control exclusion_id isms_scope_exclusion id CASCADE
-- fk: isms_scope_exclusion_control control_id isms_control id CASCADE
-- fk: isms_interface party_id isms_interested_party id SET NULL
-- fk: isms_interface document_id isms_document id SET NULL
-- fk: isms_compliance_obligation party_id isms_interested_party id SET NULL
-- fk: isms_scope_reference document_id isms_document id CASCADE
-- fk: alignment_session release_id releases id CASCADE

ALTER TABLE vulnerability_exception ADD COLUMN IF NOT EXISTS batch_rule_key BINARY(32)
    GENERATED ALWAYS AS (CASE WHEN batch_id IS NOT NULL THEN
        UNHEX(SHA2(CONCAT(scope_value, ':', product_mode, ':', subject_value), 256)) END) VIRTUAL;
CREATE UNIQUE INDEX IF NOT EXISTS uq_batch_rule ON vulnerability_exception (batch_id, batch_rule_key);
CREATE UNIQUE INDEX IF NOT EXISTS uk_isms_scope_section_key ON isms_scope_section (section_key);
ALTER TABLE requirement_comment ADD CONSTRAINT IF NOT EXISTS ck_comment_target CHECK (
    (requirement_id IS NOT NULL) + (release_id IS NOT NULL) + (snapshot_id IS NOT NULL) = 1
);

CREATE INDEX IF NOT EXISTS idx_user_auth_source ON users (auth_source);
CREATE INDEX IF NOT EXISTS idx_snapshot_internal_id ON requirement_snapshot (internal_id);
CREATE INDEX IF NOT EXISTS idx_aws_sharing_account_account ON aws_account_sharing_account (aws_account_id);
CREATE INDEX IF NOT EXISTS idx_asset_crowdstrike_last_imported_at ON asset (crowdstrike_last_imported_at);
CREATE INDEX IF NOT EXISTS idx_vuln_source_import_ts ON vulnerability (source, import_timestamp);
CREATE INDEX IF NOT EXISTS idx_response_source ON response (source);
CREATE INDEX IF NOT EXISTS idx_installed_product_logical ON installed_product (asset_id, name(255), vendor(191), version(191));
CREATE INDEX IF NOT EXISTS idx_vuln_exception_covering ON vulnerability_exception (kind, expiration_date, subject, scope, subject_value(64), scope_value(64), asset_id);
CREATE INDEX IF NOT EXISTS idx_asset_ec2_agent_seen ON asset (cloud_instance_id(64), crowdstrike_agent_seen_at);
CREATE INDEX IF NOT EXISTS idx_asset_crowdstrike_hostname ON asset (crowdstrike_hostname);
CREATE INDEX IF NOT EXISTS idx_asset_ip_address_address ON asset_ip_address (ip_address);
CREATE INDEX IF NOT EXISTS idx_owner_mail_created ON owner_mail_notification (created_at);
CREATE INDEX IF NOT EXISTS idx_cs_enrollment_asset ON crowdstrike_enrollment_history (asset_id);
CREATE INDEX IF NOT EXISTS idx_vulnerability_cs_snapshot ON vulnerability (crowdstrike_snapshot_id);
CREATE INDEX IF NOT EXISTS idx_comment_requirement ON requirement_comment (requirement_id, created_at, id);
CREATE INDEX IF NOT EXISTS idx_comment_release ON requirement_comment (release_id, created_at, id);
CREATE INDEX IF NOT EXISTS idx_comment_snapshot ON requirement_comment (snapshot_id, created_at, id);
CREATE INDEX IF NOT EXISTS idx_cs_repair_operation ON crowdstrike_identity_repair (operation_id);
CREATE INDEX IF NOT EXISTS idx_cs_repair_source ON crowdstrike_identity_repair (source_asset_id);
CREATE INDEX IF NOT EXISTS idx_cs_repair_request_asset ON crowdstrike_repair_request (asset_id);
CREATE INDEX IF NOT EXISTS idx_asset_workgroups_workgroup_asset ON asset_workgroups (workgroup_id, asset_id);
CREATE INDEX IF NOT EXISTS idx_eol_finding_asset_status_date ON eol_finding (asset_id, status, eol_date);
CREATE INDEX IF NOT EXISTS idx_user_cleanup_run_started ON user_cleanup_run (started_at);
CREATE INDEX IF NOT EXISTS idx_supplier_delivery_due ON supplier_assessment_invitation (delivery_due_at);
CREATE INDEX IF NOT EXISTS idx_supplier_poll_due ON supplier_assessment_invitation (poll_due_at);
CREATE INDEX IF NOT EXISTS idx_batch_queue ON product_exception_batch (status, created);
CREATE INDEX IF NOT EXISTS idx_exception_batch ON vulnerability_exception (batch_id);
CREATE INDEX IF NOT EXISTS idx_isms_context_issue_kind ON isms_context_issue (kind);
CREATE INDEX IF NOT EXISTS idx_isms_document_status ON isms_document (status);
CREATE INDEX IF NOT EXISTS idx_isms_document_next_review ON isms_document (next_review_on);
CREATE INDEX IF NOT EXISTS idx_isms_document_version_document ON isms_document_version (document_id);
CREATE INDEX IF NOT EXISTS idx_isms_control_theme ON isms_control (theme);
CREATE INDEX IF NOT EXISTS idx_isms_risk_treatment_status ON isms_risk_treatment (status);
CREATE INDEX IF NOT EXISTS idx_isms_audit_status ON isms_audit (status);
CREATE INDEX IF NOT EXISTS idx_isms_corrective_action_status ON isms_corrective_action (status);
CREATE INDEX IF NOT EXISTS idx_isms_corrective_action_due ON isms_corrective_action (due_date);
CREATE INDEX IF NOT EXISTS idx_isms_audit_finding_audit ON isms_audit_finding (audit_id);
CREATE INDEX IF NOT EXISTS idx_isms_ai_job_status ON isms_ai_job (status);
CREATE INDEX IF NOT EXISTS idx_isms_ai_job_created ON isms_ai_job (created_at);
CREATE INDEX IF NOT EXISTS idx_isms_ai_review_document ON isms_document_ai_review (document_id);
CREATE INDEX IF NOT EXISTS idx_isms_ai_review_version ON isms_document_ai_review (version_id);
CREATE INDEX IF NOT EXISTS idx_isms_review_participant_user ON isms_review_participant (user_id);
CREATE INDEX IF NOT EXISTS idx_isms_scope_revision_date ON isms_scope_revision (revision_date);

INSERT INTO product_classification_rule (match_field, pattern, classification, priority, enabled, description, created_by, created_at, updated_at)
SELECT * FROM (
    SELECT 'PRODUCT_NAME' AS c0, 'app installer*' AS c1, 'INSTALLED' AS c2, 0 AS c3, TRUE AS c4, 'Microsoft Store App Installer is a real product' AS c5, 'seed' AS c6, NOW(6) AS c7, NOW(6) AS c8
    UNION ALL SELECT 'PRODUCT_NAME', '*installer service*',   'INSTALLED', 0, TRUE, 'e.g. Veeam Installer Service - a running Windows service', 'seed', NOW(6), NOW(6)
    UNION ALL SELECT 'PRODUCT_NAME', '*installer engine*',    'INSTALLED', 0, TRUE, 'installer engines are deployed components', 'seed', NOW(6), NOW(6)
    UNION ALL SELECT 'PRODUCT_NAME', '*setup service*',       'INSTALLED', 0, TRUE, 'deployed service, not a payload', 'seed', NOW(6), NOW(6)
    UNION ALL SELECT 'PRODUCT_NAME', '*setup engine*',        'INSTALLED', 0, TRUE, 'e.g. Veeam Setup Engine', 'seed', NOW(6), NOW(6)
    UNION ALL SELECT 'PRODUCT_NAME', '*setup sdk*',           'INSTALLED', 0, TRUE, 'e.g. ALI Setup SDK', 'seed', NOW(6), NOW(6)
    UNION ALL SELECT 'PRODUCT_NAME', '*setup wmi provider*',  'INSTALLED', 0, TRUE, 'e.g. Microsoft Visual Studio Setup WMI Provider', 'seed', NOW(6), NOW(6)
    UNION ALL SELECT 'PRODUCT_NAME', '*setup utilities*',     'INSTALLED', 0, TRUE, 'e.g. Zebra Setup Utilities', 'seed', NOW(6), NOW(6)
    UNION ALL SELECT 'PRODUCT_NAME', '*setuptools*',          'INSTALLED', 0, TRUE, 'python-setuptools is a real package with real CVEs', 'seed', NOW(6), NOW(6)
    UNION ALL SELECT 'PRODUCT_NAME', '* installer*',          'INSTALLER_ARTIFACT', 100, TRUE, 'Edge Installer (2659), Chrome Installer (227), Web Installer (124), Google Installer (36)', 'seed', NOW(6), NOW(6)
    UNION ALL SELECT 'PRODUCT_NAME', '* setup*',              'INSTALLER_ARTIFACT', 100, TRUE, 'Photon Setup (80), SQL Server Setup Bootstrapper (52)', 'seed', NOW(6), NOW(6)
    UNION ALL SELECT 'PRODUCT_NAME', 'setup',                 'INSTALLER_ARTIFACT', 100, TRUE, 'bare "setup" product name (137)', 'seed', NOW(6), NOW(6)
    UNION ALL SELECT 'PRODUCT_NAME', 'setup.exe*',            'INSTALLER_ARTIFACT', 100, TRUE, 'bare "Setup.exe" product name (5)', 'seed', NOW(6), NOW(6)
    UNION ALL SELECT 'INSTALL_PATH', '*/downloads/*',           'INSTALLER_ARTIFACT', 200, TRUE, 'payload sitting in a user Downloads folder', 'seed', NOW(6), NOW(6)
    UNION ALL SELECT 'INSTALL_PATH', '*/ccmcache/*',            'INSTALLER_ARTIFACT', 200, TRUE, 'SCCM download cache', 'seed', NOW(6), NOW(6)
    UNION ALL SELECT 'INSTALL_PATH', '*/appdata/local/temp/*',  'INSTALLER_ARTIFACT', 200, TRUE, 'per-user temp directory', 'seed', NOW(6), NOW(6)
    UNION ALL SELECT 'INSTALL_PATH', '*/windows/temp/*',        'INSTALLER_ARTIFACT', 200, TRUE, 'machine temp directory', 'seed', NOW(6), NOW(6)
    UNION ALL SELECT 'INSTALL_PATH', '*/$recycle.bin/*',        'INSTALLER_ARTIFACT', 200, TRUE, 'deleted payload still on disk', 'seed', NOW(6), NOW(6)
) AS seed
WHERE NOT EXISTS (SELECT 1 FROM product_classification_rule);

-- V323: Hibernate creates the tables; it drops no old constraint and seeds nothing, which a new database needs neither of.
ALTER TABLE integration_scanner ALTER COLUMN stale_after_hours SET DEFAULT 192;
