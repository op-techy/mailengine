package com.mailengine.mailengine.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * Dedicated thread pool for recipient imports.
 *
 * <p>Imports used to share Spring Boot's default {@code @Async} pool (8 threads, unbounded
 * queue) with transactional emails, so a few large imports could delay password-reset and
 * invitation emails for minutes, and every waiting upload held its whole file in memory.
 *
 * <p>This pool is separate and bounded: when it is full, new uploads are refused (the controller
 * answers 503) instead of queuing without limit. Each queued task holds its file (max 10 MB), so
 * {@code queue-capacity} also caps the memory used by waiting uploads.
 *
 * <p>{@code defaultCandidate = false} keeps it out of by-type injection and out of Boot's
 * auto-configuration checks, so the default {@code applicationTaskExecutor} still exists and
 * still runs every other {@code @Async} method (emails).
 */
@Configuration
public class ImportExecutorConfig {

    public static final String IMPORT_EXECUTOR = "importExecutor";

    @Bean(name = IMPORT_EXECUTOR, defaultCandidate = false)
    public ThreadPoolTaskExecutor importExecutor(
            @Value("${app.import.threads:4}") int threads,
            @Value("${app.import.queue-capacity:10}") int queueCapacity) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(threads);
        executor.setMaxPoolSize(threads);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix("import-");
        return executor;
    }
}
