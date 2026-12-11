CREATE TABLE team_invitations (
    id BIGINT NOT NULL AUTO_INCREMENT,
    team_id BIGINT NOT NULL,
    recipient_id BIGINT NOT NULL,
    token_hash VARCHAR(64) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    accepted BOOLEAN NOT NULL DEFAULT FALSE,
    PRIMARY KEY (id),
    CONSTRAINT uq_team_invitation_recipient UNIQUE (team_id, recipient_id),
    CONSTRAINT fk_team_invitation_team FOREIGN KEY (team_id) REFERENCES teams(id),
    CONSTRAINT fk_team_invitation_recipient FOREIGN KEY (recipient_id) REFERENCES users(id)
);
