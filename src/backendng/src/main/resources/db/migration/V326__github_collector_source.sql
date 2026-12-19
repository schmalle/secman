-- Edge collector (secman_source `collect --submit`): scanner kind DEPENDABOT_COLLECTOR bound to one
-- GitHub instance, the repositories it last wrote, the collector run per (scanner, collectedAt) and
-- one idempotency row per reported repository.

ALTER TABLE integration_scanner
    ADD COLUMN github_instance VARCHAR(255) NULL;

ALTER TABLE github_repository
    ADD COLUMN collector_scanner_id BIGINT NULL,
    ADD INDEX idx_github_repo_collector (collector_scanner_id, github_instance),
    ADD CONSTRAINT fk_github_repo_collector FOREIGN KEY (collector_scanner_id) REFERENCES integration_scanner(id);

-- One run row per (scanner, collectedAt): later pages and byte-identical replays find and reuse it.
-- NULLs are distinct in a unique key, so server-side runs (no collector) are unaffected.
ALTER TABLE github_import_run
    ADD COLUMN collector_scanner_id BIGINT NULL,
    ADD COLUMN collected_at DATETIME(6) NULL,
    ADD CONSTRAINT uk_ghrun_collector UNIQUE (collector_scanner_id, collected_at);

CREATE TABLE github_collector_report (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    scanner_id BIGINT NOT NULL,
    instance VARCHAR(255) NOT NULL,
    collected_at DATETIME(6) NOT NULL,
    github_repo_id BIGINT NOT NULL,
    owner_login VARCHAR(255) NOT NULL,
    run_id BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    CONSTRAINT uk_ghcollector_report UNIQUE (scanner_id, instance, collected_at, github_repo_id),
    INDEX idx_ghcollector_report_run (scanner_id, collected_at),
    INDEX idx_ghcollector_report_created (created_at),
    CONSTRAINT fk_ghcollector_report_scanner FOREIGN KEY (scanner_id) REFERENCES integration_scanner(id)
);
