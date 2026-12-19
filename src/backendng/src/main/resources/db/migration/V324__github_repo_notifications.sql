-- Outbox of the manual GitHub owner notifications (digest, non-decrease, new-critical, oversight).
-- A row is reserved with INSERT IGNORE on event_key before any mail is sent, so an identical second
-- send in the same period reserves nothing. The subject and bodies are kept only while a row may
-- still be retried (PENDING, FAILED) and cleared once it is SENT.

CREATE TABLE github_repo_notification (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    event_key VARCHAR(64) NOT NULL,
    policy VARCHAR(16) NOT NULL,
    period VARCHAR(64) NOT NULL,
    recipient VARCHAR(255) NOT NULL,
    kind VARCHAR(12) NOT NULL,
    repo_ids TEXT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    attempts INT NOT NULL DEFAULT 0,
    last_attempt_at DATETIME(6) NULL,
    sent_at DATETIME(6) NULL,
    detail VARCHAR(512) NULL,
    actor VARCHAR(255) NULL,
    send_id VARCHAR(64) NULL,
    subject VARCHAR(300) NULL,
    body_text MEDIUMTEXT NULL,
    body_html MEDIUMTEXT NULL,
    created_at DATETIME(6) NOT NULL,
    CONSTRAINT uk_ghnotif_event_key UNIQUE (event_key),
    INDEX idx_ghnotif_policy_period (policy, period),
    INDEX idx_ghnotif_status (status),
    INDEX idx_ghnotif_send (send_id)
);
