package com.example.project_management_app.repository;

import com.example.project_management_app.entity.Project;
import com.example.project_management_app.entity.Team;
import com.example.project_management_app.entity.User;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface ProjectRepository extends JpaRepository<Project, Long> {

    @Override
    @EntityGraph(attributePaths = {"createdBy", "tasks.assignedUser"}, type = EntityGraph.EntityGraphType.LOAD)
    Optional<Project> findById(Long id);

    @EntityGraph(attributePaths = {"createdBy", "tasks.assignedUser"}, type = EntityGraph.EntityGraphType.LOAD)
    List<Project> findByCreatedByAndCreatedByIsNotNull(User user);

    @Override
    @EntityGraph(attributePaths = {"createdBy", "tasks.assignedUser"}, type = EntityGraph.EntityGraphType.LOAD)
    List<Project> findAll();

    @EntityGraph(attributePaths = {"createdBy", "tasks.assignedUser"}, type = EntityGraph.EntityGraphType.LOAD)
    List<Project> findByTeamAndTeamIsNotNull(Team team);

    @EntityGraph(attributePaths = {"createdBy", "tasks.assignedUser"}, type = EntityGraph.EntityGraphType.LOAD)
    @Query("SELECT p FROM Project p WHERE EXISTS (SELECT t.id FROM Team t LEFT JOIN t.members member " +
            "WHERE t = p.team AND (t.createdBy.id = :userId OR member.id = :userId))")
    List<Project> findByTeamMembership(@Param("userId") Long userId);

    List<Project> findByNameContainingIgnoreCase(String name);
}
