-- Management review participants invited by email (docs/ISMS.md, "Management review by email").

CREATE TABLE isms_review_participant (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    review_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    invited_at DATETIME(6) NOT NULL,
    last_mail_kind VARCHAR(20) NULL,
    last_sent_at DATETIME(6) NULL,
    delivered BOOLEAN NOT NULL DEFAULT FALSE,
    decision VARCHAR(30) NULL,
    comment VARCHAR(2000) NULL,
    responded_at DATETIME(6) NULL,
    response_due_date DATE NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    UNIQUE KEY uk_isms_review_participant (review_id, user_id),
    INDEX idx_isms_review_participant_user (user_id),
    CONSTRAINT fk_isms_review_participant_review FOREIGN KEY (review_id) REFERENCES isms_management_review(id) ON DELETE CASCADE,
    CONSTRAINT fk_isms_review_participant_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);
