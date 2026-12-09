package com.example.project_management_app.security;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Maps upload URLs to files in the application's local uploads directory.
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    /**
     * Serves URLs under {@code /uploads/} from {@code ./uploads/} on the local filesystem.
     *
     * @param registry the registry receiving the upload resource mapping
     */
    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/uploads/**")
                .addResourceLocations("file:./uploads/");
    }
}