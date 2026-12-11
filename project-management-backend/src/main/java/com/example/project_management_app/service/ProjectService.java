package com.example.project_management_app.service;


import com.example.project_management_app.dto.ProjectDto;
import com.example.project_management_app.entity.Project;
import com.example.project_management_app.entity.User;

import java.util.List;

/**
 * Defines project lifecycle operations and project discovery for the
 * authenticated user.
 */
public interface ProjectService {
    Project createProject(ProjectDto projectDto);

    /**
     * Applies supplied project changes on behalf of the project creator.
     *
     * @param id the project identifier
     * @param projectDto the changes to apply
     * @return the persisted project
     * @throws RuntimeException if the update fails or the current user is not the creator
     */
    Project updateProject(Long id, ProjectDto projectDto);

    void deleteProject(Long id);
    Project getProjectById(Long id);
    List<Project> getAllProjects();
    List<Project> getProjectsByUser();
    List<Project> searchProjects(String name);
    Project setProjectTeam(Long projectId, Long teamId);
    List<User> getProjectMembers(Long projectId);
}
