-- GitHub multi-tenant ingestion: several enabled GitHub App connections at once, every severity
-- counted, repository lifecycle (last seen / removed), per-alert first-seen date.

-- 1) Connections: label, instance identity (web host), optional organisation filter, owner discovery
--    flag and the (encrypted by the application) webhook secret. is_active now means "enabled".
ALTER TABLE github_app_config
    ADD COLUMN display_name VARCHAR(255) NULL,
    ADD COLUMN instance_host VARCHAR(255) NULL,
    ADD COLUMN allowed_organizations VARCHAR(1024) NULL,
    ADD COLUMN owner_discovery_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN webhook_secret TEXT NULL;

-- Web host from the API base URL: api.github.com -> github.com, api.<tenant>.ghe.com -> <tenant>.ghe.com,
-- GHES host kept (same derivation as GithubInstances.hostFor and V261).
UPDATE github_app_config
SET instance_host = LOWER(SUBSTRING_INDEX(SUBSTRING_INDEX(TRIM(api_base_url), '/', 3), '://', -1))
WHERE api_base_url IS NOT NULL AND TRIM(api_base_url) <> '';
UPDATE github_app_config SET instance_host = LEFT(instance_host, CHAR_LENGTH(instance_host) - 4)
WHERE instance_host LIKE '%:443';
UPDATE github_app_config SET instance_host = 'github.com'
WHERE instance_host IS NULL OR instance_host = 'api.github.com';
UPDATE github_app_config SET instance_host = SUBSTRING(instance_host, 5)
WHERE instance_host LIKE 'api.%.ghe.com';
UPDATE github_app_config SET display_name = CONCAT('GitHub App ', app_id, ' (', instance_host, ')')
WHERE display_name IS NULL;

-- 2) At most one connection per (instance, App). Older installs allowed a second, inactive copy of the
--    same App; keep the enabled one, otherwise the newest.
DELETE a FROM github_app_config a
JOIN github_app_config b
  ON a.instance_host = b.instance_host
 AND a.app_id = b.app_id
 AND (b.is_active > a.is_active OR (b.is_active = a.is_active AND b.id > a.id));

ALTER TABLE github_app_config
    MODIFY instance_host VARCHAR(255) NOT NULL,
    ADD CONSTRAINT uk_github_app_instance_app UNIQUE (instance_host, app_id);

-- 3) Repositories: where they were seen, all four severities, alert read status and lifecycle.
ALTER TABLE github_repository
    ADD COLUMN github_connection_id BIGINT NULL,
    ADD COLUMN installation_id VARCHAR(64) NULL,
    ADD COLUMN medium_count INT NOT NULL DEFAULT 0,
    ADD COLUMN low_count INT NOT NULL DEFAULT 0,
    ADD COLUMN alerts_status VARCHAR(16) NOT NULL DEFAULT 'UNKNOWN',
    ADD COLUMN last_alerts_ok_at DATETIME(6) NULL,
    ADD COLUMN alerts_status_checked_at DATETIME(6) NULL,
    ADD COLUMN last_import_error VARCHAR(512) NULL,
    ADD COLUMN last_seen_at DATETIME(6) NULL,
    ADD COLUMN removed_at DATETIME(6) NULL,
    ADD COLUMN visibility VARCHAR(16) NULL,
    ADD COLUMN default_branch VARCHAR(255) NULL,
    ADD COLUMN pushed_at DATETIME(6) NULL,
    ADD COLUMN source VARCHAR(16) NOT NULL DEFAULT 'APP',
    ADD CONSTRAINT fk_ghrepo_connection FOREIGN KEY (github_connection_id)
        REFERENCES github_app_config (id) ON DELETE SET NULL,
    ADD INDEX idx_github_repo_connection (github_connection_id, installation_id),
    ADD INDEX idx_github_repo_status (alerts_status),
    ADD INDEX idx_github_repo_removed (removed_at);

-- Existing rows came from the one active connection of their instance and from successful reads.
UPDATE github_repository r
JOIN github_app_config c ON c.instance_host = r.github_instance AND c.is_active = TRUE
SET r.github_connection_id = c.id;
UPDATE github_repository
SET alerts_status = 'OK', last_alerts_ok_at = last_import_at, last_seen_at = last_import_at
WHERE last_import_at IS NOT NULL;

-- Medium and low alerts were stored per alert but never counted; derive the counts from those rows.
UPDATE github_repository r SET r.medium_count =
    (SELECT COUNT(*) FROM github_repo_dependabot_alert a
     WHERE a.github_repository_id = r.id AND LOWER(a.severity) = 'medium');
UPDATE github_repository r SET r.low_count =
    (SELECT COUNT(*) FROM github_repo_dependabot_alert a
     WHERE a.github_repository_id = r.id AND LOWER(a.severity) = 'low');

-- 4) Snapshots and alerts. uk_ghalert_repo_alert (repo, alert_number) already exists since V243.
ALTER TABLE github_repo_finding_snapshot
    ADD COLUMN medium_count INT NOT NULL DEFAULT 0,
    ADD COLUMN low_count INT NOT NULL DEFAULT 0;

ALTER TABLE github_repo_dependabot_alert ADD COLUMN first_seen_at DATETIME(6) NULL;
UPDATE github_repo_dependabot_alert SET first_seen_at = COALESCE(alert_created_at, NOW(6))
WHERE first_seen_at IS NULL;
