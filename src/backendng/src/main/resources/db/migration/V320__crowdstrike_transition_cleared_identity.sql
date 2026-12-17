-- FOREIGN_EC2_IDENTITY_CLEARED rows record a removed identity, so they have no new instance and may lack an account.
ALTER TABLE crowdstrike_instance_transition
    MODIFY instance_id VARCHAR(255) NULL,
    MODIFY cloud_account_id VARCHAR(255) NULL;
