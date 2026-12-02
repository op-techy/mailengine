package com.mailengine.mailengine.service;

import com.mailengine.mailengine.entity.enums.UploadStatus;
import com.mailengine.mailengine.repository.FileUploadRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Marks uploads left in 'processing' by a previous run as failed.
 *
 * <p>Imports run in memory on a background thread. If the app stops before one finishes (a
 * restart or redeploy that outlasts the shutdown grace period, a crash, an out-of-memory kill),
 * nothing records the outcome and the upload would show 'processing' forever. At startup no
 * import of this instance can be running yet, so any 'processing' upload was interrupted.
 *
 * <p>Assumes a single application instance. With several instances sharing a database, one
 * starting up would also fail another instance's imports that are still running.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ImportRecovery {

    private final FileUploadRepository fileUploadRepository;

    @EventListener(ApplicationReadyEvent.class)
    public int failInterruptedImports() {
        int interrupted = fileUploadRepository.updateStatus(UploadStatus.processing, UploadStatus.failed);
        if (interrupted > 0) {
            log.warn("Marked {} upload(s) interrupted by the previous shutdown as failed", interrupted);
        }
        return interrupted;
    }
}
