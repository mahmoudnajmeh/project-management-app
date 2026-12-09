package com.example.project_management_app.service;

import com.example.project_management_app.dto.CalendarEventDto;
import com.example.project_management_app.entity.CalendarEvent;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Defines calendar event lifecycle operations and queries by user, project,
 * event type, and date range.
 */
public interface CalendarEventService {
    CalendarEvent createEvent(CalendarEventDto eventDto);
    CalendarEvent updateEvent(Long id, CalendarEventDto eventDto);

    /**
     * Deletes an event on behalf of its creator and notifies team members.
     *
     * @param id the event identifier
     * @throws RuntimeException if the event is missing or the current user is not the creator
     */
    void deleteEvent(Long id);

    CalendarEvent getEventById(Long id);
    List<CalendarEvent> getAllEvents();
    List<CalendarEvent> getUserEvents();
    List<CalendarEvent> getEventsBetween(LocalDateTime start, LocalDateTime end);
    List<CalendarEvent> getEventsByType(String type);
    List<CalendarEvent> getProjectEvents(Long projectId);
}