package com.mailengine.mailengine.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** The file of an upload waiting for its columns to be mapped (see FileUploadService#applyMapping). */
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "pending_upload_files")
public class PendingUploadFile {

    @Id
    @Column(name = "upload_id")
    private Long uploadId;

    @Column(name = "file_name")
    private String fileName;

    @Column(name = "content", nullable = false)
    private byte[] content;

    public PendingUploadFile(Long uploadId, String fileName, byte[] content) {
        this.uploadId = uploadId;
        this.fileName = fileName;
        this.content = content;
    }
}
