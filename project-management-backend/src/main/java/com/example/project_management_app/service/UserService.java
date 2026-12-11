package com.example.project_management_app.service;

import com.example.project_management_app.entity.Project;
import com.example.project_management_app.entity.Team;
import com.example.project_management_app.entity.User;
import com.example.project_management_app.repository.TeamRepository;
import com.example.project_management_app.repository.UserRepository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaUpdate;
import jakarta.persistence.criteria.Root;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Service
@Transactional
public class UserService {

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private TeamRepository teamRepository;

    @Autowired
    private AccountService accountService;

    public List<User> getUsersInSameTeam(User user) {
        List<Team> userTeams = teamRepository.findByMembers_IdAndMembers_IdIsNotNull(user.getId());

        if (userTeams.isEmpty()) {
            return new ArrayList<>();
        }

        List<User> teamMembers = new ArrayList<>();
        for (Team team : userTeams) {
            List<User> members = getTeamMembers(team.getId());
            teamMembers.addAll(members);
        }

        return teamMembers.stream().distinct().toList();
    }

    public List<User> getUsersInProjectTeam(Long projectId) {
        User currentUser = accountService.getCurrentUser();
        List<Team> userTeams = teamRepository.findByMembers_IdAndMembers_IdIsNotNull(currentUser.getId());

        if (userTeams.isEmpty()) {
            return new ArrayList<>();
        }

        List<User> teamMembers = new ArrayList<>();
        for (Team team : userTeams) {
            List<User> members = getTeamMembers(team.getId());
            teamMembers.addAll(members);
        }

        return teamMembers.stream().distinct().toList();
    }

    public List<User> getAllUsersInOrganization() {
        return userRepository.findAll();
    }

    public List<User> getTeamMembers(Long teamId) {
        return teamRepository.findWithMembersByIdAndIdIsNotNull(teamId)
                .map(team -> new ArrayList<>(team.getMembers().stream().distinct().toList()))
                .orElseGet(ArrayList::new);
    }

    public List<Project> findProjectsWithAssignedTasks(User user) {
        return entityManager.createQuery(
                        "SELECT DISTINCT p FROM Project p LEFT JOIN FETCH p.createdBy LEFT JOIN FETCH p.tasks tasks " +
                                "LEFT JOIN FETCH tasks.assignedUser " +
                                "WHERE EXISTS (SELECT t.id FROM Task t WHERE t.project = p AND t.assignedUser = :user)",
                        Project.class)
                .setParameter("user", user)
                .getResultList();
    }

    /**
     * Bypasses lifecycle callbacks so activity updates do not change updatedAt.
     */
    public void updateLastActivity(Long userId, LocalDateTime lastActivity) {
        CriteriaBuilder builder = entityManager.getCriteriaBuilder();
        CriteriaUpdate<User> update = builder.createCriteriaUpdate(User.class);
        Root<User> user = update.from(User.class);
        update.set(user.get("lastActivity"), lastActivity).where(
                builder.equal(user.get("id"), builder.parameter(Long.class, "userId")));
        entityManager.createQuery(update).setParameter("userId", userId).executeUpdate();
    }

    /**
     * Atomically protects manual avatars, flushing pending uploads before the guard
     * and clearing stale managed users after the update.
     */
    public int updateOAuthProfilePictureUrl(Long userId, String avatarUrl) {
        CriteriaBuilder builder = entityManager.getCriteriaBuilder();
        CriteriaUpdate<User> update = builder.createCriteriaUpdate(User.class);
        Root<User> user = update.from(User.class);
        update.set(user.get("profilePictureUrl"), avatarUrl).where(
                builder.equal(user.get("id"), builder.parameter(Long.class, "userId")),
                builder.or(builder.isNull(user.get("profilePictureFileName")),
                        builder.equal(builder.trim(user.<String>get("profilePictureFileName")), "")));
        entityManager.flush();
        int updated = entityManager.createQuery(update).setParameter("userId", userId).executeUpdate();
        entityManager.clear();
        return updated;
    }
}
