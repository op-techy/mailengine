package com.mailengine.mailengine.controller;

import com.mailengine.mailengine.dto.response.RecipientResponse;
import com.mailengine.mailengine.entity.FileUpload;
import com.mailengine.mailengine.entity.RecipientList;
import com.mailengine.mailengine.entity.enums.UploadStatus;
import com.mailengine.mailengine.exception.BadRequestException;
import com.mailengine.mailengine.exception.ResourceNotFoundException;
import com.mailengine.mailengine.repository.FileUploadRepository;
import com.mailengine.mailengine.repository.RecipientListRepository;
import com.mailengine.mailengine.service.FileUploadService;
import com.mailengine.mailengine.service.RecipientService;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;

@RestController
@RequestMapping("/api/recipient-lists")
@RequiredArgsConstructor
public class RecipientController {

    private final RecipientService recipientService;
    private final FileUploadService fileUploadService;
    private final FileUploadRepository fileUploadRepository;
    private final RecipientListRepository recipientListRepository;

    @GetMapping("/{listId}/recipients")
    public ResponseEntity<Page<RecipientResponse>> getRecipients(
            @PathVariable Long listId,
            @RequestParam(required = false) String search,
            Pageable pageable) {
        return ResponseEntity.ok(recipientService.getRecipients(listId, search, pageable));
    }

    @PostMapping("/{listId}/upload")
    public ResponseEntity<Map<String, Object>> uploadFile(
            @PathVariable Long listId,
            @RequestParam("file") MultipartFile file) {

        if (file.isEmpty()) throw new BadRequestException("File must not be empty");
        if (file.getSize() > 10 * 1024 * 1024) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).build();
        }

        RecipientList list = recipientListRepository.findById(listId)
                .orElseThrow(() -> new ResourceNotFoundException("Recipient list not found"));

        FileUpload upload = new FileUpload();
        upload.setFileName(file.getOriginalFilename());
        upload.setStatus(UploadStatus.processing);
        upload.setRecipientList(list);
        fileUploadRepository.save(upload);

        fileUploadService.processImport(upload.getId(), file, listId);

        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of(
                "uploadId", upload.getId(),
                "message", "Processing..."));
    }

    /**
     * Downloads a template file (CSV or Excel) for recipient uploads.
     *
     * @param format "csv" (default) or "xlsx"
     * @return the template file as a downloadable resource
     */
    @GetMapping("/template")
    public ResponseEntity<Resource> downloadTemplate(@RequestParam(defaultValue = "csv") String format) {
        String filename;
        MediaType mediaType;

        if ("xlsx".equalsIgnoreCase(format)) {
            filename = "recipients-template.xlsx";
            mediaType = MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        } else {
            filename = "recipients-template.csv";
            mediaType = MediaType.parseMediaType("text/csv");
        }

        Resource resource = new ClassPathResource("templates/" + filename);

        if (!resource.exists()) {
            throw new ResourceNotFoundException("Template file not found: " + filename);
        }

        return ResponseEntity.ok()
                .contentType(mediaType)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .body(resource);
    }
}