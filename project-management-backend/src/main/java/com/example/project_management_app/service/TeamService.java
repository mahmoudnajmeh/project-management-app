package com.example.project_management_app.service;

import com.example.project_management_app.entity.Team;
import com.example.project_management_app.entity.User;
import com.example.project_management_app.entity.TeamInvitation;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;

/**
 * Defines team membership and photo operations performed on behalf of the
 * authenticated user.
 */
public interface TeamService {
    Team createTeam(String name, String description);
    Team getTeamById(Long id);
    List<Team> getAllTeams();
    List<Team> getMyTeams();
    List<Team> getTeamsByUser(Long userId);
    Team updateTeam(Long id, String name, String description);
    void deleteTeam(Long id);
    Team addMemberToTeam(Long teamId, Long userId);
    Team removeMemberFromTeam(Long teamId, Long userId);
    TeamInvitation inviteMember(Long teamId, String email) throws Exception;
    Team acceptInvitation(Long teamId, String token);
    List<TeamInvitation> getMyInvitations();

    /**
     * Returns team members after checking access for a member, creator, or admin.
     * Profile picture fields are initialized before the result is returned.
     *
     * @param teamId the team identifier
     * @return the team members
     * @throws RuntimeException if the authenticated user lacks access
     */
    List<User> getTeamMembers(Long teamId);

    boolean isUserInTeam(Long teamId, Long userId);
    boolean isTeamCreator(Long teamId, Long userId);

    /**
     * Replaces a team photo on behalf of the team creator.
     *
     * @param teamId the team identifier
     * @param file a nonempty image upload no larger than 10 MiB
     * @return the team with the stored photo metadata
     * @throws Exception if authorization, validation, or storage fails
     */
    Team updateTeamPhoto(Long teamId, MultipartFile file) throws Exception;

    void deleteTeamPhoto(Long teamId) throws Exception;
}
