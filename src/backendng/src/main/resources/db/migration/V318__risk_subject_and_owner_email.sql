-- A risk may concern an asset, a registered application or the ISMS itself, and its owner may
-- be someone outside SecMan. IF EXISTS: on a new install Hibernate creates the table later.
ALTER TABLE IF EXISTS risk
    MODIFY COLUMN asset_id BIGINT NULL,
    ADD COLUMN IF NOT EXISTS application_id BIGINT NULL,
    ADD COLUMN IF NOT EXISTS owner_email VARCHAR(255) NULL;

ALTER TABLE IF EXISTS risk
    ADD CONSTRAINT fk_risk_application FOREIGN KEY IF NOT EXISTS (application_id) REFERENCES application_register (id);
