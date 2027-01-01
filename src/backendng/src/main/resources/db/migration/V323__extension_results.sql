-- Contract version 2 of the integration results; see docs/superpowers/specs/2027-01-01-extension-results-design.md.
-- Every statement is safe to run again. Repeated where needed in db/fresh-install/supplement.sql.

-- Several direct-run URLs per asset: one subject per (scanner, asset, target key).
ALTER TABLE integration_subject ADD COLUMN IF NOT EXISTS target_key CHAR(64) NOT NULL DEFAULT '';
ALTER TABLE integration_subject ADD COLUMN IF NOT EXISTS target_url VARCHAR(2048) NULL;
ALTER TABLE integration_subject ADD COLUMN IF NOT EXISTS stale_notified_at DATETIME(6) NULL;
-- The new key comes first: it also serves the foreign key on scanner_id that the old one supported.
CREATE UNIQUE INDEX IF NOT EXISTS uk_integration_subject_target ON integration_subject (scanner_id, asset_id, target_key);
ALTER TABLE integration_subject DROP INDEX IF EXISTS uk_integration_subject_asset;

ALTER TABLE integration_finding ADD COLUMN IF NOT EXISTS rule_id VARCHAR(200) NULL;
ALTER TABLE integration_finding ADD COLUMN IF NOT EXISTS cwe VARCHAR(10) NULL;
ALTER TABLE integration_finding ADD COLUMN IF NOT EXISTS owasp VARCHAR(100) NULL;
ALTER TABLE integration_finding ADD COLUMN IF NOT EXISTS validation_state VARCHAR(20) NULL;
ALTER TABLE integration_finding ADD COLUMN IF NOT EXISTS suppressed BOOLEAN NULL;
ALTER TABLE integration_finding ADD COLUMN IF NOT EXISTS detected_by TEXT NULL;
CREATE INDEX IF NOT EXISTS idx_integration_finding_cwe ON integration_finding (cwe);
CREATE INDEX IF NOT EXISTS idx_integration_finding_rule ON integration_finding (rule_id);

ALTER TABLE integration_run ADD COLUMN IF NOT EXISTS error_count INT NOT NULL DEFAULT 0;
ALTER TABLE integration_run ADD COLUMN IF NOT EXISTS diagnostics_json MEDIUMTEXT NULL;
ALTER TABLE integration_run ADD COLUMN IF NOT EXISTS pqc_json TEXT NULL;

-- An attachment without a finding is a screenshot of the run.
ALTER TABLE integration_attachment MODIFY COLUMN finding_id BIGINT NULL;

CREATE TABLE IF NOT EXISTS pqc_status_period (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    asset_id BIGINT NOT NULL,
    host VARCHAR(255) NOT NULL,
    port INT NOT NULL,
    status VARCHAR(20) NOT NULL,
    started_at DATETIME(6) NOT NULL,
    last_observed_at DATETIME(6) NOT NULL,
    ended_at DATETIME(6) NULL,
    INDEX idx_pqc_period_endpoint (asset_id, host, port, ended_at),
    INDEX idx_pqc_period_ended (ended_at),
    CONSTRAINT fk_pqc_period_asset FOREIGN KEY (asset_id) REFERENCES asset(id)
);
INSERT INTO pqc_status_period (asset_id, host, port, status, started_at, last_observed_at)
SELECT o.asset_id, o.host, o.port, o.status, o.status_changed_at, o.observed_at FROM pqc_observation o
WHERE NOT EXISTS (SELECT 1 FROM pqc_status_period p
                  WHERE p.asset_id = o.asset_id AND p.host = o.host AND p.port = o.port);

CREATE TABLE IF NOT EXISTS integration_privacy_summary (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    subject_id BIGINT NOT NULL,
    run_id BIGINT NOT NULL,
    potential_processing BOOLEAN NOT NULL,
    traces INT NOT NULL,
    table_count INT NOT NULL,
    special_categories BOOLEAN NOT NULL,
    lifecycle_evidence BOOLEAN NOT NULL,
    data_in_repository BOOLEAN NOT NULL,
    revision VARCHAR(64) NULL,
    observed_at DATETIME(6) NOT NULL,
    UNIQUE KEY uk_integration_privacy_subject (subject_id),
    CONSTRAINT fk_integration_privacy_subject FOREIGN KEY (subject_id) REFERENCES integration_subject(id),
    CONSTRAINT fk_integration_privacy_run FOREIGN KEY (run_id) REFERENCES integration_run(id)
);
CREATE TABLE IF NOT EXISTS integration_privacy_category (
    summary_id BIGINT NOT NULL,
    category VARCHAR(50) NOT NULL,
    file_count INT NOT NULL,
    PRIMARY KEY (summary_id, category),
    CONSTRAINT fk_integration_privacy_category FOREIGN KEY (summary_id) REFERENCES integration_privacy_summary(id)
);

-- Weekly checks are the normal rhythm now. Only values still at the old default move, on system scanners.
ALTER TABLE integration_scanner ALTER COLUMN stale_after_hours SET DEFAULT 192;
UPDATE integration_scanner SET stale_after_hours = 192 WHERE system_key IS NOT NULL AND stale_after_hours = 24;
