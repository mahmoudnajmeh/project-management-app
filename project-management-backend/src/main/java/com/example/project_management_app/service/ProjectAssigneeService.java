package com.example.project_management_app.service;

import com.example.project_management_app.entity.Project;
import com.example.project_management_app.entity.Team;
import com.example.project_management_app.entity.User;
import com.example.project_management_app.repository.ProjectRepository;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
@Transactional(readOnly = true)
public class ProjectAssigneeService {

    @Autowired
    private ProjectRepository projectRepository;

    @Autowired
    private UserService userService;

    @Autowired
    private AccountService accountService;

    public List<User> getEligibleUsers(Long projectId) {
        Project project = projectRepository.findById(projectId)
                .orElseThrow(() -> new IllegalArgumentException("Project not found"));
        User currentUser = accountService.getCurrentUser();
        Team team = project.getTeam();
        Map<Long, User> eligible = new LinkedHashMap<>();

        if (project.getCreatedBy() != null) {
            eligible.put(project.getCreatedBy().getId(), project.getCreatedBy());
        }

        if (team != null) {
            if (team.getCreatedBy() != null) {
                eligible.put(team.getCreatedBy().getId(), team.getCreatedBy());
            }
            for (User member : userService.getTeamMembers(team.getId())) {
                eligible.put(member.getId(), member);
            }
        }

        for (var task : project.getTasks()) {
            if (task.getAssignedUser() != null) {
                eligible.put(task.getAssignedUser().getId(), task.getAssignedUser());
            }
        }

        if (!eligible.containsKey(currentUser.getId())) {
            throw new org.springframework.security.access.AccessDeniedException("Not a member of this project");
        }

        return List.copyOf(eligible.values());
    }

    public void validateAssignee(Long projectId, Long assignedUserId) {
        Project project = projectRepository.findById(projectId)
                .orElseThrow(() -> new IllegalArgumentException("Project not found"));
        if (project.getTeam() != null && (project.getCreatedBy() == null
                || !project.getCreatedBy().getId().equals(accountService.getCurrentUser().getId()))) {
            throw new org.springframework.security.access.AccessDeniedException("Only the project owner can assign project tasks");
        }
        if (assignedUserId == null || getEligibleUsers(projectId).stream()
                .noneMatch(user -> user.getId().equals(assignedUserId))) {
            throw new org.springframework.security.access.AccessDeniedException("Assignee is not part of this project");
        }
    }
}
