package com.mailengine.mailengine.repository;

import com.mailengine.mailengine.entity.FileUpload;
import com.mailengine.mailengine.entity.enums.UploadStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

public interface FileUploadRepository extends JpaRepository<FileUpload, Long> {
    List<FileUpload> findByRecipientListId(Long recipientListId);

    /** Moves every upload in status {@code from} to status {@code to}; returns how many changed. */
    @Transactional
    @Modifying
    @Query("update FileUpload u set u.status = :to where u.status = :from")
    int updateStatus(@Param("from") UploadStatus from, @Param("to") UploadStatus to);
}
