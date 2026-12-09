package com.example.project_management_app.service;


import com.example.project_management_app.dto.TaskDto;
import com.example.project_management_app.entity.Task;
import com.example.project_management_app.entity.User;

import java.util.List;

/**
 * Defines task creation, assignment, and lookup operations, including task views
 * for the authenticated user.
 */
public interface TaskService {
    Task createTask(TaskDto taskDto);

    /**
     * Applies supplied changes after verifying that the authenticated user is the
     * assignee, project creator, or project team creator. A transition to
     * {@code DONE} also publishes a task completion activity event.
     *
     * @param id the task identifier
     * @param taskDto the changes to apply
     * @return the persisted task
     * @throws RuntimeException if the task is missing or the user cannot update it
     */
    Task updateTask(Long id, TaskDto taskDto);

    void deleteTask(Long id);
    Task getTaskById(Long id);
    List<Task> getAllTasks();
    List<Task> getTasksByProject(Long projectId);

    /**
     * Collects tasks assigned to the authenticated user and tasks from projects
     * they created, their teams, or projects containing their assigned tasks.
     * Also updates the user's last activity timestamp.
     *
     * @return the collected tasks without duplicates
     */
    List<Task> getTasksByUser();

    List<Task> getTasksByAssignedUser(User user);
}