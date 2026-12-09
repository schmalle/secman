-- ISMS scope document (ISO/IEC 27001:2022 clause 4.3). See docs/ISMS.md.
-- Link columns to other ISMS records are plain ids; a deleted target drops or nulls the link.

ALTER TABLE isms_context_issue ADD COLUMN sort_order INT NOT NULL DEFAULT 0;
ALTER TABLE isms_interested_party ADD COLUMN sort_order INT NOT NULL DEFAULT 0;
ALTER TABLE isms_responsibility ADD COLUMN sort_order INT NOT NULL DEFAULT 0;
UPDATE isms_context_issue SET sort_order = id;
UPDATE isms_interested_party SET sort_order = id;
UPDATE isms_responsibility SET sort_order = id;

-- A null target means "target pending": the approving body has not decided it yet.
ALTER TABLE isms_objective MODIFY target_value DECIMAL(12,2) NULL;

CREATE TABLE isms_scope_section (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    section_key VARCHAR(30) NOT NULL,
    body TEXT NULL,
    updated_by VARCHAR(255) NULL,
    updated_at DATETIME(6) NOT NULL,
    UNIQUE KEY uk_isms_scope_section_key (section_key)
);

CREATE TABLE isms_scope_meta (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    authors VARCHAR(1000) NULL,
    owner_unit VARCHAR(255) NULL,
    approving_body VARCHAR(255) NULL,
    review_cycle VARCHAR(255) NULL,
    classification VARCHAR(20) NOT NULL,
    organisation_name VARCHAR(255) NULL,
    isms_unit_name VARCHAR(255) NULL,
    updated_by VARCHAR(255) NULL,
    updated_at DATETIME(6) NOT NULL
);

CREATE TABLE isms_process (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    area VARCHAR(100) NOT NULL,
    name VARCHAR(255) NOT NULL,
    purpose TEXT NULL,
    owner VARCHAR(255) NULL,
    in_scope BOOLEAN NOT NULL DEFAULT TRUE,
    sort_order INT NOT NULL DEFAULT 0,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL
);

CREATE TABLE isms_process_objective (
    process_id BIGINT NOT NULL,
    objective_id BIGINT NOT NULL,
    PRIMARY KEY (process_id, objective_id),
    CONSTRAINT fk_isms_process_objective_process FOREIGN KEY (process_id) REFERENCES isms_process(id) ON DELETE CASCADE,
    CONSTRAINT fk_isms_process_objective_objective FOREIGN KEY (objective_id) REFERENCES isms_objective(id) ON DELETE CASCADE
);

CREATE TABLE isms_scope_exclusion (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    item VARCHAR(255) NOT NULL,
    justification TEXT NOT NULL,
    sort_order INT NOT NULL DEFAULT 0,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL
);

CREATE TABLE isms_scope_exclusion_control (
    exclusion_id BIGINT NOT NULL,
    control_id BIGINT NOT NULL,
    PRIMARY KEY (exclusion_id, control_id),
    CONSTRAINT fk_isms_scope_exclusion_control_exclusion FOREIGN KEY (exclusion_id) REFERENCES isms_scope_exclusion(id) ON DELETE CASCADE,
    CONSTRAINT fk_isms_scope_exclusion_control_control FOREIGN KEY (control_id) REFERENCES isms_control(id) ON DELETE CASCADE
);

CREATE TABLE isms_interface (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(255) NOT NULL,
    description TEXT NULL,
    responsibility TEXT NULL,
    party_id BIGINT NULL,
    document_id BIGINT NULL,
    sort_order INT NOT NULL DEFAULT 0,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    CONSTRAINT fk_isms_interface_party FOREIGN KEY (party_id) REFERENCES isms_interested_party(id) ON DELETE SET NULL,
    CONSTRAINT fk_isms_interface_document FOREIGN KEY (document_id) REFERENCES isms_document(id) ON DELETE SET NULL
);

CREATE TABLE isms_compliance_obligation (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(255) NOT NULL,
    kind VARCHAR(20) NOT NULL,
    applicability VARCHAR(20) NOT NULL,
    note TEXT NULL,
    party_id BIGINT NULL,
    sort_order INT NOT NULL DEFAULT 0,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    CONSTRAINT fk_isms_compliance_party FOREIGN KEY (party_id) REFERENCES isms_interested_party(id) ON DELETE SET NULL
);

-- A reference names a register document or an external title; deleting the document drops the row.
CREATE TABLE isms_scope_reference (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    document_id BIGINT NULL,
    external_title VARCHAR(255) NULL,
    external_version VARCHAR(100) NULL,
    content TEXT NULL,
    sort_order INT NOT NULL DEFAULT 0,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    CONSTRAINT fk_isms_scope_reference_document FOREIGN KEY (document_id) REFERENCES isms_document(id) ON DELETE CASCADE
);

CREATE TABLE isms_scope_system_category (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(255) NOT NULL,
    description TEXT NULL,
    sort_order INT NOT NULL DEFAULT 0,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL
);

CREATE TABLE isms_scope_entity (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(255) NOT NULL,
    kind VARCHAR(20) NOT NULL,
    note TEXT NULL,
    sort_order INT NOT NULL DEFAULT 0,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL
);

CREATE TABLE isms_scope_review_trigger (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    trigger_text TEXT NOT NULL,
    sort_order INT NOT NULL DEFAULT 0,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL
);

CREATE TABLE isms_scope_revision (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    version VARCHAR(50) NOT NULL,
    revision_date DATE NOT NULL,
    decision VARCHAR(255) NULL,
    decision_comment TEXT NULL,
    source VARCHAR(20) NOT NULL,
    document_version_id BIGINT NULL,
    created_by VARCHAR(255) NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    INDEX idx_isms_scope_revision_date (revision_date)
);
