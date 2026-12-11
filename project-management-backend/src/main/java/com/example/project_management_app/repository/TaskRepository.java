package com.example.project_management_app.repository;

import com.example.project_management_app.entity.Project;
import com.example.project_management_app.entity.Task;
import com.example.project_management_app.entity.Team;
import com.example.project_management_app.entity.User;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface TaskRepository extends JpaRepository<Task, Long> {

    @Override
    @EntityGraph(attributePaths = {"project", "assignedUser"}, type = EntityGraph.EntityGraphType.LOAD)
    Optional<Task> findById(Long id);

    @EntityGraph(attributePaths = {"project", "assignedUser"}, type = EntityGraph.EntityGraphType.LOAD)
    List<Task> findByAssignedUserAndAssignedUserIsNotNull(User user);

    @EntityGraph(attributePaths = {"project", "assignedUser"}, type = EntityGraph.EntityGraphType.LOAD)
    List<Task> findByProjectAndProjectIsNotNull(Project project);

    @EntityGraph(attributePaths = {"project", "assignedUser"}, type = EntityGraph.EntityGraphType.LOAD)
    List<Task> findByProject_TeamIn(List<Team> teams);

    @Override
    @EntityGraph(attributePaths = {"project", "assignedUser"}, type = EntityGraph.EntityGraphType.LOAD)
    List<Task> findAll();

    List<Task> findByTitleContainingIgnoreCase(String title);
}
