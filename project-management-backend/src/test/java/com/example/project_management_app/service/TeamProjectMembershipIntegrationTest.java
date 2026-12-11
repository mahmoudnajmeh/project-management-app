package com.example.project_management_app.service;

import com.example.project_management_app.controller.*;
import com.example.project_management_app.dto.ProjectDto;
import com.example.project_management_app.entity.*;
import com.example.project_management_app.pipeline.event.ActivityEventPublisher;
import com.example.project_management_app.repository.*;
import com.example.project_management_app.util.SecurityUtils;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@DataJpaTest(showSql = false, properties = {
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "app.invitation.secret=team-invitation-test-secret-with-at-least-32-bytes",
        "app.invitation.expiration-hours=72"
})
@ContextConfiguration(classes = CalendarActivityIntegrationTest.JpaConfiguration.class)
@Import({TeamServiceImpl.class, ProjectServiceImpl.class, ProjectAssigneeService.class, TaskServiceImpl.class,
        UserService.class, EmailService.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class TeamProjectMembershipIntegrationTest {
    @Autowired private TeamService teamService;
    @Autowired private ProjectService projectService;
    @Autowired private TaskService taskService;
    @Autowired private EmailService emailService;
    @Autowired private TeamRepository teams;
    @Autowired private ProjectRepository projects;
    @Autowired private TaskRepository tasks;
    @Autowired private UserRepository users;
    @Autowired private TeamInvitationRepository invitations;
    @Autowired private EntityManager entityManager;
    @Autowired private PlatformTransactionManager transactionManager;
    @MockBean private AccountService accountService;
    @MockBean private SecurityUtils securityUtils;
    @MockBean private NotificationService notificationService;
    @MockBean private ActivityEventPublisher activityEventPublisher;
    @MockBean private FileStorageService fileStorageService;
    @MockBean private JavaMailSender mailSender;
    @MockBean private TemplateEngine templateEngine;

    private final AtomicReference<User> current = new AtomicReference<>();
    private final Map<String, String> tokens = new HashMap<>();
    private TransactionTemplate transaction;
    private MockMvc mvc;
    private User owner;
    private User member;
    private User recipient;
    private User individual;
    private Team team;
    private Project project;

    @BeforeEach
    void setUp() {
        when(accountService.getCurrentUser()).thenAnswer(invocation -> current.get());
        when(securityUtils.getCurrentUser()).thenAnswer(invocation -> current.get());
        when(mailSender.createMimeMessage()).thenAnswer(invocation -> new MimeMessage((Session) null));
        when(templateEngine.process(eq("invitation-email"), any(Context.class))).thenAnswer(invocation -> {
            Context context = invocation.getArgument(1);
            String link = (String) context.getVariable("invitationLink");
            tokens.put((String) context.getVariable("email"), link.substring(link.indexOf("invitation=") + 11));
            return "<p>Team invitation</p>";
        });
        transaction = new TransactionTemplate(transactionManager);
        transaction.executeWithoutResult(status -> {
            invitations.deleteAll();
            tasks.deleteAll();
            projects.deleteAll();
            teams.deleteAll();
            users.deleteAll();
            entityManager.flush();
            owner = user("owner");
            member = user("member");
            recipient = user("recipient");
            individual = user("individual");
            current.set(owner);
            team = teamService.createTeam("Team", "Team");
            team.getMembers().add(member);
            project = projects.saveAndFlush(new Project("Project", "Project", owner, null));
            tasks.saveAndFlush(new Task("Individual task", "Task", project, individual));
        });
        tokens.clear();
        TeamController teamController = new TeamController();
        ReflectionTestUtils.setField(teamController, "teamService", teamService);
        ProjectController projectController = new ProjectController();
        ReflectionTestUtils.setField(projectController, "projectService", projectService);
        ReflectionTestUtils.setField(projectController, "accountService", accountService);
        UserController userController = new UserController();
        ReflectionTestUtils.setField(userController, "teamService", teamService);
        ReflectionTestUtils.setField(userController, "accountService", accountService);
        TaskController taskController = new TaskController();
        ReflectionTestUtils.setField(taskController, "taskService", taskService);
        mvc = MockMvcBuilders.standaloneSetup(teamController, projectController, userController, taskController)
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test
    void associationGrantsExistingMembersProjectAccessWithoutOwnershipOrRoleChanges() throws Exception {
        associate();
        current.set(member);
        mvc.perform(get("/api/projects/{id}", project.getId())).andExpect(status().isOk())
                .andExpect(jsonPath("$.teamId").value(team.getId()))
                .andExpect(jsonPath("$.createdBy.id").value(owner.getId()));
        mvc.perform(get("/api/projects/my-projects")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(project.getId()));
        mvc.perform(get("/api/projects/search").param("name", "Project")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(project.getId()));
        mvc.perform(get("/api/projects/{id}/members", project.getId())).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3));
        mvc.perform(put("/api/projects/{id}", project.getId()).contentType("application/json").content("{\"name\":\"Forbidden\"}"))
                .andExpect(status().is4xxClientError());
        mvc.perform(delete("/api/projects/{id}", project.getId())).andExpect(status().is4xxClientError());
        assertEquals(User.Role.ROLE_USER, users.findById(member.getId()).orElseThrow().getRole());
        assertEquals("Project", projects.findById(project.getId()).orElseThrow().getName());
    }

    @Test
    void acceptedRegisteredUserAutomaticallyJoinsTheAssociatedProject() throws Exception {
        associate();
        mvc.perform(post("/api/teams/{id}/invitations", team.getId()).contentType("application/json")
                        .content("{\"email\":\" RECIPIENT@example.com \",\"role\":\"ROLE_ADMIN\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/teams/{id}/invitations", team.getId()).contentType("application/json")
                        .content("{\"email\":\"RECIPIENT@example.com\",\"role\":\"ROLE_ADMIN\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.teamId").value(team.getId()))
                .andExpect(jsonPath("$.tokenHash").doesNotExist()).andExpect(jsonPath("$.recipient").doesNotExist());
        String token = tokens.get(recipient.getEmail());
        assertNotNull(token);
        assertNotEquals(token, invitations.findAll().get(0).getTokenHash());
        current.set(recipient);
        mvc.perform(get("/api/teams/invitations")).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
        accept(token);
        mvc.perform(get("/api/teams/invitations")).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/projects/{id}", project.getId())).andExpect(status().isOk());
        mvc.perform(get("/api/projects/my-projects")).andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(project.getId()));
        assertEquals(User.Role.ROLE_USER, users.findById(recipient.getId()).orElseThrow().getRole());
        assertEquals(owner.getId(), projects.findById(project.getId()).orElseThrow().getCreatedBy().getId());
    }

    @Test
    void alreadyAcceptedMembersGainExistingProjectAccessWhenOwnerRestoresTeamAssociation() throws Exception {
        teamService.inviteMember(team.getId(), recipient.getEmail());
        String token = tokens.get(recipient.getEmail());
        current.set(recipient);
        accept(token);
        mvc.perform(get("/api/projects/my-projects")).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/projects/{id}", project.getId())).andExpect(status().isForbidden());
        current.set(owner);
        associate();
        transaction.executeWithoutResult(status -> {
            projects.saveAndFlush(new Project("Unrelated private project", "Private", owner, null));
            entityManager.clear();
        });
        current.set(recipient);
        for (int refresh = 0; refresh < 2; refresh++) {
            mvc.perform(get("/api/projects/my-projects")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(1))
                    .andExpect(jsonPath("$[0].id").value(project.getId()))
                    .andExpect(jsonPath("$[0].createdBy.id").value(owner.getId()))
                    .andExpect(jsonPath("$[0].tasks.length()").value(1));
            mvc.perform(get("/api/projects/search").param("name", "Project")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(1))
                    .andExpect(jsonPath("$[0].id").value(project.getId()));
            mvc.perform(get("/api/projects/{id}", project.getId())).andExpect(status().isOk());
        }
        mvc.perform(get("/api/projects/{id}/members", project.getId())).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + recipient.getId() + ")].id").value(org.hamcrest.Matchers.contains(recipient.getId().intValue())));
        mvc.perform(put("/api/projects/{id}", project.getId()).contentType("application/json").content("{\"name\":\"Forbidden\"}"))
                .andExpect(status().is4xxClientError());
        mvc.perform(delete("/api/projects/{id}", project.getId())).andExpect(status().is4xxClientError());
        mvc.perform(delete("/api/projects/{id}/team", project.getId())).andExpect(status().isForbidden());
        mvc.perform(post("/api/teams/{id}/members/{userId}", team.getId(), individual.getId()))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/tasks").contentType("application/json").content("{\"title\":\"Forbidden\",\"projectId\":"
                        + project.getId() + ",\"assignedUserId\":" + recipient.getId() + "}"))
                .andExpect(status().isForbidden());
        assertTrue(invitations.findAll().get(0).isAccepted());
        assertEquals(1, invitations.count());
        verify(mailSender, times(1)).send(any(MimeMessage.class));
        assertEquals(User.Role.ROLE_USER, users.findById(recipient.getId()).orElseThrow().getRole());
    }

    @Test
    void acceptedInvitationsDoNotRestoreProjectAccessAfterMembershipIsRevoked() throws Exception {
        associate();
        teamService.inviteMember(team.getId(), recipient.getEmail());
        String token = tokens.get(recipient.getEmail());
        current.set(recipient);
        accept(token);
        mvc.perform(get("/api/projects/my-projects")).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));
        current.set(owner);
        teamService.removeMemberFromTeam(team.getId(), recipient.getId());
        current.set(recipient);
        mvc.perform(get("/api/projects/my-projects")).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/projects/search").param("name", "Project")).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/projects/{id}", project.getId())).andExpect(status().isForbidden());
        mvc.perform(post("/api/teams/{id}/invitations/accept", team.getId()).contentType("application/json")
                .content(tokenBody(token))).andExpect(status().isConflict());
        assertTrue(invitations.findAll().get(0).isAccepted());
    }

    @Test
    void legacyInvitationEndpointCanTargetARegisteredTeamMemberWithoutRegistration() throws Exception {
        mvc.perform(post("/api/users/invite").contentType("application/json").content(
                        "{\"email\":\"recipient@example.com\",\"teamId\":" + team.getId() + ",\"role\":\"ROLE_ADMIN\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.email").value(recipient.getEmail()));
        current.set(recipient);
        accept(tokens.get(recipient.getEmail()));
        assertEquals(User.Role.ROLE_USER, users.findById(recipient.getId()).orElseThrow().getRole());
    }

    @Test
    void unknownEmailsDuplicateInvitationsAndExistingMembershipsAreRejected() throws Exception {
        mvc.perform(post("/api/teams/{id}/invitations", team.getId()).contentType("application/json")
                        .content("{\"email\":\"unknown@example.com\"}"))
                .andExpect(status().isBadRequest());
        teamService.inviteMember(team.getId(), recipient.getEmail());
        mvc.perform(post("/api/teams/{id}/invitations", team.getId()).contentType("application/json")
                        .content("{\"email\":\"RECIPIENT@example.com\"}"))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/teams/{id}/invitations", team.getId()).contentType("application/json")
                        .content("{\"email\":\"member@example.com\"}"))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/teams/{id}/members/{userId}", team.getId(), member.getId())).andExpect(status().isConflict());
        assertEquals(1, invitations.count());
        verify(mailSender, times(1)).send(any(MimeMessage.class));
    }

    @Test
    void acceptanceRequiresTheIntendedAuthenticatedRecipientAndMatchingTeamToken() throws Exception {
        teamService.inviteMember(team.getId(), recipient.getEmail());
        String token = tokens.get(recipient.getEmail());
        current.set(individual);
        mvc.perform(post("/api/teams/{id}/invitations/accept", team.getId()).contentType("application/json")
                        .content(tokenBody(token))).andExpect(status().isForbidden());
        current.set(recipient);
        mvc.perform(post("/api/teams/{id}/invitations/accept", team.getId()).contentType("application/json")
                        .content(tokenBody(emailService.generateInvitationToken(recipient.getEmail())))).andExpect(status().isForbidden());
        mvc.perform(post("/api/teams/{id}/invitations/accept", team.getId()).contentType("application/json")
                        .content(tokenBody(token + "tampered"))).andExpect(status().isForbidden());
        assertFalse(invitations.findAll().get(0).isAccepted());
        accept(token);
        mvc.perform(post("/api/teams/{id}/invitations/accept", team.getId()).contentType("application/json")
                        .content(tokenBody(token))).andExpect(status().isConflict());
        assertEquals(1, teamService.getTeamMembers(team.getId()).stream().filter(user -> user.getId().equals(recipient.getId())).count());
    }

    @Test
    void expiredInvitationsCanBeReissuedWithoutAllowingThePreviousToken() throws Exception {
        teamService.inviteMember(team.getId(), recipient.getEmail());
        String previous = tokens.get(recipient.getEmail());
        transaction.executeWithoutResult(status -> invitations.findAll().get(0).setExpiresAt(LocalDateTime.now().minusMinutes(1)));
        current.set(recipient);
        mvc.perform(post("/api/teams/{id}/invitations/accept", team.getId()).contentType("application/json")
                        .content(tokenBody(previous))).andExpect(status().isBadRequest());
        current.set(owner);
        teamService.inviteMember(team.getId(), recipient.getEmail());
        String fresh = tokens.get(recipient.getEmail());
        assertNotEquals(previous, fresh);
        assertEquals(1, invitations.count());
        current.set(recipient);
        mvc.perform(post("/api/teams/{id}/invitations/accept", team.getId()).contentType("application/json")
                        .content(tokenBody(previous))).andExpect(status().isForbidden());
        accept(fresh);
    }

    @Test
    void ordinaryMembersCannotManageMembershipOrReassignTasksButCanCompleteAssignedTasks() throws Exception {
        associate();
        long assigned = taskService.createTask(new com.example.project_management_app.dto.TaskDto(
                "Assigned", "Task", project.getId(), member.getId())).getId();
        current.set(member);
        mvc.perform(post("/api/teams/{id}/invitations", team.getId()).contentType("application/json")
                        .content("{\"email\":\"recipient@example.com\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/teams/{id}/members/{userId}", team.getId(), recipient.getId())).andExpect(status().isForbidden());
        mvc.perform(delete("/api/teams/{id}/members/{userId}", team.getId(), owner.getId())).andExpect(status().isForbidden());
        mvc.perform(delete("/api/projects/{id}/team", project.getId())).andExpect(status().isForbidden());
        mvc.perform(put("/api/tasks/{id}", assigned).contentType("application/json")
                        .content("{\"assignedUserId\":" + owner.getId() + "}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/tasks").contentType("application/json").content("{\"title\":\"Forbidden\",\"projectId\":"
                        + project.getId() + ",\"assignedUserId\":" + member.getId() + "}"))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/tasks/{id}", assigned).contentType("application/json").content("{\"status\":\"DONE\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DONE"));
    }

    @Test
    void detachingTeamsAndRemovingMembersPreservesIndividualTaskAccess() throws Exception {
        associate();
        teamService.removeMemberFromTeam(team.getId(), member.getId());
        current.set(member);
        mvc.perform(get("/api/projects/{id}", project.getId())).andExpect(status().isForbidden());
        current.set(individual);
        mvc.perform(get("/api/projects/{id}", project.getId())).andExpect(status().isOk());
        current.set(owner);
        mvc.perform(delete("/api/projects/{id}/team", project.getId())).andExpect(status().isOk());
        current.set(individual);
        mvc.perform(get("/api/projects/{id}", project.getId())).andExpect(status().isOk());
        mvc.perform(get("/api/projects/{id}/members", project.getId())).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));
    }

    @Test
    void projectDtoCanAssociateTeamsOnlyForAnAuthorizedProjectOwner() throws Exception {
        ProjectDto input = new ProjectDto("Created with team", "Project");
        input.setTeamId(team.getId());
        Project created = projectService.createProject(input);
        assertEquals(team.getId(), created.getTeamId());
        input.setName("Updated");
        projectService.updateProject(project.getId(), input);
        assertEquals(team.getId(), projects.findById(project.getId()).orElseThrow().getTeamId());
        current.set(member);
        mvc.perform(put("/api/projects/{id}/team/{teamId}", project.getId(), team.getId())).andExpect(status().isForbidden());
        assertThrows(AccessDeniedException.class, () -> projectService.setProjectTeam(project.getId(), null));
        assertThrows(RuntimeException.class, () -> projectService.createProject(input));
    }

    @Test
    void tokensCannotBeReusedAcrossDifferentTeamInvitations() throws Exception {
        Team second = teamService.createTeam("Second", "Team");
        teamService.inviteMember(team.getId(), recipient.getEmail());
        String firstToken = tokens.get(recipient.getEmail());
        teamService.inviteMember(second.getId(), recipient.getEmail());
        String secondToken = tokens.get(recipient.getEmail());
        current.set(recipient);
        mvc.perform(post("/api/teams/{id}/invitations/accept", second.getId()).contentType("application/json")
                        .content(tokenBody(firstToken))).andExpect(status().isForbidden());
        mvc.perform(post("/api/teams/{id}/invitations/accept", second.getId()).contentType("application/json")
                        .content(tokenBody(secondToken))).andExpect(status().isOk());
        accept(firstToken);
    }

    @Test
    void deliveryFailureDoesNotLeaveAPendingInvitationOrMembership() throws Exception {
        doThrow(new MailSendException("Delivery unavailable")).when(mailSender).send(any(MimeMessage.class));
        assertThrows(MailSendException.class, () -> teamService.inviteMember(team.getId(), recipient.getEmail()));
        assertEquals(0, invitations.count());
        assertFalse(teamService.isUserInTeam(team.getId(), recipient.getId()));
    }

    @Test
    void smtpAuthenticationFailureIsDistinctFromApplicationAuthenticationAndRollsBackInvitation() throws Exception {
        doThrow(new org.springframework.mail.MailAuthenticationException("Private provider details"))
                .when(mailSender).send(any(MimeMessage.class));
        mvc.perform(post("/api/teams/{id}/invitations", team.getId()).contentType("application/json")
                        .content("{\"email\":\"recipient@example.com\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("SMTP_AUTHENTICATION_FAILED"))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("Private provider details"))));
        assertEquals(0, invitations.count());
        assertFalse(teamService.isUserInTeam(team.getId(), recipient.getId()));
        mvc.perform(post("/api/users/invite").contentType("application/json").content(
                        "{\"email\":\"recipient@example.com\",\"teamId\":" + team.getId() + "}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("SMTP_AUTHENTICATION_FAILED"));
        assertEquals(0, invitations.count());
    }

    @Test
    void transportFailuresDoNotMasqueradeAsLoginFailures() throws Exception {
        doThrow(new MailSendException("Private transport details")).when(mailSender).send(any(MimeMessage.class));
        mvc.perform(post("/api/teams/{id}/invitations", team.getId()).contentType("application/json")
                        .content("{\"email\":\"recipient@example.com\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("EMAIL_DELIVERY_FAILED"))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("Private transport details"))));
        assertEquals(0, invitations.count());
    }

    @Test
    void directMembershipConsumesPendingInvitationsAndPreventsReplay() throws Exception {
        teamService.inviteMember(team.getId(), recipient.getEmail());
        String token = tokens.get(recipient.getEmail());
        teamService.addMemberToTeam(team.getId(), recipient.getId());
        assertTrue(invitations.findAll().get(0).isAccepted());
        current.set(recipient);
        assertThrows(ResponseStatusException.class, () -> teamService.acceptInvitation(team.getId(), token));
        current.set(owner);
        teamService.removeMemberFromTeam(team.getId(), recipient.getId());
        current.set(recipient);
        assertThrows(ResponseStatusException.class, () -> teamService.acceptInvitation(team.getId(), token));
    }

    @Test
    void concurrentInvitationsProduceOnePendingRecordAndOneEmail() throws Exception {
        var executor = java.util.concurrent.Executors.newFixedThreadPool(2);
        var ready = new java.util.concurrent.CountDownLatch(2);
        var start = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.Callable<Integer> invite = () -> {
            ready.countDown();
            assertTrue(start.await(5, java.util.concurrent.TimeUnit.SECONDS));
            try {
                teamService.inviteMember(team.getId(), recipient.getEmail());
                return 200;
            } catch (ResponseStatusException e) {
                return e.getStatusCode().value();
            }
        };
        try {
            var first = executor.submit(invite);
            var second = executor.submit(invite);
            assertTrue(ready.await(5, java.util.concurrent.TimeUnit.SECONDS));
            start.countDown();
            var outcomes = new ArrayList<>(List.of(first.get(10, java.util.concurrent.TimeUnit.SECONDS),
                    second.get(10, java.util.concurrent.TimeUnit.SECONDS)));
            outcomes.sort(Integer::compareTo);
            assertEquals(List.of(200, 409), outcomes);
            assertEquals(1, invitations.count());
            verify(mailSender, times(1)).send(any(MimeMessage.class));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void deletingAnOwnedTeamDetachesItsProjectsAndRemovesPendingInvitations() throws Exception {
        associate();
        teamService.inviteMember(team.getId(), recipient.getEmail());
        teamService.deleteTeam(team.getId());
        assertTrue(invitations.findAll().isEmpty());
        assertFalse(teams.existsById(team.getId()));
        assertNull(projects.findById(project.getId()).orElseThrow().getTeamId());
        current.set(individual);
        mvc.perform(get("/api/projects/{id}", project.getId())).andExpect(status().isOk());
    }

    private User user(String username) {
        return users.saveAndFlush(new User(username, username + "@example.com", "password", username, "User", User.Role.ROLE_USER));
    }

    private void associate() throws Exception {
        mvc.perform(put("/api/projects/{id}/team/{teamId}", project.getId(), team.getId()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.teamId").value(team.getId()));
    }

    private void accept(String token) throws Exception {
        mvc.perform(post("/api/teams/{id}/invitations/accept", team.getId()).contentType("application/json").content(tokenBody(token)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(team.getId()));
    }

    private String tokenBody(String token) {
        return "{\"token\":\"" + token + "\"}";
    }
}
