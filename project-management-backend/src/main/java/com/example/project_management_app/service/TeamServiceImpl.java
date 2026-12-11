package com.example.project_management_app.service;

import com.example.project_management_app.entity.Team;
import com.example.project_management_app.entity.User;
import com.example.project_management_app.entity.TeamInvitation;
import com.example.project_management_app.repository.TeamInvitationRepository;
import com.example.project_management_app.repository.ProjectRepository;
import com.example.project_management_app.repository.TeamRepository;
import com.example.project_management_app.repository.UserRepository;
import com.example.project_management_app.util.SecurityUtils;

import org.hibernate.Hibernate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.ArrayList;
import java.util.HexFormat;
import java.time.LocalDateTime;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Manages persisted teams, membership access, and team photos, initializing
 * member profile data for returned team views.
 */
@Service
@Transactional
public class TeamServiceImpl implements TeamService {

    @Autowired
    private UserService userService;

    @Autowired
    private TeamRepository teamRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private SecurityUtils securityUtils;

    @Autowired
    private FileStorageService fileStorageService;

    @Autowired
    private ProjectRepository projectRepository;

    @Autowired
    private TeamInvitationRepository invitationRepository;

    @Autowired
    private EmailService emailService;

    @Value("${app.invitation.expiration-hours:72}")
    private int invitationExpirationHours;

    @Override
    public Team createTeam(String name, String description) {
        User currentUser = securityUtils.getCurrentUser();

        Team team = new Team(name, description, currentUser);

        team.setMembers(new ArrayList<>(List.of(currentUser)));

        return teamRepository.save(team);
    }

    @Override
    public Team getTeamById(Long id) {
        Team team = teamRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Team not found with id: " + id));

        User currentUser = securityUtils.getCurrentUser();
        if (!isUserInTeam(id, currentUser.getId()) && !isTeamCreator(id, currentUser.getId()) &&
                !currentUser.getRole().name().equals("ROLE_ADMIN") && !canManageMembership(team, currentUser)) {
            throw new RuntimeException("You don't have access to this team");
        }

        if (team.getCreatedBy() != null) {
            team.getCreatedBy().getProfilePictureFileName();
        }
        if (team.getMembers() != null) {
            team.getMembers().forEach(member -> {
                member.getProfilePictureFileName();
            });
        }

        if (team.getTeamPhotoFileName() != null) {
            team.setTeamPhotoUrl(fileStorageService.getTeamPhotoUrl(team.getId()));
        }

        return team;
    }

    @Override
    public List<Team> getAllTeams() {
        User currentUser = securityUtils.getCurrentUser();
        if (currentUser.getRole().name().equals("ROLE_ADMIN")) {
            List<Team> teams = teamRepository.findAll();
            teams.forEach(team -> {
                if (team.getCreatedBy() != null) {
                    team.getCreatedBy().getProfilePictureFileName();
                }
                if (team.getMembers() != null) {
                    team.getMembers().forEach(member -> {
                        member.getProfilePictureFileName();
                    });
                }
                if (team.getTeamPhotoFileName() != null) {
                    team.setTeamPhotoUrl(fileStorageService.getTeamPhotoUrl(team.getId()));
                }
            });
            return teams;
        }
        return getMyTeams();
    }

    @Override
    public List<Team> getMyTeams() {
        User currentUser = securityUtils.getCurrentUser();
        List<Team> teams = teamRepository.findByMembers_IdAndMembers_IdIsNotNull(currentUser.getId());

        for (Team team : teams) {
            Hibernate.initialize(team.getMembers());
            Hibernate.initialize(team.getCreatedBy());

            if (team.getTeamPhotoFileName() != null) {
                team.setTeamPhotoUrl(fileStorageService.getTeamPhotoUrl(team.getId()));
            }
        }

        return teams;
    }

