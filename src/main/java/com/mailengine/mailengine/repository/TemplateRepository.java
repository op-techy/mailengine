package com.mailengine.mailengine.repository;

import com.mailengine.mailengine.entity.Template;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TemplateRepository extends JpaRepository<Template, Long> {
    Page<Template> findByCategory(String category, Pageable pageable);
}