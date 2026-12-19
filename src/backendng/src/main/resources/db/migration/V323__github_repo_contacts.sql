-- Owner resolution for GitHub repositories: candidate contacts with evidence, identity links
-- (GitHub login -> verified e-mail) and the effective recipients kept on the repository row so the
-- "unowned" filter stays a plain indexed query.
--
-- github_repository.owner_email stays what it always was for the user: the manual override. It is NOT
-- copied into github_repo_contact; the recipient rules read it directly (MANUAL, AUTHORITATIVE).

CREATE TABLE github_repo_contact (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    github_repository_id BIGINT NOT NULL,
    email VARCHAR(255) NOT NULL DEFAULT '',
    github_login VARCHAR(255) NOT NULL DEFAULT '',
    github_user_id BIGINT NULL,
    source VARCHAR(24) NOT NULL,
    confidence VARCHAR(16) NOT NULL,
    evidence_key VARCHAR(96) NOT NULL,
    evidence VARCHAR(512) NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'SUGGESTED',
    decided_by VARCHAR(255) NULL,
    decided_at DATETIME(6) NULL,
    first_seen_at DATETIME(6) NOT NULL,
    last_seen_at DATETIME(6) NOT NULL,
    CONSTRAINT uk_ghcontact UNIQUE (github_repository_id, source, email, github_login),
    CONSTRAINT fk_ghcontact_repo FOREIGN KEY (github_repository_id)
        REFERENCES github_repository (id) ON DELETE CASCADE,
    INDEX idx_ghcontact_seen (last_seen_at)
);

-- One row per (instance, login, source): the resolver prefers OAUTH over MANUAL over SCIM over
-- SIGNED_COMMIT, so several sources for one login must coexist. github_user_id is known for OAUTH
-- and signed-commit links only (manual and SCIM entries carry a login), hence nullable.
CREATE TABLE github_identity_link (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    github_instance VARCHAR(255) NOT NULL,
    github_login VARCHAR(255) NOT NULL,
    github_user_id BIGINT NULL,
    email VARCHAR(255) NOT NULL,
    user_id BIGINT NULL,
    source VARCHAR(16) NOT NULL,
    created_by VARCHAR(255) NULL,
    updated_at DATETIME(6) NOT NULL,
    CONSTRAINT uk_ghidentity UNIQUE (github_instance, github_login, source),
    CONSTRAINT fk_ghidentity_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE SET NULL,
    INDEX idx_ghidentity_userid (github_instance, github_user_id)
);

ALTER TABLE github_repository
    ADD COLUMN recipients VARCHAR(800) NULL,
    ADD COLUMN unowned BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN owner_property_invalid BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN owner_discovered_at DATETIME(6) NULL,
    ADD COLUMN recipients_resolved_at DATETIME(6) NULL,
    ADD INDEX idx_github_repo_unowned (unowned);

-- Before owner resolution the only recipient was owner_email.
UPDATE github_repository
   SET recipients = LOWER(TRIM(owner_email)), unowned = FALSE
 WHERE owner_email IS NOT NULL AND TRIM(owner_email) <> '';

-- Values the old import filled in from an owner mapping were indistinguishable from manual ones.
-- Mappings are now the ORG_MAPPING source of the resolver (MEDIUM), so an owner_email that equals
-- its owner's mapping is released from the manual slot, and stays the recipient (column
-- "recipients") until the next owner discovery recomputes it.
UPDATE github_repository r
  JOIN github_owner_email_mapping m
    ON LOWER(m.owner) = LOWER(r.owner) AND LOWER(TRIM(m.email)) = LOWER(TRIM(r.owner_email))
   SET r.owner_email = NULL;
