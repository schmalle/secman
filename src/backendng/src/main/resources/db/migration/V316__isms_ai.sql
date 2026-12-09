-- ISMS AI assistance (OpenRouter): background jobs and stored document reviews.
-- See docs/ISMS.md section "AI assistance". Enums are VARCHAR names, matching the JPA entities.

CREATE TABLE isms_ai_job (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    kind VARCHAR(20) NOT NULL,
    status VARCHAR(20) NOT NULL,
    document_id BIGINT NULL,
    version_id BIGINT NULL,
    catalogue_code VARCHAR(60) NULL,
    model VARCHAR(120) NULL,
    requested_by VARCHAR(255) NOT NULL,
    progress_total INT NOT NULL DEFAULT 0,
    progress_done INT NOT NULL DEFAULT 0,
    progress_json TEXT NULL,
    result_version_id BIGINT NULL,
    result_review_id BIGINT NULL,
    error VARCHAR(500) NULL,
    started_at DATETIME(6) NULL,
    finished_at DATETIME(6) NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    INDEX idx_isms_ai_job_status (status),
    INDEX idx_isms_ai_job_created (created_at),
    CONSTRAINT fk_isms_ai_job_document FOREIGN KEY (document_id) REFERENCES isms_document(id) ON DELETE SET NULL
);

CREATE TABLE isms_document_ai_review (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    document_id BIGINT NOT NULL,
    version_id BIGINT NOT NULL,
    version_label VARCHAR(40) NOT NULL,
    model VARCHAR(120) NOT NULL,
    score INT NOT NULL,
    verdict VARCHAR(20) NOT NULL,
    summary TEXT NOT NULL,
    strengths_json TEXT NOT NULL,
    gaps_json TEXT NOT NULL,
    control_refs_json TEXT NOT NULL,
    requested_by VARCHAR(255) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    INDEX idx_isms_ai_review_document (document_id),
    INDEX idx_isms_ai_review_version (version_id),
    CONSTRAINT fk_isms_ai_review_document FOREIGN KEY (document_id) REFERENCES isms_document(id) ON DELETE CASCADE,
    CONSTRAINT fk_isms_ai_review_version FOREIGN KEY (version_id) REFERENCES isms_document_version(id) ON DELETE CASCADE
);
