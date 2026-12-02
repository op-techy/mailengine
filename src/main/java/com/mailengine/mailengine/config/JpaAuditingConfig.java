package com.mailengine.mailengine.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;

/**
 * Switches on Spring Data auditing, so {@code @CreatedDate} / {@code @LastModifiedDate} fields are filled.
 * Without it every created_at/updated_at written through JPA was NULL. Kept in its own class (not on the
 * application class) so web-slice tests, which have no JPA, don't try to load it.
 */
@Configuration
@EnableJpaAuditing
public class JpaAuditingConfig {
}
