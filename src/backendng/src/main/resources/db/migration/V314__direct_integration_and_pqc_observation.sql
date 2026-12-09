-- Direct web-check import: system scanners are provisioned on first use and identified by system_key.
ALTER TABLE integration_scanner ADD COLUMN system_key VARCHAR(64) NULL;
ALTER TABLE integration_scanner ADD CONSTRAINT uk_integration_scanner_system_key UNIQUE (system_key);

-- Latest post-quantum TLS observation per asset endpoint (asset, host, port).
CREATE TABLE pqc_observation (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    asset_id BIGINT NOT NULL,
    scanner_id BIGINT NOT NULL,
    last_run_id BIGINT NOT NULL,
    host VARCHAR(255) NOT NULL,
    port INT NOT NULL,
    status VARCHAR(20) NOT NULL,
    ip VARCHAR(45) NULL,
    tls13 BOOLEAN NULL,
    pq_group VARCHAR(64) NULL,
    preferred_group VARCHAR(64) NULL,
    draft_kyber BOOLEAN NULL,
    reason VARCHAR(500) NULL,
    certificate_key VARCHAR(100) NULL,
    certificate_signature VARCHAR(100) NULL,
    certificate_quantum_vulnerable BOOLEAN NULL,
    first_seen_at DATETIME(6) NOT NULL,
    observed_at DATETIME(6) NOT NULL,
    UNIQUE KEY uk_pqc_observation_endpoint (asset_id, host, port),
    INDEX idx_pqc_observation_status (status),
    CONSTRAINT fk_pqc_observation_asset FOREIGN KEY (asset_id) REFERENCES asset(id),
    CONSTRAINT fk_pqc_observation_scanner FOREIGN KEY (scanner_id) REFERENCES integration_scanner(id),
    CONSTRAINT fk_pqc_observation_run FOREIGN KEY (last_run_id) REFERENCES integration_run(id)
);
