package com.example.project_management_app.service;

import com.example.project_management_app.controller.AuthController;
import com.example.project_management_app.dto.ForgotPasswordRequest;
import com.example.project_management_app.entity.PasswordResetToken;
import com.example.project_management_app.entity.User;
import com.example.project_management_app.repository.PasswordResetTokenRepository;
import com.example.project_management_app.repository.UserRepository;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith({MockitoExtension.class, OutputCaptureExtension.class})
class PasswordResetLoggingTest {
    @Mock private UserRepository userRepository;
    @Mock private PasswordResetTokenRepository tokenRepository;
    @Mock private EmailService emailService;
    @InjectMocks private AccountServiceImpl accountService;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void resetSecretsAreEmailedButNeverLogged(boolean deliveryFails, CapturedOutput output) throws Exception {
        User user = new User("user", "user@example.com", "password", "First", "Last", User.Role.ROLE_USER);
        when(userRepository.findByEmail(user.getEmail())).thenReturn(Optional.of(user));
        ForgotPasswordRequest request = new ForgotPasswordRequest();
        request.setEmail(user.getEmail());
        AtomicReference<String> deliveredLink = new AtomicReference<>();
        doAnswer(invocation -> {
            deliveredLink.set(invocation.getArgument(1));
            if (deliveryFails) throw new IllegalStateException("Delivery failed for " + deliveredLink.get());
            return null;
        }).when(emailService).sendPasswordResetEmail(eq(user.getEmail()), anyString(), eq(user.getFirstName()));

        if (deliveryFails) {
            assertThrows(IllegalStateException.class, () -> accountService.sendPasswordResetEmail(request));
        } else {
            accountService.sendPasswordResetEmail(request);
        }

        ArgumentCaptor<PasswordResetToken> saved = ArgumentCaptor.forClass(PasswordResetToken.class);
        verify(tokenRepository).save(saved.capture());
        String token = saved.getValue().getToken();
        assertTrue(deliveredLink.get().endsWith("?token=" + token));
        assertFalse(output.getAll().contains(token));
        assertFalse(output.getAll().contains(deliveredLink.get()));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void resetControllerDoesNotLogSecretsFromExceptions(boolean checkedException, CapturedOutput output) throws Exception {
        String secretLink = "http://localhost:3000/reset-password?token=private-reset-token";
        AccountService failingService = mock(AccountService.class);
        Exception failure = checkedException ? new Exception(secretLink) : new IllegalStateException(secretLink);
        doThrow(failure).when(failingService).sendPasswordResetEmail(any());
        AuthController controller = new AuthController();
        ReflectionTestUtils.setField(controller, "accountService", failingService);
        ForgotPasswordRequest request = new ForgotPasswordRequest();
        request.setEmail("user@example.com");
        assertEquals(checkedException ? 500 : 200, controller.forgotPassword(request).getStatusCode().value());
        assertFalse(output.getAll().contains("private-reset-token"));
    }

    @Test
    void mailDeliveryErrorsDoNotLogResetLinks(CapturedOutput output) {
        String secretLink = "http://localhost:3000/reset-password?token=private-reset-token";
        JavaMailSender sender = mock(JavaMailSender.class);
        when(sender.createMimeMessage()).thenReturn(new MimeMessage((Session) null));
        doThrow(new IllegalStateException(secretLink)).when(sender).send(any(MimeMessage.class));
        EmailService service = new EmailService();
        ReflectionTestUtils.setField(service, "mailSender", sender);
        assertThrows(IllegalStateException.class,
                () -> service.sendPasswordResetEmail("user@example.com", secretLink, "First"));
        assertFalse(output.getAll().contains("private-reset-token"));
    }
}
