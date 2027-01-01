-- Register of the AWS public addresses from the import; each row belongs to one asset.
-- Every statement is safe to run again. Repeated where needed in db/fresh-install/supplement.sql.
CREATE TABLE IF NOT EXISTS aws_public_ip (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    asset_id BIGINT NOT NULL,
    ip VARCHAR(45) NOT NULL,
    account_id VARCHAR(12) NOT NULL,
    label VARCHAR(100) NULL,
    scannable BOOLEAN NOT NULL,
    imported_owner VARCHAR(255) NULL,
    source_observed_at DATETIME(6) NOT NULL,
    first_imported_at DATETIME(6) NOT NULL,
    last_imported_at DATETIME(6) NOT NULL,
    retired_at DATETIME(6) NULL,
    active_ip VARCHAR(45) GENERATED ALWAYS AS (IF(retired_at IS NULL, ip, NULL)) VIRTUAL,
    UNIQUE KEY uk_aws_public_ip_asset (asset_id),
    UNIQUE KEY uk_aws_public_ip_account (ip, account_id),
    UNIQUE KEY uk_aws_public_ip_active (active_ip),
    INDEX idx_aws_public_ip_account (account_id),
    CONSTRAINT fk_aws_public_ip_asset FOREIGN KEY (asset_id) REFERENCES asset(id) ON DELETE CASCADE
);
