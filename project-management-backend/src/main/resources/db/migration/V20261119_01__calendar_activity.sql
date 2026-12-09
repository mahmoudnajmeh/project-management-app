CREATE TABLE calendar_activities (
    id BIGINT NOT NULL AUTO_INCREMENT,
    actor_id BIGINT NOT NULL,
    actor_first_name VARCHAR(255),
    actor_last_name VARCHAR(255),
    calendar_event_id BIGINT NOT NULL,
    event_type VARCHAR(16) NOT NULL,
    title VARCHAR(255) NOT NULL,
    operation VARCHAR(16) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT chk_calendar_activity_event_type CHECK (event_type IN ('meeting', 'custom')),
    CONSTRAINT chk_calendar_activity_operation CHECK (operation IN ('CREATED', 'UPDATED', 'DELETED'))
);

CREATE INDEX idx_calendar_activity_actor_created ON calendar_activities (actor_id, created_at);

ALTER TABLE notifications ADD COLUMN calendar_event_type VARCHAR(255) NULL;
ALTER TABLE notifications ADD COLUMN calendar_event_title VARCHAR(255) NULL;
