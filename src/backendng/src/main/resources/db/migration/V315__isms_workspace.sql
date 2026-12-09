-- ISMS workspace (ISO/IEC 27001:2022 clauses 4-10). See docs/ISMS.md.
-- Long free text is TEXT; enums are VARCHAR names, matching the JPA entities.

CREATE TABLE isms_scope (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    scope_statement TEXT NULL,
    boundaries TEXT NULL,
    exclusions TEXT NULL,
    version VARCHAR(50) NULL,
    status VARCHAR(20) NOT NULL,
    approved_by VARCHAR(255) NULL,
    approved_at DATETIME(6) NULL,
    updated_by VARCHAR(255) NULL,
    updated_at DATETIME(6) NOT NULL
);

CREATE TABLE isms_context_issue (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    kind VARCHAR(20) NOT NULL,
    title VARCHAR(255) NOT NULL,
    description TEXT NULL,
    impact VARCHAR(20) NOT NULL,
    treatment TEXT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    INDEX idx_isms_context_issue_kind (kind)
);

CREATE TABLE isms_interested_party (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(255) NOT NULL,
    category VARCHAR(20) NOT NULL,
    requirements TEXT NULL,
    addressed_by TEXT NULL,
    in_scope BOOLEAN NOT NULL DEFAULT TRUE,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL
);

CREATE TABLE isms_responsibility (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    role_name VARCHAR(255) NOT NULL,
    responsibilities TEXT NULL,
    assignee VARCHAR(255) NULL,
    deputy VARCHAR(255) NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL
);

CREATE TABLE isms_document (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    doc_code VARCHAR(40) NOT NULL,
    title VARCHAR(255) NOT NULL,
    doc_type VARCHAR(20) NOT NULL,
    classification VARCHAR(20) NOT NULL,
    owner VARCHAR(255) NULL,
    description TEXT NULL,
    status VARCHAR(20) NOT NULL,
    current_version VARCHAR(40) NULL,
    review_interval_months INT NOT NULL,
    last_reviewed_on DATE NULL,
    next_review_on DATE NULL,
    submitted_by VARCHAR(255) NULL,
    approved_by VARCHAR(255) NULL,
    approved_at DATETIME(6) NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    UNIQUE KEY uk_isms_document_code (doc_code),
    INDEX idx_isms_document_status (status),
    INDEX idx_isms_document_next_review (next_review_on)
);

CREATE TABLE isms_document_version (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    document_id BIGINT NOT NULL,
    version_label VARCHAR(40) NOT NULL,
    filename VARCHAR(255) NOT NULL,
    content_type VARCHAR(120) NOT NULL,
    size_bytes BIGINT NOT NULL,
    sha256 CHAR(64) NOT NULL,
    change_note VARCHAR(1000) NULL,
    uploaded_by VARCHAR(255) NOT NULL,
    uploaded_at DATETIME(6) NOT NULL,
    INDEX idx_isms_document_version_document (document_id),
    CONSTRAINT fk_isms_document_version_document FOREIGN KEY (document_id) REFERENCES isms_document(id) ON DELETE CASCADE
);

-- The bytes live in their own table so that listing versions never loads a blob.
CREATE TABLE isms_document_file (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    version_id BIGINT NOT NULL,
    content LONGBLOB NOT NULL,
    UNIQUE KEY uk_isms_document_file_version (version_id),
    CONSTRAINT fk_isms_document_file_version FOREIGN KEY (version_id) REFERENCES isms_document_version(id) ON DELETE CASCADE
);

CREATE TABLE isms_control (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    control_ref VARCHAR(10) NOT NULL,
    sort_order INT NOT NULL,
    title VARCHAR(255) NOT NULL,
    theme VARCHAR(20) NOT NULL,
    applicable BOOLEAN NOT NULL DEFAULT TRUE,
    justification TEXT NULL,
    implementation_status VARCHAR(20) NOT NULL DEFAULT 'NOT_STARTED',
    owner VARCHAR(255) NULL,
    evidence TEXT NULL,
    last_reviewed_on DATE NULL,
    updated_by VARCHAR(255) NULL,
    updated_at DATETIME(6) NULL,
    UNIQUE KEY uk_isms_control_ref (control_ref),
    INDEX idx_isms_control_theme (theme)
);

-- Link tables cascade at the database level, so deleting a requirement, risk or document
-- elsewhere in secman silently drops the SoA link instead of failing on the foreign key.
CREATE TABLE isms_control_requirement (
    control_id BIGINT NOT NULL,
    requirement_id BIGINT NOT NULL,
    PRIMARY KEY (control_id, requirement_id),
    CONSTRAINT fk_isms_control_requirement_control FOREIGN KEY (control_id) REFERENCES isms_control(id) ON DELETE CASCADE,
    CONSTRAINT fk_isms_control_requirement_requirement FOREIGN KEY (requirement_id) REFERENCES requirement(id) ON DELETE CASCADE
);

CREATE TABLE isms_control_risk (
    control_id BIGINT NOT NULL,
    risk_id BIGINT NOT NULL,
    PRIMARY KEY (control_id, risk_id),
    CONSTRAINT fk_isms_control_risk_control FOREIGN KEY (control_id) REFERENCES isms_control(id) ON DELETE CASCADE,
    CONSTRAINT fk_isms_control_risk_risk FOREIGN KEY (risk_id) REFERENCES risk(id) ON DELETE CASCADE
);