    @Override
    public List<Team> getTeamsByUser(Long userId) {
        User currentUser = securityUtils.getCurrentUser();
        User targetUser = userRepository.findById(userId)
                .orElseThrow(() -> new RuntimeException("User not found with id: " + userId));

        if (!currentUser.getId().equals(userId) && !currentUser.getRole().name().equals("ROLE_ADMIN")) {
            throw new RuntimeException("You don't have permission to view this user's teams");
        }

        List<Team> teams = teamRepository.findByMembers_IdAndMembers_IdIsNotNull(userId);

        teams.forEach(team -> {
            if (team.getCreatedBy() != null) {
                team.getCreatedBy().getProfilePictureFileName();
            }
            if (team.getMembers() != null) {
                team.getMembers().forEach(member -> {
                    member.getProfilePictureFileName();
                });
            }
            if (team.getTeamPhotoFileName() != null) {
                team.setTeamPhotoUrl(fileStorageService.getTeamPhotoUrl(team.getId()));
            }
        });

        return teams;
    }

    @Override
    public Team updateTeam(Long id, String name, String description) {
        Team team = getTeamById(id);

        User currentUser = securityUtils.getCurrentUser();
        if (!team.getCreatedBy().getId().equals(currentUser.getId())) {
            throw new RuntimeException("Only the team creator can update the team");
        }

        team.setName(name);
        team.setDescription(description);

        return teamRepository.save(team);
    }

    @Override
    public void deleteTeam(Long id) {
        teamRepository.findForMembershipById(id).orElseThrow(() -> new IllegalArgumentException("Team not found"));
        Team team = getTeamById(id);

        User currentUser = securityUtils.getCurrentUser();
        if (!team.getCreatedBy().getId().equals(currentUser.getId()) &&
                !currentUser.getRole().name().equals("ROLE_ADMIN")) {
            throw new RuntimeException("Only the team creator or admin can delete the team");
        }

        var linkedProjects = projectRepository.findByTeamAndTeamIsNotNull(team);
        if (linkedProjects.stream().anyMatch(project -> project.getCreatedBy() == null
                || !project.getCreatedBy().getId().equals(currentUser.getId()))) {
            throw new AccessDeniedException("Project owners must detach this team before deletion");
        }

        if (team.getTeamPhotoFileName() != null) {
            try {
                fileStorageService.deleteTeamPhoto(team.getTeamPhotoFileName());
            } catch (IOException e) {
                System.err.println("Failed to delete team photo: " + e.getMessage());
            }
        }

        linkedProjects.forEach(project -> project.setTeam(null));
        invitationRepository.deleteByTeam_Id(id);
        teamRepository.delete(team);
    }

    @Override
    public Team addMemberToTeam(Long teamId, Long userId) {
        teamRepository.findForMembershipById(teamId).orElseThrow(() -> new IllegalArgumentException("Team not found"));
        Team team = getTeamById(teamId);
        User userToAdd = userRepository.findById(userId)
                .orElseThrow(() -> new RuntimeException("User not found with id: " + userId));

        User currentUser = securityUtils.getCurrentUser();
        if (!canManageMembership(team, currentUser)) {
            throw new RuntimeException("Only the team creator can add members");
        }

        if (containsMember(team, userId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "User is already a member of this team");
        }

        if (team.getMembers() == null) {
            team.setMembers(new ArrayList<>());
        }
        team.getMembers().add(userToAdd);
        invitationRepository.findByTeam_IdAndRecipient_Id(teamId, userId).ifPresent(invitation -> {
            invitation.setAccepted(true);
            invitation.setAcceptedAt(LocalDateTime.now());
        });
        return teamRepository.save(team);
    }

