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
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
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
}