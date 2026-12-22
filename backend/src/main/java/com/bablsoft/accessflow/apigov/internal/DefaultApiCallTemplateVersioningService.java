package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiCallTemplateChangeType;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateVersionNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateVersionService;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateVersionView;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiCallTemplateEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiCallTemplateVersionEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiCallTemplateRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiCallTemplateVersionRepository;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserView;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.HashMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Version history of saved API call templates (#978): records a snapshot on every content change and
 * serves the reads, which check access against the current template and never against a snapshot.
 */
@Service
@RequiredArgsConstructor
class DefaultApiCallTemplateVersioningService
        implements ApiCallTemplateVersionService, ApiCallTemplateVersionRecorder {

    private final ApiCallTemplateVersionRepository versionRepository;
    private final ApiCallTemplateRepository templateRepository;
    private final UserQueryService userQueryService;
    private final ApiCallTemplateMapper mapper;

    @Override
    @Transactional(readOnly = true)
    public PageResponse<ApiCallTemplateVersionView> listVersions(UUID templateId, UUID organizationId,
                                                                 UUID callerUserId, PageRequest pageRequest) {
        requireVisibleTemplate(templateId, organizationId, callerUserId);
        // The order is fixed by the query, so only page and size are passed on.
        var page = versionRepository.findByTemplateIdOrderByVersionNumberDesc(templateId,
                org.springframework.data.domain.PageRequest.of(pageRequest.page(), pageRequest.size()));
        var authorIds = page.getContent().stream()
                .map(ApiCallTemplateVersionEntity::getAuthorId).collect(Collectors.toSet());
        var authorNames = new HashMap<UUID, String>();
        userQueryService.findByIds(authorIds).forEach(u -> authorNames.put(u.id(), u.displayName()));
        var content = page.getContent().stream()
                .map(v -> mapper.toView(v, authorNames.get(v.getAuthorId())))
                .toList();
        return new PageResponse<>(content, page.getNumber(), page.getSize(), page.getTotalElements(),
                page.getTotalPages());
    }

    @Override
    @Transactional(readOnly = true)
    public ApiCallTemplateVersionView getVersion(UUID templateId, UUID versionId, UUID organizationId,
                                                 UUID callerUserId) {
        requireVisibleTemplate(templateId, organizationId, callerUserId);
        var version = requireVersion(templateId, versionId);
        return mapper.toView(version, userQueryService.findById(version.getAuthorId())
                .map(UserView::displayName).orElse(null));
    }

    @Override
    public int recordSnapshot(ApiCallTemplateEntity template, UUID authorId,
                              ApiCallTemplateChangeType changeType) {
        var latest = versionRepository.findTopByTemplateIdOrderByVersionNumberDesc(template.getId());
        if (changeType == ApiCallTemplateChangeType.UPDATED && latest.isPresent()
                && mapper.sameContent(latest.get(), template)) {
            return latest.get().getVersionNumber();
        }
        var version = new ApiCallTemplateVersionEntity();
        version.setId(UUID.randomUUID());
        version.setTemplateId(template.getId());
        version.setOrganizationId(template.getOrganizationId());
        version.setVersionNumber(latest.map(v -> v.getVersionNumber() + 1).orElse(1));
        mapper.copyContent(template, version);
        version.setChangeType(changeType);
        version.setAuthorId(authorId);
        version.setCreatedAt(Instant.now());
        versionRepository.save(version);
        return version.getVersionNumber();
    }

    @Override
    public ApiCallTemplateVersionEntity requireVersion(UUID templateId, UUID versionId) {
        return versionRepository.findByTemplateIdAndId(templateId, versionId)
                .orElseThrow(() -> new ApiCallTemplateVersionNotFoundException(templateId, versionId));
    }

    private void requireVisibleTemplate(UUID templateId, UUID organizationId, UUID callerUserId) {
        ApiCallTemplateAccess.requireVisible(templateRepository.findById(templateId), templateId,
                organizationId, callerUserId);
    }
}