    @Override
    public Team removeMemberFromTeam(Long teamId, Long userId) {
        teamRepository.findForMembershipById(teamId).orElseThrow(() -> new IllegalArgumentException("Team not found"));
        Team team = getTeamById(teamId);

        User currentUser = securityUtils.getCurrentUser();
        if (!canManageMembership(team, currentUser)) {
            throw new RuntimeException("Only the team creator can remove members");
        }

        if (team.getCreatedBy().getId().equals(userId)) {
            throw new RuntimeException("Cannot remove the team creator");
        }

        User userToRemove = userRepository.findById(userId)
                .orElseThrow(() -> new RuntimeException("User not found with id: " + userId));

        boolean removed = team.getMembers().removeIf(member -> member.getId().equals(userId));
        if (!removed) {
            throw new RuntimeException("User is not a member of this team");
        }

        return teamRepository.save(team);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public TeamInvitation inviteMember(Long teamId, String email) throws Exception {
        Team team = teamRepository.findForMembershipById(teamId)
                .orElseThrow(() -> new IllegalArgumentException("Team not found"));
        User inviter = securityUtils.getCurrentUser();
        if (!canManageMembership(team, inviter)) {
            throw new AccessDeniedException("Only a team or project owner can invite team members");
        }
        if (email == null || email.isBlank()) {
            throw new IllegalArgumentException("Registered email is required");
        }
        User recipient = userRepository.findByEmailIgnoreCase(email.trim())
                .orElseThrow(() -> new IllegalArgumentException("No registered user has this email address"));
        if (containsMember(team, recipient.getId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "User is already a member of this team");
        }
        TeamInvitation invitation = invitationRepository.findByTeam_IdAndRecipient_Id(teamId, recipient.getId())
                .orElseGet(TeamInvitation::new);
        if (invitation.getId() != null && !invitation.isAccepted() && invitation.getExpiresAt().isAfter(LocalDateTime.now())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "An invitation is already pending for this user and team");
        }
        String token = emailService.generateInvitationToken(recipient.getEmail(), teamId);
        invitation.setTeam(team);
        invitation.setRecipient(recipient);
        invitation.setTokenHash(hashToken(token));
        invitation.setExpiresAt(LocalDateTime.now().plusHours(invitationExpirationHours));
        invitation.setAccepted(false);
        invitation.setAcceptedAt(null);
        TeamInvitation saved = invitationRepository.saveAndFlush(invitation);
        emailService.sendTeamInvitationEmail(recipient.getEmail(), team.getName(), inviter.getUsername(), token);
        return saved;
    }

