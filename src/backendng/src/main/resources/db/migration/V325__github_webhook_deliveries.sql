-- GitHub App webhook deliveries (docs/GITHUB_REPOS.md, Webhooks). One row per verified delivery:
-- the delivery id is unique, so a replayed or redelivered id queues nothing a second time. Only the
-- routing facts are kept (event, action, repository and installation ids), never the body or the
-- signature. The worker claims QUEUED rows (QUEUED -> PROCESSING -> DONE, FAILED or IGNORED) and the
-- drain deletes rows older than 7 days.

CREATE TABLE github_webhook_delivery (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    delivery_id VARCHAR(64) NOT NULL,
    connection_id BIGINT NOT NULL,
    event VARCHAR(64) NOT NULL,
    action VARCHAR(64) NULL,
    received_at DATETIME(6) NOT NULL,
    status VARCHAR(16) NOT NULL,
    routing VARCHAR(24) NOT NULL,
    repo_github_id BIGINT NULL,
    installation_id BIGINT NULL,
    repo_ids VARCHAR(1024) NULL,
    claimed_at DATETIME(6) NULL,
    processed_at DATETIME(6) NULL,
    detail VARCHAR(255) NULL,
    CONSTRAINT uk_ghwebhook_delivery UNIQUE (delivery_id),
    INDEX idx_ghwebhook_received (received_at),
    INDEX idx_ghwebhook_status (status, id),
    INDEX idx_ghwebhook_connection (connection_id, received_at)
);
