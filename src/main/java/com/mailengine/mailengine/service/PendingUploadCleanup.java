package com.mailengine.mailengine.service;

import com.mailengine.mailengine.repository.PendingUploadFileRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Deletes files kept for column mapping that nobody mapped within a day (each can be up to 10 MB). */
@Slf4j
@Component
@RequiredArgsConstructor
public class PendingUploadCleanup {

    private final PendingUploadFileRepository pendingUploadFileRepository;

    @Scheduled(initialDelayString = "PT5M", fixedDelayString = "PT1H")
    public void deleteAbandonedFiles() {
        int deleted = pendingUploadFileRepository.deleteOlderThanOneDay();
        if (deleted > 0) {
            log.info("Deleted {} upload file(s) whose columns were never mapped", deleted);
        }
    }
}