CREATE TABLE isms_control_document (
    control_id BIGINT NOT NULL,
    document_id BIGINT NOT NULL,
    PRIMARY KEY (control_id, document_id),
    CONSTRAINT fk_isms_control_document_control FOREIGN KEY (control_id) REFERENCES isms_control(id) ON DELETE CASCADE,
    CONSTRAINT fk_isms_control_document_document FOREIGN KEY (document_id) REFERENCES isms_document(id) ON DELETE CASCADE
);

CREATE TABLE isms_risk_treatment (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    risk_id BIGINT NOT NULL,
    treatment_option VARCHAR(20) NOT NULL,
    description TEXT NULL,
    owner VARCHAR(255) NULL,
    due_date DATE NULL,
    status VARCHAR(20) NOT NULL,
    residual_risk_level VARCHAR(20) NULL,
    accepted_by VARCHAR(255) NULL,
    accepted_at DATETIME(6) NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    INDEX idx_isms_risk_treatment_status (status),
    CONSTRAINT fk_isms_risk_treatment_risk FOREIGN KEY (risk_id) REFERENCES risk(id) ON DELETE CASCADE
);

CREATE TABLE isms_risk_treatment_control (
    treatment_id BIGINT NOT NULL,
    control_id BIGINT NOT NULL,
    PRIMARY KEY (treatment_id, control_id),
    CONSTRAINT fk_isms_rtc_treatment FOREIGN KEY (treatment_id) REFERENCES isms_risk_treatment(id) ON DELETE CASCADE,
    CONSTRAINT fk_isms_rtc_control FOREIGN KEY (control_id) REFERENCES isms_control(id) ON DELETE CASCADE
);

CREATE TABLE isms_objective (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    title VARCHAR(255) NOT NULL,
    description TEXT NULL,
    metric VARCHAR(255) NULL,
    target_value DECIMAL(12,2) NOT NULL,
    current_value DECIMAL(12,2) NULL,
    unit VARCHAR(40) NULL,
    direction VARCHAR(20) NOT NULL,
    kpi_source VARCHAR(30) NOT NULL,
    owner VARCHAR(255) NULL,
    due_date DATE NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL
);

CREATE TABLE isms_awareness_activity (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    title VARCHAR(255) NOT NULL,
    kind VARCHAR(30) NOT NULL,
    audience VARCHAR(255) NULL,
    mandatory BOOLEAN NOT NULL DEFAULT FALSE,
    planned_on DATE NULL,
    completed_on DATE NULL,
    participants_target INT NULL,
    participants_completed INT NULL,
    notes TEXT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL
);

CREATE TABLE isms_audit (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    title VARCHAR(255) NOT NULL,
    scope TEXT NULL,
    criteria TEXT NULL,
    lead_auditor VARCHAR(255) NULL,
    planned_start DATE NULL,
    planned_end DATE NULL,
    actual_end DATE NULL,
    status VARCHAR(20) NOT NULL,
    conclusion TEXT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    INDEX idx_isms_audit_status (status)
);

CREATE TABLE isms_management_review (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    title VARCHAR(255) NOT NULL,
    review_date DATE NOT NULL,
    attendees TEXT NULL,
    inputs_snapshot MEDIUMTEXT NULL,
    discussion TEXT NULL,
    decisions TEXT NULL,
    status VARCHAR(20) NOT NULL,
    finalized_by VARCHAR(255) NULL,
    finalized_at DATETIME(6) NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL
);

CREATE TABLE isms_corrective_action (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    kind VARCHAR(20) NOT NULL,
    source VARCHAR(30) NOT NULL,
    severity VARCHAR(20) NULL,
    title VARCHAR(255) NOT NULL,
    description TEXT NULL,
    root_cause TEXT NULL,
    correction TEXT NULL,
    corrective_action TEXT NULL,
    owner VARCHAR(255) NULL,
    due_date DATE NULL,
    status VARCHAR(20) NOT NULL,
    implemented_by VARCHAR(255) NULL,
    verified_by VARCHAR(255) NULL,
    verified_at DATETIME(6) NULL,
    effectiveness_note TEXT NULL,
    management_review_id BIGINT NULL,
    control_id BIGINT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    INDEX idx_isms_corrective_action_status (status),
    INDEX idx_isms_corrective_action_due (due_date),
    CONSTRAINT fk_isms_ca_review FOREIGN KEY (management_review_id) REFERENCES isms_management_review(id) ON DELETE SET NULL,
    CONSTRAINT fk_isms_ca_control FOREIGN KEY (control_id) REFERENCES isms_control(id) ON DELETE SET NULL
);

CREATE TABLE isms_audit_finding (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    audit_id BIGINT NOT NULL,
    finding_type VARCHAR(20) NOT NULL,
    clause VARCHAR(20) NULL,
    control_id BIGINT NULL,
    description TEXT NOT NULL,
    corrective_action_id BIGINT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    INDEX idx_isms_audit_finding_audit (audit_id),
    CONSTRAINT fk_isms_audit_finding_audit FOREIGN KEY (audit_id) REFERENCES isms_audit(id) ON DELETE CASCADE,
    CONSTRAINT fk_isms_audit_finding_control FOREIGN KEY (control_id) REFERENCES isms_control(id) ON DELETE SET NULL,
    CONSTRAINT fk_isms_audit_finding_ca FOREIGN KEY (corrective_action_id) REFERENCES isms_corrective_action(id) ON DELETE SET NULL
);

-- The Annex A:2022 catalogue (identifiers, titles, themes) is loaded by IsmsControlSeeder from
-- isms/annex-a-2022.tsv, so disposable test schemas, which copy no rows, get it too.
