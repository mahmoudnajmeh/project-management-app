package com.example.project_management_app.service;

import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:invitation_smtp_flow;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.kafka.listener.auto-startup=false",
        "spring.mail.username=project.flow.norepaly@gmail.com",
        "spring.mail.password=local-only-smtp-password",
        "spring.mail.properties.mail.smtp.auth=true",
        "spring.mail.properties.mail.smtp.starttls.enable=false",
        "spring.mail.properties.mail.smtp.starttls.required=false",
        "app.mail.from=",
        "app.invitation.base-url=https://projectflow.example.test"
})
@ActiveProfiles("test")
class InvitationSmtpFlowIntegrationTest {
    private static final GreenMail smtp = new GreenMail(new ServerSetup(0, "127.0.0.1", ServerSetup.PROTOCOL_SMTP));

    @Autowired private TestRestTemplate http;
    @Autowired private NotificationService notificationService;
    @Autowired private com.example.project_management_app.repository.UserRepository users;
    @Autowired private com.example.project_management_app.repository.NotificationRepository notifications;
    @Autowired private org.springframework.transaction.PlatformTransactionManager transactionManager;
    @Autowired private org.springframework.mail.javamail.JavaMailSenderImpl mailSender;

    @DynamicPropertySource
    static void configureLocalSmtp(DynamicPropertyRegistry properties) {
        smtp.start();
        smtp.setUser("project.flow.norepaly@gmail.com", "local-only-smtp-password");
        smtp.setUser("habibiva74@gmail.com", "local-mailbox-test-password");
        properties.add("spring.mail.host", () -> "127.0.0.1");
        properties.add("spring.mail.port", () -> smtp.getSmtp().getPort());
    }

    @BeforeEach
    void clearCapturedMessages() throws Exception {
        smtp.purgeEmailFromAllMailboxes();
        http.getRestTemplate().setRequestFactory(new org.springframework.http.client.JdkClientHttpRequestFactory());
    }

    @AfterAll
    static void stopLocalSmtp() {
        smtp.stop();
    }

    @Test
    void authenticatedInvitationIsDeliveredToLocalSmtpAndAcceptedWithoutGrantingOwnerPrivileges() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String password = "LocalOnlyTestPass1!";
        String ownerName = "smtp-owner-" + suffix;
        String recipientName = "smtp-recipient-" + suffix;
        long ownerId = register(ownerName, ownerName + "@example.test", password);
        register(recipientName, "habibiva74@gmail.com", password);
        String ownerToken = login(ownerName, password);
        String recipientToken = login(recipientName, password);

        var createdTeam = request(HttpMethod.POST, "/api/teams", ownerToken, Map.of("name", "SMTP flow team", "description", "Local SMTP verification"));
        assertEquals(HttpStatus.OK, createdTeam.getStatusCode());
        long teamId = createdTeam.getBody().path("id").asLong();
        var createdProject = request(HttpMethod.POST, "/api/projects", ownerToken,
                Map.of("name", "SMTP flow project", "description", "Local SMTP verification", "teamId", teamId));
        assertEquals(HttpStatus.OK, createdProject.getStatusCode());
        long projectId = createdProject.getBody().path("id").asLong();
        String invitations = "/api/teams/" + teamId + "/invitations";

        assertEquals(HttpStatus.UNAUTHORIZED, request(HttpMethod.POST, invitations, null, Map.of("email", "habibiva74@gmail.com")).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, request(HttpMethod.POST, invitations, recipientToken, Map.of("email", "habibiva74@gmail.com")).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, request(HttpMethod.POST, invitations, ownerToken, Map.of("email", "unknown@example.test")).getStatusCode());
        assertEquals(0, smtp.getReceivedMessages().length);

        var invited = request(HttpMethod.POST, invitations, ownerToken, Map.of("email", "habibiva74@gmail.com", "role", "ROLE_ADMIN"));
        assertEquals(HttpStatus.OK, invited.getStatusCode());
        assertEquals("habibiva74@gmail.com", invited.getBody().path("email").asText());
        assertFalse(invited.getBody().has("tokenHash"));
        assertTrue(smtp.waitForIncomingEmail(5000, 1));
        var delivered = smtp.getReceivedMessages()[0];
        assertEquals("habibiva74@gmail.com", delivered.getAllRecipients()[0].toString());
        assertEquals("project.flow.norepaly@gmail.com", delivered.getFrom()[0].toString());
        assertEquals("Invitation to Join Project Management App", delivered.getSubject());
        String html = findHtml(delivered);
        assertTrue(html.contains("SMTP flow team"));
        var tokenMatch = Pattern.compile("invitation=([A-Za-z0-9._-]+)").matcher(html);
        assertTrue(tokenMatch.find());
        String invitationToken = tokenMatch.group(1);

