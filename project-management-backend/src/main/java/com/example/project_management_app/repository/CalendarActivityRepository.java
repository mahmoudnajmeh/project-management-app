package com.example.project_management_app.repository;

import com.example.project_management_app.entity.CalendarActivity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface CalendarActivityRepository extends JpaRepository<CalendarActivity, Long> {
    List<CalendarActivity> findByActorIdOrderByCreatedAtDesc(Long actorId);
}
