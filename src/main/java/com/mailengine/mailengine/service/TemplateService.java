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

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional
public class TemplateService {

    private final TemplateRepository templateRepository;

    // Stub method added by Ahmad for UploadController
    public String uploadImage(MultipartFile file) {
        log.warn("uploadImage called with file '{}' but not implemented. Returning placeholder URL.",
                file.getOriginalFilename());
        return "https://placeholder.mailengine.com/images/temp.jpg";
    }

    private User getCurrentUser() {
        return (User) SecurityContextHolder.getContext()
                .getAuthentication().getPrincipal();
    }

    @Transactional(readOnly = true)
    public Page<TemplateResponse> getTemplates(Pageable pageable) {
        User currentUser = getCurrentUser();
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
                template.getThumbnailUrl(),
                template.getCreatedBy() != null ? template.getCreatedBy().getName() : null,
                template.getCreatedAt(),
                template.getUpdatedAt()
        );
    }
}