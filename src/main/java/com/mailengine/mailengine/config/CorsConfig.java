package com.mailengine.mailengine.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Global CORS (Cross-Origin Resource Sharing) configuration.
 *
 * <p>In development all origins are permitted so the React frontend (typically
 * running on {@code http://localhost:5173}) can call the API at
 * {@code http://localhost:8080} without browser CORS errors.
 *
 * <p><strong>Production note:</strong> Replace {@code allowedOrigins("*")} with
 * your actual frontend domain (e.g. {@code https://app.mailengine.com}) before
 * deploying. Wildcard origins cannot be combined with
 * {@code allowCredentials(true)}.
 */
@Configuration
public class CorsConfig implements WebMvcConfigurer {

    /**
     * Registers CORS rules for every endpoint ({@code /**}).
     *
     * @param registry the Spring MVC CORS registry to configure
     */
    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/**")
                // Allow all origins in development; restrict in production
                .allowedOrigins("*")
                .allowedMethods("GET", "POST", "PUT", "DELETE", "PATCH", "OPTIONS")
                .allowedHeaders("*")
                // Must be false when allowedOrigins contains "*"
                .allowCredentials(false);
    }
}
