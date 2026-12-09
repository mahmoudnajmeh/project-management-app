package com.example.project_management_app.repository;

import com.example.project_management_app.entity.CalendarEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Collection;

@Repository
public interface CalendarEventRepository extends JpaRepository<CalendarEvent, Long> {

    List<CalendarEvent> findByProjectIdInAndProjectIdIsNotNull(Collection<Long> projectIds);

    List<CalendarEvent> findByProjectIdAndProjectIdIsNotNull(Long projectId);

    List<CalendarEvent> findByCreator_IdAndCreatorIsNotNull(Long userId);

    List<CalendarEvent> findByCreator_IdAndCreatorIsNotNullAndEventDateBetweenOrCreator_IdAndCreatorIsNotNullAndEndDateBetween(
            Long startCreatorId, LocalDateTime startFrom, LocalDateTime startTo,
            Long endCreatorId, LocalDateTime endFrom, LocalDateTime endTo);

    List<CalendarEvent> findByCreator_IdAndCreatorIsNotNullAndTypeAndTypeIsNotNull(Long userId, String type);

    List<CalendarEvent> findByProjectIdAndProjectIdIsNotNullAndCreator_IdAndCreatorIsNotNull(Long projectId, Long userId);

    List<CalendarEvent> findByCreator_IdAndCreatorIsNotNullAndEventDateGreaterThanEqualOrderByEventDateAsc(
            Long userId, LocalDateTime date);
}
