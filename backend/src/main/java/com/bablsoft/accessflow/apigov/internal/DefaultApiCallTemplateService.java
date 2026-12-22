package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateChangeType;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateFilter;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateNameAlreadyExistsException;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateService;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateView;
import com.bablsoft.accessflow.apigov.api.ApiConnectorNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaService;
import com.bablsoft.accessflow.apigov.internal.config.ApigovRequestProperties;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiCallTemplateEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiCallTemplateRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiCallTemplateVersionRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserView;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/** Saved API call templates (#978): visibility, owner-only changes and write-time validation. */
@Service
@RequiredArgsConstructor
class DefaultApiCallTemplateService implements ApiCallTemplateService {

    private static final String NAME_UNIQUE_INDEX = "uq_api_call_templates_org_owner_name_ci";
    private static final Sort NEWEST_FIRST = Sort.by(Sort.Order.desc("updatedAt"), Sort.Order.asc("id"));

    private final ApiCallTemplateRepository templateRepository;
    private final ApiCallTemplateVersionRepository versionRepository;
    private final ApiCallTemplateVersionRecorder versionRecorder;
    private final ApiConnectorRepository connectorRepository;
    private final ApiSchemaService schemaService;
    private final UserQueryService userQueryService;
    private final ApigovRequestProperties requestProperties;
    private final ApiCallTemplateMapper mapper;

    @Override
    @Transactional(readOnly = true)
    public PageResponse<ApiCallTemplateView> list(UUID organizationId, UUID callerUserId,
                                                  ApiCallTemplateFilter filter, PageRequest pageRequest) {
        // The caller's own sort is dropped: an unknown property would fail inside Spring Data.
        var page = templateRepository.findAll(
                ApiCallTemplateSpecifications.forList(organizationId, callerUserId, filter),
                org.springframework.data.domain.PageRequest.of(pageRequest.page(), pageRequest.size(),
                        NEWEST_FIRST));
        var templates = page.getContent();
        var ownerNames = new HashMap<UUID, String>();
        var versionNumbers = new HashMap<UUID, Integer>();
        if (!templates.isEmpty()) {
            userQueryService.findByIds(templates.stream()
                            .map(ApiCallTemplateEntity::getOwnerId).collect(Collectors.toSet()))
                    .forEach(u -> ownerNames.put(u.id(), u.displayName()));
            versionRepository.findLatestVersionNumbers(
                            templates.stream().map(ApiCallTemplateEntity::getId).toList())
                    .forEach(v -> versionNumbers.put(v.getTemplateId(), v.getVersionNumber()));
        }
        var content = templates.stream()
                .map(t -> mapper.toView(t, ownerNames.get(t.getOwnerId()),
                        versionNumbers.getOrDefault(t.getId(), 0)))
                .toList();
        return new PageResponse<>(content, page.getNumber(), page.getSize(), page.getTotalElements(),
                page.getTotalPages());
    }

    @Override
    @Transactional(readOnly = true)
    public ApiCallTemplateView get(UUID id, UUID organizationId, UUID callerUserId) {
        var template = ApiCallTemplateAccess.requireVisible(templateRepository.findById(id), id,
                organizationId, callerUserId);
        return toView(template, latestVersionNumber(id));
    }

    @Override
    @Transactional
    public ApiCallTemplateView create(CreateApiCallTemplateCommand command) {
        var now = Instant.now();
        var template = new ApiCallTemplateEntity();
        template.setId(UUID.randomUUID());
        template.setOrganizationId(command.organizationId());
        template.setOwnerId(command.ownerId());
        template.setCreatedAt(now);
        // One set of rules for both writes: a create is a replace of an empty template.
        apply(template, new UpdateApiCallTemplateCommand(command.connectorId(), command.name(),
                command.description(), command.tags(), command.visibility(), command.operationId(),
                command.verb(), command.requestPath(), command.requestHeaders(), command.queryParams(),
                command.bodyType(), command.requestContentType(), command.requestBody(),
                command.formFields(), command.binaryFilename()));
        return save(template, now, command.ownerId(), ApiCallTemplateChangeType.CREATED);
    }

    @Override
    @Transactional
    public ApiCallTemplateView update(UUID id, UUID organizationId, UUID callerUserId,
                                      UpdateApiCallTemplateCommand command) {
        var template = requireOwnedForUpdate(id, organizationId, callerUserId);
        apply(template, command);
        return save(template, Instant.now(), callerUserId, ApiCallTemplateChangeType.UPDATED);
    }

    @Override
    @Transactional
    public ApiCallTemplateView delete(UUID id, UUID organizationId, UUID callerUserId) {
        var template = requireOwnedForUpdate(id, organizationId, callerUserId);
        var view = toView(template, latestVersionNumber(id));
        templateRepository.delete(template);
        return view;
    }

