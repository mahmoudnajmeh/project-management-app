package com.example.project_management_app.repository;

import com.example.project_management_app.entity.Project;
import com.example.project_management_app.entity.Team;
import com.example.project_management_app.entity.User;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface ProjectRepository extends JpaRepository<Project, Long> {

    @EntityGraph(attributePaths = "createdBy", type = EntityGraph.EntityGraphType.LOAD)
    List<Project> findByCreatedByAndCreatedByIsNotNull(User user);

    @Override
    @EntityGraph(attributePaths = "createdBy", type = EntityGraph.EntityGraphType.LOAD)
    List<Project> findAll();

    @EntityGraph(attributePaths = "createdBy", type = EntityGraph.EntityGraphType.LOAD)
    List<Project> findByTeamAndTeamIsNotNull(Team team);

    List<Project> findByNameContainingIgnoreCase(String name);
}
