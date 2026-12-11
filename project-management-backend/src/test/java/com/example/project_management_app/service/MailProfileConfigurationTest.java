package com.example.project_management_app.service;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import java.util.Properties;
import static org.junit.jupiter.api.Assertions.*;

class MailProfileConfigurationTest {
    @Test
    void productionUsesAuthenticatedTlsAndDevelopmentCapturesOnlyOnLoopback() throws Exception {
        Properties production = load("application.properties");
        assertEquals("true", production.getProperty("spring.mail.properties.mail.smtp.auth"));
        assertEquals("true", production.getProperty("spring.mail.properties.mail.smtp.starttls.required"));
        assertEquals("false", production.getProperty("spring.mail.properties.mail.debug"));
        assertEquals("${MAIL_FROM:${MAIL_USERNAME:}}", production.getProperty("app.mail.from"));
        assertEquals("true", production.getProperty("spring.mail.properties.mail.smtp.ssl.checkserveridentity"));
        Properties development = load("application-dev.properties");
        assertEquals("127.0.0.1", development.getProperty("spring.mail.host"));
        assertEquals("false", development.getProperty("spring.mail.properties.mail.smtp.auth"));
        assertEquals("false", development.getProperty("spring.mail.properties.mail.smtp.starttls.required"));
        assertEquals("", development.getProperty("spring.mail.username"));
        assertEquals("", development.getProperty("spring.mail.password"));
        assertEquals("no-reply@projectflow.test", development.getProperty("app.mail.from"));
    }

    private Properties load(String resource) throws Exception {
        Properties properties = new Properties();
        try (var input = new ClassPathResource(resource).getInputStream()) {
            properties.load(input);
        }
        return properties;
    }
}
