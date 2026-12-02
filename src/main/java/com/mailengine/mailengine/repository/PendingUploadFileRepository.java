package com.mailengine.mailengine.repository;

import com.mailengine.mailengine.entity.PendingUploadFile;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

public interface PendingUploadFileRepository extends JpaRepository<PendingUploadFile, Long> {

    /** Files nobody mapped within a day (the comparison runs in the database, in its own clock). */
    @Transactional
    @Modifying
    @Query(value = "DELETE FROM pending_upload_files WHERE created_at < NOW() - INTERVAL '1 day'", nativeQuery = true)
    int deleteOlderThanOneDay();
}
