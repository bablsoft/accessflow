package com.bablsoft.accessflow.apigov.internal.persistence.repo;

import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiCallTemplateVersionEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ApiCallTemplateVersionRepository
        extends JpaRepository<ApiCallTemplateVersionEntity, UUID> {

    Page<ApiCallTemplateVersionEntity> findByTemplateIdOrderByVersionNumberDesc(UUID templateId,
                                                                                Pageable pageable);

    Optional<ApiCallTemplateVersionEntity> findByTemplateIdAndId(UUID templateId, UUID id);

    Optional<ApiCallTemplateVersionEntity> findTopByTemplateIdOrderByVersionNumberDesc(UUID templateId);

    /** Latest version number of each given template; one query for a page of templates. */
    @Query("select v.templateId as templateId, max(v.versionNumber) as versionNumber "
            + "from ApiCallTemplateVersionEntity v where v.templateId in :templateIds "
            + "group by v.templateId")
    List<LatestVersion> findLatestVersionNumbers(@Param("templateIds") Collection<UUID> templateIds);

    interface LatestVersion {
        UUID getTemplateId();

        int getVersionNumber();
    }
}
