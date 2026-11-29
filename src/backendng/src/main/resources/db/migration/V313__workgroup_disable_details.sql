ALTER TABLE workgroup
    ADD COLUMN disabled_reason VARCHAR(32) NULL,
    ADD COLUMN disabled_at DATETIME(6) NULL,
    ADD COLUMN disabled_by_operation VARCHAR(40) NULL;
