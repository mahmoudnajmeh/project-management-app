package com.example.project_management_app.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.Immutable;

import java.time.LocalDateTime;
import java.util.Objects;

@Entity
@Immutable
@Table(name = "calendar_activities", indexes = @Index(name = "idx_calendar_activity_actor_created", columnList = "actor_id, created_at"))
public class CalendarActivity {
    public enum Operation { CREATED, UPDATED, DELETED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, updatable = false)
    private Long actorId;

    @Column(updatable = false)
    private String actorFirstName;

    @Column(updatable = false)
    private String actorLastName;

    @Column(nullable = false, updatable = false)
    private Long calendarEventId;

    @Column(nullable = false, updatable = false, length = 16)
    private String eventType;

    @Column(nullable = false, updatable = false)
    private String title;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 16)
    private Operation operation;

    @Column(nullable = false, updatable = false)
    private LocalDateTime createdAt;

    protected CalendarActivity() {}

    public CalendarActivity(User actor, CalendarEvent event, Operation operation) {
        if (!"meeting".equals(event.getType()) && !"custom".equals(event.getType())) {
            throw new IllegalArgumentException("Only meeting and custom events have calendar activity");
        }
        this.actorId = Objects.requireNonNull(actor.getId());
        this.actorFirstName = actor.getFirstName();
        this.actorLastName = actor.getLastName();
        this.calendarEventId = Objects.requireNonNull(event.getId());
        this.eventType = event.getType();
        this.title = Objects.requireNonNull(event.getTitle());
        this.operation = Objects.requireNonNull(operation);
        this.createdAt = LocalDateTime.now();
    }

    public Long getId() { return id; }
    public Long getActorId() { return actorId; }
    public String getActorFirstName() { return actorFirstName; }
    public String getActorLastName() { return actorLastName; }
    public Long getCalendarEventId() { return calendarEventId; }
    public String getEventType() { return eventType; }
    public String getTitle() { return title; }
    public Operation getOperation() { return operation; }
    public LocalDateTime getCreatedAt() { return createdAt; }
}
