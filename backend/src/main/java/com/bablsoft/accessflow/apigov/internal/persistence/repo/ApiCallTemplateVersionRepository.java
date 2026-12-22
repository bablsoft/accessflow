package com.bablsoft.accessflow.apigov.internal.persistence.repo;

import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiCallTemplateVersionEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface ApiCallTemplateVersionRepository
        extends JpaRepository<ApiCallTemplateVersionEntity, UUID> {

    Page<ApiCallTemplateVersionEntity> findByTemplateIdOrderByVersionNumberDesc(UUID templateId,
                                                                                Pageable pageable);

    Optional<ApiCallTemplateVersionEntity> findByTemplateIdAndId(UUID templateId, UUID id);

    Optional<ApiCallTemplateVersionEntity> findTopByTemplateIdOrderByVersionNumberDesc(UUID templateId);
}