        assertEquals(HttpStatus.CONFLICT, request(HttpMethod.POST, invitations, ownerToken, Map.of("email", "habibiva74@gmail.com")).getStatusCode());
        assertEquals(1, smtp.getReceivedMessages().length);
        var pending = request(HttpMethod.GET, "/api/teams/invitations", recipientToken, null);
        assertEquals(HttpStatus.OK, pending.getStatusCode());
        assertEquals(1, pending.getBody().size());
        assertEquals(HttpStatus.FORBIDDEN, request(HttpMethod.POST, invitations + "/accept", ownerToken, Map.of("token", invitationToken)).getStatusCode());
        assertEquals(HttpStatus.OK, request(HttpMethod.POST, invitations + "/accept", recipientToken, Map.of("token", invitationToken)).getStatusCode());
        assertEquals(HttpStatus.CONFLICT, request(HttpMethod.POST, invitations + "/accept", recipientToken, Map.of("token", invitationToken)).getStatusCode());
        assertEquals(0, request(HttpMethod.GET, "/api/teams/invitations", recipientToken, null).getBody().size());

        var project = request(HttpMethod.GET, "/api/projects/" + projectId, recipientToken, null);
        assertEquals(HttpStatus.OK, project.getStatusCode());
        assertEquals(ownerId, project.getBody().path("createdBy").path("id").asLong());
        recipientToken = login(recipientName, password);
        for (int refresh = 0; refresh < 2; refresh++) {
            var listed = request(HttpMethod.GET, "/api/projects/my-projects", recipientToken, null);
            assertEquals(HttpStatus.OK, listed.getStatusCode());
            assertEquals(1, listed.getBody().size());
            assertEquals(projectId, listed.getBody().get(0).path("id").asLong());
            var searched = request(HttpMethod.GET, "/api/projects/search?name=SMTP", recipientToken, null);
            assertEquals(HttpStatus.OK, searched.getStatusCode());
            assertEquals(projectId, searched.getBody().get(0).path("id").asLong());
        }
        assertEquals("ROLE_USER", request(HttpMethod.GET, "/api/users/me", recipientToken, null).getBody().path("role").asText());
        assertEquals(HttpStatus.FORBIDDEN, request(HttpMethod.DELETE, "/api/projects/" + projectId + "/team", recipientToken, null).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, request(HttpMethod.POST, "/api/tasks", recipientToken,
                Map.of("title", "Unauthorized assignment", "projectId", projectId, "assignedUserId", ownerId)).getStatusCode());
        assertEquals(1, smtp.getReceivedMessages().length);
    }

    @Test
    void passwordResetIsDeliveredFromOfficialSenderAndTokenWorksOnlyOnce() throws Exception {
        String username = "reset-" + UUID.randomUUID();
        String email = username + "@example.test";
        register(username, email, "OriginalPass1!");
        var known = request(HttpMethod.POST, "/api/auth/forgot-password", null, Map.of("email", email));
        var unknown = request(HttpMethod.POST, "/api/auth/forgot-password", null, Map.of("email", "unknown@example.test"));
        assertEquals(HttpStatus.OK, known.getStatusCode());
        assertEquals(known.getBody(), unknown.getBody());
        assertTrue(smtp.waitForIncomingEmail(5000, 1));
        assertEquals(1, smtp.getReceivedMessages().length);
        var delivered = smtp.getReceivedMessages()[0];
        assertEquals("project.flow.norepaly@gmail.com", delivered.getFrom()[0].toString());
        assertEquals(email, delivered.getAllRecipients()[0].toString());
        assertEquals("Reset Your ProjectFlow Password", delivered.getSubject());
        String html = findHtml(delivered);
        assertTrue(html.contains("https://projectflow.example.test/reset-password?token="));
        var tokenMatch = Pattern.compile("token=([A-Za-z0-9-]+)").matcher(html);
        assertTrue(tokenMatch.find());
        var body = Map.of("token", tokenMatch.group(1), "newPassword", "ChangedPass2!", "confirmPassword", "ChangedPass2!");
        assertEquals(HttpStatus.OK, request(HttpMethod.POST, "/api/auth/reset-password", null, body).getStatusCode());
        assertFalse(login(username, "ChangedPass2!").isBlank());
        assertFalse(request(HttpMethod.POST, "/api/auth/reset-password", null, body).getStatusCode().is2xxSuccessful());
        assertFalse(request(HttpMethod.POST, "/api/auth/login", null,
                Map.of("username", username, "password", "OriginalPass1!")).getStatusCode().is2xxSuccessful());
    }

    @Test
    void notificationsAreEmailedOnlyAfterCommitAndRemainAvailableInApplication() throws Exception {
        String username = "notify-" + UUID.randomUUID();
        String email = username + "@example.test";
        long recipientId = register(username, email, "NotifyPass1!");
        var recipient = users.findById(recipientId).orElseThrow();
        var transaction = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        transaction.executeWithoutResult(status -> {
            notificationService.createNotification(recipient, "Committed notification", "TASK_CREATED", 1L, "TASK", 2L, "Owner");
            assertEquals(0, smtp.getReceivedMessages().length);
        });
        assertTrue(smtp.waitForIncomingEmail(5000, 1));
        var delivered = smtp.getReceivedMessages()[0];
        assertEquals("project.flow.norepaly@gmail.com", delivered.getFrom()[0].toString());
        assertEquals(email, delivered.getAllRecipients()[0].toString());
        assertEquals("ProjectFlow notification", delivered.getSubject());
        assertTrue(findText(delivered).contains("Committed notification"));
        assertEquals(1, notifications.countByUserAndReadFalse(recipient));
        transaction.executeWithoutResult(status -> {
            notificationService.createNotification(recipient, "Rolled back notification", "TASK_UPDATED", 1L, "TASK", 2L, "Owner");
            status.setRollbackOnly();
        });
        assertEquals(1, smtp.getReceivedMessages().length);
        assertEquals(1, notifications.countByUserAndReadFalse(recipient));
    }

    @Test
    void smtpFailureDoesNotRollBackApplicationNotifications() {
        String username = "smtp-failure-" + UUID.randomUUID();
        long recipientId = register(username, username + "@example.test", "NotifyPass1!");
        var recipient = users.findById(recipientId).orElseThrow();
        String originalPassword = mailSender.getPassword();
        try {
            mailSender.setPassword("incorrect-local-only-password");
            assertDoesNotThrow(() -> notificationService.createNotification(recipient, "Persistent notification",
                    "TASK_CREATED", 1L, "TASK", 2L, "Owner"));
            assertEquals(1, notifications.countByUserAndReadFalse(recipient));
            assertEquals(0, smtp.getReceivedMessages().length);
        } finally {
            mailSender.setPassword(originalPassword);
        }
    }

    private String findText(Part part) throws Exception {
        if (part.isMimeType("text/plain")) return (String) part.getContent();
        if (part.getContent() instanceof Multipart multipart) {
            for (int index = 0; index < multipart.getCount(); index++) {
                String text = findText(multipart.getBodyPart(index));
                if (!text.isEmpty()) return text;
            }
        }
        return "";
    }

    private long register(String username, String email, String password) {
        var response = request(HttpMethod.POST, "/api/auth/register", null,
                Map.of("username", username, "email", email, "password", password, "firstName", "SMTP", "lastName", "Test"));
        assertEquals(HttpStatus.OK, response.getStatusCode());
        return response.getBody().path("id").asLong();
    }

    private String login(String username, String password) {
        var response = request(HttpMethod.POST, "/api/auth/login", null, Map.of("username", username, "password", password));
        assertEquals(HttpStatus.OK, response.getStatusCode());
        String token = response.getBody().path("token").asText();
        assertFalse(token.isBlank());
        return token;
    }

    private ResponseEntity<JsonNode> request(HttpMethod method, String path, String token, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) headers.setBearerAuth(token);
        return http.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private String findHtml(Part part) throws Exception {
        if (part.isMimeType("text/html")) return (String) part.getContent();
        if (part.getContent() instanceof Multipart multipart) {
            for (int index = 0; index < multipart.getCount(); index++) {
                String html = findHtml(multipart.getBodyPart(index));
                if (!html.isEmpty()) return html;
            }
        }
        return "";
    }
}
