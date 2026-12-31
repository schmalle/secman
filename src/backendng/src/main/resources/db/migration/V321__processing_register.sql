-- Records of processing activities, GDPR Art. 30(1). See docs/DATA_PROTECTION.md.

CREATE TABLE processing_activity (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(255) NOT NULL,
    department VARCHAR(255) NULL,
    contact VARCHAR(255) NULL,
    joint_controller TEXT NULL,
    purpose TEXT NULL,
    legal_basis TEXT NULL,
    data_subjects TEXT NULL,
    data_categories TEXT NULL,
    recipients TEXT NULL,
    third_country_transfer BOOLEAN NOT NULL DEFAULT FALSE,
    third_countries TEXT NULL,
    transfer_safeguards TEXT NULL,
    retention TEXT NULL,
    security_measures TEXT NULL,
    status VARCHAR(20) NOT NULL,
    next_review_on DATE NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    INDEX idx_processing_activity_name (name),
    INDEX idx_processing_activity_status (status)
);

-- No cascade from the application side: a linked application must be unlinked first.
CREATE TABLE processing_activity_application (
    activity_id BIGINT NOT NULL,
    application_id BIGINT NOT NULL,
    PRIMARY KEY (activity_id, application_id),
    INDEX idx_processing_activity_application (application_id),
    CONSTRAINT fk_processing_application_activity FOREIGN KEY (activity_id) REFERENCES processing_activity(id) ON DELETE CASCADE,
    CONSTRAINT fk_processing_application_application FOREIGN KEY (application_id) REFERENCES application_register(id)
);

CREATE TABLE processing_activity_history (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    activity_id BIGINT NOT NULL,
    changed_at DATETIME(6) NOT NULL,
    changed_by VARCHAR(255) NOT NULL,
    field VARCHAR(60) NOT NULL,
    old_value MEDIUMTEXT NULL,
    new_value MEDIUMTEXT NULL,
    INDEX idx_processing_history_activity (activity_id, id),
    CONSTRAINT fk_processing_history_activity FOREIGN KEY (activity_id) REFERENCES processing_activity(id) ON DELETE CASCADE
);

-- One row: controller, representative and data protection officer, Art. 30(1)(a).
CREATE TABLE processing_register_settings (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    controller TEXT NULL,
    representative TEXT NULL,
    data_protection_officer TEXT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL
);