    @Override
    public Team acceptInvitation(Long teamId, String token) {
        Team team = teamRepository.findForMembershipById(teamId)
                .orElseThrow(() -> new IllegalArgumentException("Team not found"));
        User user = securityUtils.getCurrentUser();
        if (token == null || !emailService.validateInvitationToken(token)
                || !user.getEmail().equalsIgnoreCase(emailService.getEmailFromToken(token))) {
            throw new AccessDeniedException("Invitation does not belong to the authenticated user");
        }
        TeamInvitation invitation = invitationRepository.findByTeam_IdAndRecipient_Id(teamId, user.getId())
                .orElseThrow(() -> new AccessDeniedException("Invitation not found for this user and team"));
        if (!MessageDigest.isEqual(invitation.getTokenHash().getBytes(StandardCharsets.UTF_8),
                hashToken(token).getBytes(StandardCharsets.UTF_8))) {
            throw new AccessDeniedException("Invitation token does not match this team invitation");
        }
        if (!invitation.getExpiresAt().isAfter(LocalDateTime.now())) {
            throw new IllegalArgumentException("Invitation has expired");
        }
        if (invitation.isAccepted() || containsMember(team, user.getId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Invitation has already been accepted or user is already a member");
        }
        if (team.getMembers() == null) {
            team.setMembers(new ArrayList<>());
        }
        team.getMembers().add(userRepository.findById(user.getId()).orElseThrow());
        invitation.setAccepted(true);
        invitation.setAcceptedAt(LocalDateTime.now());
        return teamRepository.save(team);
    }

    @Override
    public List<TeamInvitation> getMyInvitations() {
        return invitationRepository.findByRecipient_IdAndAcceptedFalseAndExpiresAtAfter(
                securityUtils.getCurrentUser().getId(), LocalDateTime.now());
    }

    private boolean canManageMembership(Team team, User user) {
        return team.getCreatedBy() != null && team.getCreatedBy().getId().equals(user.getId())
                || projectRepository.findByTeamAndTeamIsNotNull(team).stream().anyMatch(project -> project.getCreatedBy() != null
                && project.getCreatedBy().getId().equals(user.getId()));
    }

    private boolean containsMember(Team team, Long userId) {
        return team.getCreatedBy() != null && team.getCreatedBy().getId().equals(userId)
                || team.getMembers() != null && team.getMembers().stream().anyMatch(member -> member.getId().equals(userId));
    }

    private String hashToken(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public List<User> getTeamMembers(Long teamId) {
        User currentUser = securityUtils.getCurrentUser();
        if (!isUserInTeam(teamId, currentUser.getId()) && !isTeamCreator(teamId, currentUser.getId()) &&
                !currentUser.getRole().name().equals("ROLE_ADMIN")) {
            throw new RuntimeException("You don't have access to this team");
        }

        List<User> members = userService.getTeamMembers(teamId);

        members.forEach(member -> {
            member.getProfilePictureFileName();
            member.getProfilePictureUrl();
            member.getProfilePicturePath();
        });

        return members;
    }

    @Override
    public boolean isUserInTeam(Long teamId, Long userId) {
        return teamRepository.findByMembers_IdAndMembers_IdIsNotNull(userId).stream()
                .anyMatch(team -> team.getId().equals(teamId));
    }

    @Override
    public boolean isTeamCreator(Long teamId, Long userId) {
        Team team = teamRepository.findById(teamId)
                .orElseThrow(() -> new RuntimeException("Team not found with id: " + teamId));
        return team.getCreatedBy().getId().equals(userId);
    }

    @Override
    public Team updateTeamPhoto(Long teamId, MultipartFile file) throws Exception {
        Team team = getTeamById(teamId);

        User currentUser = securityUtils.getCurrentUser();
        if (!team.getCreatedBy().getId().equals(currentUser.getId())) {
            throw new RuntimeException("Only the team creator can update the team photo");
        }

        if (file.isEmpty()) {
            throw new RuntimeException("File is empty");
        }

        if (file.getSize() > 10 * 1024 * 1024) {
            throw new RuntimeException("File size exceeds 10MB limit");
        }

        String contentType = file.getContentType();
        if (contentType == null || !contentType.startsWith("image/")) {
            throw new RuntimeException("Only image files are allowed");
        }

        if (team.getTeamPhotoFileName() != null) {
            try {
                fileStorageService.deleteTeamPhoto(team.getTeamPhotoFileName());
            } catch (IOException e) {
                System.err.println("Failed to delete old team photo: " + e.getMessage());
            }
        }

        System.out.println("Original filename: " + file.getOriginalFilename());
        System.out.println("Content type: " + file.getContentType());
        System.out.println("File size: " + file.getSize());

        String fileName = fileStorageService.storeTeamPhoto(file, teamId);

        System.out.println("Generated filename: " + fileName);

        team.setTeamPhotoFileName(fileName);
        team.setTeamPhotoContentType(contentType);
        team.setTeamPhotoSize(file.getSize());
        team.setTeamPhotoPath("./uploads/team-photos/" + fileName);
        team.setTeamPhotoUrl(fileStorageService.getTeamPhotoUrl(teamId));

        return teamRepository.save(team);
    }

    @Override
    public void deleteTeamPhoto(Long teamId) throws Exception {
        Team team = getTeamById(teamId);

        User currentUser = securityUtils.getCurrentUser();
        if (!team.getCreatedBy().getId().equals(currentUser.getId())) {
            throw new RuntimeException("Only the team creator can delete the team photo");
        }

        if (team.getTeamPhotoFileName() == null) {
            throw new RuntimeException("Team has no photo to delete");
        }

        fileStorageService.deleteTeamPhoto(team.getTeamPhotoFileName());

        team.setTeamPhotoFileName(null);
        team.setTeamPhotoContentType(null);
        team.setTeamPhotoSize(null);
        team.setTeamPhotoPath(null);
        team.setTeamPhotoUrl(null);

        teamRepository.save(team);
    }
}
