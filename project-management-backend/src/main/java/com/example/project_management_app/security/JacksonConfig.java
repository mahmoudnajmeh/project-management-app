package com.example.project_management_app.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * Configures the primary JSON mapper to serialize Java date and time values
 * as ISO-formatted strings instead of numeric timestamps.
 */
@Configuration
public class JacksonConfig {

    /**
     * Creates the primary mapper with Java time support and timestamp output disabled.
     *
     * @return the JSON mapper used by the application
     */
    @Bean
    @Primary
    public ObjectMapper objectMapper() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());
        mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        return mapper;
    }
}