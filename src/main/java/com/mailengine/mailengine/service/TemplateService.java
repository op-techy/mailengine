package com.mailengine.mailengine.service;

import com.mailengine.mailengine.dto.request.CreateTemplateRequest;
import com.mailengine.mailengine.dto.response.TemplateResponse;
import com.mailengine.mailengine.entity.Template;
import com.mailengine.mailengine.entity.User;
import com.mailengine.mailengine.repository.TemplateRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional
public class TemplateService {

    private final TemplateRepository templateRepository;
    private final S3Service s3Service;   // <-- ADDED: Real S3 service

    /**
     * Uploads an image to S3 and returns the public URL.
     * Used by the Unlayer drag-and-drop editor via UploadController.
     */
    public String uploadImage(MultipartFile file) {
        log.info("Uploading image to S3: {}", file.getOriginalFilename());
        return s3Service.uploadFile(file, "templates/images");
    }

    private User getCurrentUser() {
        return (User) SecurityContextHolder.getContext()
                .getAuthentication().getPrincipal();
    }

    @Transactional(readOnly = true)
    public Page<TemplateResponse> getTemplates(String category, Pageable pageable) {
        User currentUser = getCurrentUser();
        if (category != null && !category.isBlank()) {
            return templateRepository.findByAccountIdAndCategory(currentUser.getAccount().getId(), category, pageable)
                    .map(this::toResponse);
        }
        return templateRepository.findByAccountId(currentUser.getAccount().getId(), pageable)
                .map(this::toResponse);
    }

    @Transactional(readOnly = true)
    public TemplateResponse getTemplateById(Long id) {
        return toResponse(findOrThrow(id));
    }

    public TemplateResponse createTemplate(CreateTemplateRequest request) {
        User currentUser = getCurrentUser();
        Template template = new Template();
        template.setName(request.getName());
        template.setCategory(request.getCategory());
        template.setHtmlContent(request.getHtmlContent());
        template.setAccount(currentUser.getAccount());
        template.setCreatedBy(currentUser);
        return toResponse(templateRepository.save(template));
    }

    public TemplateResponse updateTemplate(Long id, CreateTemplateRequest request) {
        Template template = findOrThrow(id);
        template.setName(request.getName());
        template.setCategory(request.getCategory());
        template.setHtmlContent(request.getHtmlContent());
        return toResponse(templateRepository.save(template));
    }

    public TemplateResponse duplicateTemplate(Long id) {
        Template original = findOrThrow(id);
        Template copy = new Template();
        copy.setName(original.getName() + " (Copy)");
        copy.setCategory(original.getCategory());
        copy.setHtmlContent(original.getHtmlContent());
        copy.setAccount(original.getAccount());
        copy.setCreatedBy(getCurrentUser());
        return toResponse(templateRepository.save(copy));
    }

    public String parseUploadedHtml(MultipartFile file) {
        try {
            return new String(file.getBytes());
        } catch (Exception e) {
            throw new RuntimeException("Failed to parse HTML file", e);
        }
    }

    public void deleteTemplate(Long id) {
        templateRepository.delete(findOrThrow(id));
    }

    private Template findOrThrow(Long id) {
        return templateRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Template not found"));
    }

    private TemplateResponse toResponse(Template template) {
        return new TemplateResponse(
                template.getId(),
                template.getName(),
                template.getCategory(),
                template.getHtmlContent(),
                Map.of(), // placeholder for variables map
                template.getThumbnailUrl(),
                template.getCreatedBy() != null ? template.getCreatedBy().getName() : null,
                template.getCreatedAt(),
                template.getUpdatedAt()
        );
    }
}