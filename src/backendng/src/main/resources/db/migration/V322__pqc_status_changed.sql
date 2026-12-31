-- When the stored PQC status last changed; drives the owner mail reminder.
ALTER TABLE pqc_observation ADD COLUMN IF NOT EXISTS status_changed_at DATETIME(6) NULL;
UPDATE pqc_observation SET status_changed_at = first_seen_at WHERE status_changed_at IS NULL;
ALTER TABLE pqc_observation MODIFY COLUMN status_changed_at DATETIME(6) NOT NULL;

-- PQC_STATUS and PQC_READINESS_DEGRADED are new enum values. Redefining the columns drops any
-- value-list check Hibernate put on them when it created the tables.
ALTER TABLE notification_log MODIFY COLUMN notification_type VARCHAR(50) NOT NULL;
ALTER TABLE user_notification_subscription MODIFY COLUMN event_type VARCHAR(64) NOT NULL;
