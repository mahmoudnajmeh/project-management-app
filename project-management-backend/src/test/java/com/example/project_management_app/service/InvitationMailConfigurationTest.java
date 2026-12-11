package com.example.project_management_app.service;

import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.util.ReflectionTestUtils;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class InvitationMailConfigurationTest {
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "${MAIL_USERNAME}"})
    void missingOrUnresolvedUsernameIsRejectedBeforeSmtp(String username) {
        JavaMailSenderImpl sender = spy(new JavaMailSenderImpl());
        sender.getJavaMailProperties().setProperty("mail.smtp.auth", "true");
        sender.setUsername(username);
        sender.setPassword("test-app-password");
        EmailService service = service(sender);
        assertThrows(MailAuthenticationException.class,
                () -> service.sendTeamInvitationEmail("registered@example.com", "Team", "Owner", "test-token"));
        verify(sender, never()).send(any(MimeMessage.class));
        assertThrows(MailAuthenticationException.class,
                () -> service.sendPasswordResetEmail("registered@example.com", "https://example.test/reset?token=private", "User"));
        assertThrows(MailAuthenticationException.class,
                () -> service.sendNotificationEmail("registered@example.com", "Task updated"));
        verify(sender, never()).send(any(MimeMessage.class));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "${MAIL_PASSWORD}"})
    void missingOrUnresolvedPasswordIsRejectedBeforeSmtp(String password) {
        JavaMailSenderImpl sender = spy(new JavaMailSenderImpl());
        sender.getJavaMailProperties().setProperty("mail.smtp.auth", "true");
        sender.setUsername("sender@example.com");
        sender.setPassword(password);
        EmailService service = service(sender);
        assertThrows(MailAuthenticationException.class,
                () -> service.sendTeamInvitationEmail("registered@example.com", "Team", "Owner", "test-token"));
        verify(sender, never()).send(any(MimeMessage.class));
        assertThrows(MailAuthenticationException.class,
                () -> service.sendPasswordResetEmail("registered@example.com", "https://example.test/reset?token=private", "User"));
        assertThrows(MailAuthenticationException.class,
                () -> service.sendNotificationEmail("registered@example.com", "Task updated"));
        verify(sender, never()).send(any(MimeMessage.class));
    }

    @Test
    void configuredSenderIsUsedForTheInvitationFromAddress() throws Exception {
        JavaMailSenderImpl sender = spy(new JavaMailSenderImpl());
        sender.getJavaMailProperties().setProperty("mail.smtp.auth", "true");
        sender.setUsername("sender@example.com");
        sender.setPassword("test-app-password");
        doNothing().when(sender).send(any(MimeMessage.class));
        EmailService service = service(sender);
        TemplateEngine engine = mock(TemplateEngine.class);
        when(engine.process(eq("invitation-email"), any(Context.class))).thenReturn("<p>Team invitation</p>");
        ReflectionTestUtils.setField(service, "templateEngine", engine);
        service.sendTeamInvitationEmail("registered@example.com", "Team", "Owner", "test-token");
        var message = org.mockito.ArgumentCaptor.forClass(MimeMessage.class);
        verify(sender).send(message.capture());
        assertEquals("sender@example.com", message.getValue().getFrom()[0].toString());
        assertEquals("registered@example.com", message.getValue().getAllRecipients()[0].toString());
        assertEquals("true", sender.getJavaMailProperties().getProperty("mail.smtp.auth"));
    }

    private EmailService service(JavaMailSenderImpl sender) {
        EmailService service = new EmailService();
        ReflectionTestUtils.setField(service, "mailSender", sender);
        return service;
    }
}
