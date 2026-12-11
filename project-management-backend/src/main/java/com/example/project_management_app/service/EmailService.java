package com.example.project_management_app.service;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;
import org.springframework.web.util.HtmlUtils;
import javax.crypto.SecretKey;
import jakarta.mail.MessagingException;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Service
public class EmailService {

    @Autowired
    private JavaMailSender mailSender;

    @Autowired
    private TemplateEngine templateEngine;

    @Value("${app.invitation.base-url:http://localhost:3000}")
    private String baseUrl;

    @Value("${app.invitation.secret:your-invitation-secret-key-change-this-in-production}")
    private String invitationSecret;

    @Value("${app.invitation.expiration-hours:72}")
    private int expirationHours;

    @Value("${app.mail.from:}")
    private String fromAddress;

    public void sendInvitationEmail(String toEmail, String role, String invitedBy, String token) throws MessagingException {
        sendInvitationEmail(toEmail, role, invitedBy, baseUrl + "/register?token=" + token, null);
    }

    public void sendTeamInvitationEmail(String toEmail, String teamName, String invitedBy, String token) throws MessagingException {
        sendInvitationEmail(toEmail, "Team member", invitedBy, baseUrl + "/team?invitation=" + token, teamName);
    }

    private void sendInvitationEmail(String toEmail, String role, String invitedBy, String link, String teamName) throws MessagingException {
        MimeMessageHelper helper = createMessage(toEmail, "Invitation to Join Project Management App");

        Map<String, Object> variables = new HashMap<>();
        variables.put("email", toEmail);
        variables.put("role", role);
        variables.put("invitedBy", invitedBy);
        variables.put("invitationLink", link);
        variables.put("teamName", teamName);

        Context context = new Context();
        context.setVariables(variables);

        String htmlContent = templateEngine.process("invitation-email", context);
        helper.setText(htmlContent, true);

        mailSender.send(helper.getMimeMessage());
    }

    private MimeMessageHelper createMessage(String toEmail, String subject) throws MessagingException {
        validateMailConfiguration();
        MimeMessageHelper helper = new MimeMessageHelper(mailSender.createMimeMessage(), true, "UTF-8");
        String senderAddress = fromAddress;
        if (isUnconfigured(senderAddress) && mailSender instanceof JavaMailSenderImpl sender) {
            senderAddress = sender.getUsername();
        }
        if (!isUnconfigured(senderAddress)) {
            helper.setFrom(senderAddress);
        } else if (mailSender instanceof JavaMailSenderImpl) {
            throw new MailPreparationException("Application email sender is not configured");
        }
        helper.setTo(toEmail);
        helper.setSubject(subject);
        return helper;
    }

    public void sendNotificationEmail(String toEmail, String content) throws MessagingException {
        MimeMessageHelper helper = createMessage(toEmail, "ProjectFlow notification");
        helper.setText(content, false);
        mailSender.send(helper.getMimeMessage());
    }

    private void validateMailConfiguration() {
        if (mailSender instanceof JavaMailSenderImpl sender
                && Boolean.parseBoolean(sender.getJavaMailProperties().getProperty("mail.smtp.auth"))
                && (isUnconfigured(sender.getUsername()) || isUnconfigured(sender.getPassword()))) {
            throw new MailAuthenticationException("SMTP credentials are not configured");
        }
    }

    private boolean isUnconfigured(String value) {
        return value == null || value.isBlank() || value.startsWith("${") && value.endsWith("}");
    }

    public String generateInvitationToken(String email) {
        SecretKey key = Keys.hmacShaKeyFor(invitationSecret.getBytes(StandardCharsets.UTF_8));

        return Jwts.builder()
                .setSubject(email)
                .setIssuedAt(new Date())
                .setExpiration(new Date(System.currentTimeMillis() + expirationHours * 3600000L))
                .signWith(key, SignatureAlgorithm.HS256)
                .compact();
    }

    public String generateInvitationToken(String email, Long teamId) {
        SecretKey key = Keys.hmacShaKeyFor(invitationSecret.getBytes(StandardCharsets.UTF_8));
        return Jwts.builder().setSubject(email).claim("teamId", teamId).setId(UUID.randomUUID().toString())
                .setIssuedAt(new Date()).setExpiration(new Date(System.currentTimeMillis() + expirationHours * 3600000L))
                .signWith(key, SignatureAlgorithm.HS256).compact();
    }

    public boolean validateInvitationToken(String token) {
        try {
            SecretKey key = Keys.hmacShaKeyFor(invitationSecret.getBytes(StandardCharsets.UTF_8));
            Jwts.parserBuilder()
                    .setSigningKey(key)
                    .build()
                    .parseClaimsJws(token);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public String getEmailFromToken(String token) {
        try {
            SecretKey key = Keys.hmacShaKeyFor(invitationSecret.getBytes(StandardCharsets.UTF_8));
            return Jwts.parserBuilder()
                    .setSigningKey(key)
                    .build()
                    .parseClaimsJws(token)
                    .getBody()
                    .getSubject();
        } catch (Exception e) {
            throw new RuntimeException("Invalid invitation token");
        }
    }

    public void sendPasswordResetEmail(String toEmail, String resetLink, String firstName) throws MessagingException {
        try {
            MimeMessageHelper helper = createMessage(toEmail, "Reset Your ProjectFlow Password");

            String htmlContent = "<!DOCTYPE html>" +
                    "<html><body>" +
                    "<h2>Hello " + HtmlUtils.htmlEscape(firstName == null ? "" : firstName) + ",</h2>" +
                    "<p>We received a request to reset your password.</p>" +
                    "<p>Click the link below to reset your password:</p>" +
                    "<a href='" + HtmlUtils.htmlEscape(resetLink) + "'>Reset Password</a>" +
                    "<p>This link will expire in 1 hour.</p>" +
                    "<p>If you didn't request this, please ignore this email.</p>" +
                    "</body></html>";

            helper.setText(htmlContent, true);

            mailSender.send(helper.getMimeMessage());
            System.out.println("✅ Email sent successfully to " + toEmail);

        } catch (Exception e) {
            System.err.println("❌ Failed to send email");
            throw e;
        }
    }
}
