-- GitHub import run history and the single-row lease that lets only one backend instance (or
-- one manual trigger) import at a time.

CREATE TABLE github_import_run (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    trigger_type VARCHAR(16) NOT NULL,
    actor VARCHAR(255) NULL,
    started_at DATETIME(6) NOT NULL,
    finished_at DATETIME(6) NULL,
    status VARCHAR(16) NOT NULL,
    repos_seen INT NOT NULL DEFAULT 0,
    repos_ok INT NOT NULL DEFAULT 0,
    repos_failed INT NOT NULL DEFAULT 0,
    repos_removed INT NOT NULL DEFAULT 0,
    alerts_open INT NOT NULL DEFAULT 0,
    rate_limited BOOLEAN NOT NULL DEFAULT FALSE,
    errors TEXT NULL,
    INDEX idx_ghrun_started (started_at),
    INDEX idx_ghrun_status (status)
);

CREATE TABLE github_import_lease (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(64) NOT NULL,
    holder VARCHAR(128) NULL,
    run_id BIGINT NULL,
    locked_until DATETIME(6) NULL,
    CONSTRAINT uk_ghlease_name UNIQUE (name)
);

INSERT INTO github_import_lease (name) VALUES ('github-import');
