package com.mailengine.mailengine.service;

import com.mailengine.mailengine.dto.request.CreateTemplateRequest;
import com.mailengine.mailengine.dto.response.TemplateResponse;
import com.mailengine.mailengine.entity.Template;
import com.mailengine.mailengine.entity.User;
import com.mailengine.mailengine.exception.BadRequestException;
import com.mailengine.mailengine.exception.ConflictException;
import com.mailengine.mailengine.exception.ResourceNotFoundException;
import com.mailengine.mailengine.repository.CampaignRepository;
import com.mailengine.mailengine.repository.TemplateRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import com.mailengine.mailengine.security.SecurityUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import com.mailengine.mailengine.util.ImageTypes;

import java.io.IOException;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional
public class TemplateService {

    private final TemplateRepository templateRepository;
    private final CampaignRepository campaignRepository;
    private final S3Service s3Service;

    /**
     * Stores a template image in the public bucket. Only PNG, JPEG, GIF and WebP are accepted, recognised from the
     * file's content; the stored name and content type come from that, never from what the client sent. Storage
     * is checked first: "not configured" (503) is the more useful answer than "not an image" (400).
     */
    public String uploadImage(MultipartFile file) {
        s3Service.requireConfigured();
        byte[] data;
        try {
            data = file.getBytes();
        } catch (IOException e) {
            throw new BadRequestException("The file could not be read");
        }
        ImageTypes.ImageType type = ImageTypes.detect(data)
                .orElseThrow(() -> new BadRequestException("Only PNG, JPEG, GIF or WebP images can be uploaded"));
        log.info("Uploading {} image to S3 ({} bytes)", type, data.length);
        return s3Service.uploadBytes(data, type.contentType(), type.extension(), "templates/images");
    }

    @Transactional(readOnly = true)
    public Page<TemplateResponse> getTemplates(String category, Pageable pageable) {
        if (category != null && !category.isBlank()) {
            return templateRepository.findByCategory(category, pageable).map(this::toResponse);
        }
        return templateRepository.findAll(pageable).map(this::toResponse);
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
        copy.setCreatedBy(getCurrentUser());
        return toResponse(templateRepository.save(copy));
    }

    /**
     * The text of an uploaded .html or .htm file. A file containing NUL bytes is refused: those never occur in an
     * HTML text file, so it is a binary file with an .html name.
     */
    public String parseUploadedHtml(MultipartFile file) {
        String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase(Locale.ROOT);
        if (!name.endsWith(".html") && !name.endsWith(".htm")) {
            throw new BadRequestException("Only .html or .htm files can be uploaded as templates");
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (java.io.IOException e) {
            throw new BadRequestException("Could not read the uploaded file");
        }
        for (byte b : bytes) {
            if (b == 0) throw new BadRequestException("The uploaded file is not a text HTML file");
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    public void deleteTemplate(Long id) {
        Template template = findOrThrow(id);
        long campaigns = campaignRepository.countByTemplateId(id);
        if (campaigns > 0) {
            throw new ConflictException(String.format(
                    "This template is used by %d campaign%s. Delete those campaigns or give them another template first.",
                    campaigns, campaigns == 1 ? "" : "s"));
        }
        templateRepository.delete(template);
    }

    private Template findOrThrow(Long id) {
        return templateRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Template not found"));
    }

    private User getCurrentUser() {
        return SecurityUtils.currentUser();
    }

    private TemplateResponse toResponse(Template template) {
        return new TemplateResponse(
                template.getId(), template.getName(), template.getCategory(),
                template.getHtmlContent(), Map.of(), template.getThumbnailUrl(),
                template.getCreatedBy() != null ? template.getCreatedBy().getName() : null,
                template.getCreatedAt(), template.getUpdatedAt());
    }
}