    @Override
    @Transactional
    public ApiCallTemplateView restoreVersion(UUID templateId, UUID versionId, UUID organizationId,
                                              UUID callerUserId) {
        var template = requireOwnedForUpdate(templateId, organizationId, callerUserId);
        var version = versionRecorder.requireVersion(templateId, versionId);
        requireNameFree(template, version.getName());
        // Snapshots have no foreign key, so the pinned connector may have been deleted since.
        boolean connectorExists = version.getConnectorId() != null && connectorRepository
                .findByIdAndOrganizationId(version.getConnectorId(), organizationId).isPresent();
        mapper.copyContent(version, template);
        if (!connectorExists) {
            template.setConnectorId(null);
        }
        return save(template, Instant.now(), callerUserId, ApiCallTemplateChangeType.RESTORED);
    }

    private void apply(ApiCallTemplateEntity template, UpdateApiCallTemplateCommand command) {
        var name = command.name().trim();
        var bodyType = command.bodyType() == null ? ApiBodyType.RAW : command.bodyType();
        requireNameFree(template, name);
        requireConnectorAndOperation(template.getOrganizationId(), command.connectorId(),
                command.operationId());
        var maxBytes = requestProperties.maxRequestBodyBytes();
        ApiRequestCompositionRules.enforceBodySize(bodyType, command.requestBody(), command.formFields(),
                maxBytes);
        ApiRequestCompositionRules.enforceUnusedBodySize(bodyType, command.requestBody(),
                command.formFields(), maxBytes);

        template.setConnectorId(command.connectorId());
        template.setName(name);
        template.setDescription(command.description());
        template.setTags(normalizedTags(command.tags()));
        template.setVisibility(command.visibility());
        template.setOperationId(command.operationId());
        template.setVerb(command.verb());
        template.setRequestPath(command.requestPath());
        template.setRequestHeaders(mapper.writeMap(command.requestHeaders()));
        template.setQueryParams(mapper.writeMap(command.queryParams()));
        template.setBodyType(bodyType);
        template.setRequestContentType(command.requestContentType());
        template.setRequestBody(command.requestBody());
        template.setFormFields(mapper.writeFormFields(command.formFields()));
        template.setBinaryFilename(command.binaryFilename());
    }

    private ApiCallTemplateView save(ApiCallTemplateEntity template, Instant now, UUID authorId,
                                     ApiCallTemplateChangeType changeType) {
        template.setUpdatedAt(now);
        ApiCallTemplateEntity saved;
        try {
            saved = templateRepository.saveAndFlush(template);
        } catch (DataIntegrityViolationException ex) {
            // Another save of the same owner took the name between the pre-check and the flush.
            var cause = ex.getMostSpecificCause().getMessage();
            if (cause != null && cause.contains(NAME_UNIQUE_INDEX)) {
                throw new ApiCallTemplateNameAlreadyExistsException(template.getName());
            }
            throw ex;
        }
        return toView(saved, versionRecorder.recordSnapshot(saved, authorId, changeType));
    }

    private ApiCallTemplateEntity requireOwnedForUpdate(UUID id, UUID organizationId, UUID callerUserId) {
        return ApiCallTemplateAccess.requireOwned(templateRepository.findByIdForUpdate(id), id,
                organizationId, callerUserId);
    }

    private void requireNameFree(ApiCallTemplateEntity template, String name) {
        templateRepository.findByOrganizationIdAndOwnerIdAndNameIgnoreCase(
                        template.getOrganizationId(), template.getOwnerId(), name)
                .filter(other -> !other.getId().equals(template.getId()))
                .ifPresent(other -> {
                    throw new ApiCallTemplateNameAlreadyExistsException(other.getName());
                });
    }

    private void requireConnectorAndOperation(UUID organizationId, UUID connectorId, String operationId) {
        if (connectorId == null) {
            return;
        }
        if (connectorRepository.findByIdAndOrganizationId(connectorId, organizationId).isEmpty()) {
            throw new ApiConnectorNotFoundException(connectorId);
        }
        if (operationId != null) {
            ApiRequestCompositionRules.requireInCatalog(operationId,
                    schemaService.listOperations(connectorId, organizationId));
        }
    }

    private int latestVersionNumber(UUID templateId) {
        return versionRepository.findLatestVersionNumbers(List.of(templateId)).stream()
                .mapToInt(ApiCallTemplateVersionRepository.LatestVersion::getVersionNumber)
                .findFirst().orElse(0);
    }

    private ApiCallTemplateView toView(ApiCallTemplateEntity template, int versionNumber) {
        var ownerName = userQueryService.findById(template.getOwnerId())
                .map(UserView::displayName).orElse(null);
        return mapper.toView(template, ownerName, versionNumber);
    }

    private static String[] normalizedTags(List<String> tags) {
        return tags == null ? new String[0] : tags.stream()
                .filter(t -> t != null && !t.isBlank())
                .map(String::trim)
                .distinct()
                .toArray(String[]::new);
    }
}
