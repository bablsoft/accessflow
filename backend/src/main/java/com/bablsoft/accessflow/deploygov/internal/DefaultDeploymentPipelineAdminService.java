package com.bablsoft.accessflow.deploygov.internal;

import com.bablsoft.accessflow.ai.api.AiConfigLookupService;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.IllegalAiConfigBindingException;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.ReviewPlanLookupService;
import com.bablsoft.accessflow.core.api.ReviewPlanNotFoundException;
import com.bablsoft.accessflow.core.api.TextSearch;
import com.bablsoft.accessflow.deploygov.api.CreateDeploymentEnvironmentCommand;
import com.bablsoft.accessflow.deploygov.api.CreateDeploymentPipelineCommand;
import com.bablsoft.accessflow.deploygov.api.DeploymentEnvironmentNotFoundException;
import com.bablsoft.accessflow.deploygov.api.DeploymentEnvironmentSortOrderConflictException;
import com.bablsoft.accessflow.deploygov.api.DeploymentEnvironmentView;
import com.bablsoft.accessflow.deploygov.api.DeploymentPipelineAdminService;
import com.bablsoft.accessflow.deploygov.api.DeploymentPipelineNotFoundException;
import com.bablsoft.accessflow.deploygov.api.DeploymentPipelineView;
import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationConfig;
import com.bablsoft.accessflow.deploygov.api.DuplicateDeploymentEnvironmentNameException;
import com.bablsoft.accessflow.deploygov.api.DuplicateDeploymentPipelineNameException;
import com.bablsoft.accessflow.deploygov.api.UpdateDeploymentEnvironmentCommand;
import com.bablsoft.accessflow.deploygov.api.UpdateDeploymentPipelineCommand;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentEnvironmentEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentPipelineEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentEnvironmentRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentPipelineRepository;
import com.bablsoft.accessflow.deploygov.internal.verification.DeploymentVerificationConfigCodec;
import com.bablsoft.accessflow.deploygov.internal.verification.DeploymentVerificationConfigCodec.VerificationConfigParseException;
import com.bablsoft.accessflow.deploygov.internal.verification.DeploymentVerificationConfigValidator;
import com.bablsoft.accessflow.deploygov.internal.verification.VerificationCredentialResolver;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class DefaultDeploymentPipelineAdminService implements DeploymentPipelineAdminService {

    private static final Set<String> SORTABLE_PROPERTIES = Set.of("name", "createdAt", "id");

    private static final Logger log = LoggerFactory.getLogger(DefaultDeploymentPipelineAdminService.class);

    /** V177's per-pipeline ladder-position constraint — the only violation translated to a 409. */
    static final String SORT_ORDER_CONSTRAINT = "uq_deployment_environments_pipeline_sort_order";

    private final DeploymentPipelineRepository pipelineRepository;
    private final DeploymentEnvironmentRepository environmentRepository;
    private final ReviewPlanLookupService reviewPlanLookupService;
    private final DatasourceAdminService datasourceAdminService;
    private final DeploymentVerificationConfigCodec verificationCodec;
    private final DeploymentVerificationConfigValidator verificationValidator;
    private final VerificationCredentialResolver credentialResolver;
    private final AiConfigLookupService aiConfigLookupService;

    @Override
    @Transactional(readOnly = true)
    public PageResponse<DeploymentPipelineView> list(UUID organizationId, PageRequest pageRequest) {
        return list(organizationId, null, pageRequest);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<DeploymentPipelineView> list(UUID organizationId, String q, PageRequest pageRequest) {
        var page = pipelineRepository.findPage(organizationId, TextSearch.likePattern(q),
                DeploymentPageAdapter.toSpringPageable(pageRequest, SORTABLE_PROPERTIES));
        return toPageResponse(page.map(DefaultDeploymentPipelineAdminService::toView));
    }

    @Override
    @Transactional(readOnly = true)
    public DeploymentPipelineView get(UUID id, UUID organizationId) {
        return toView(require(id, organizationId));
    }

    @Override
    @Transactional
    public DeploymentPipelineView create(CreateDeploymentPipelineCommand command) {
        if (pipelineRepository.existsByOrganizationIdAndName(command.organizationId(), command.name())) {
            throw new DuplicateDeploymentPipelineNameException(command.name());
        }
        requireReviewPlanInOrganization(command.reviewPlanId(), command.organizationId());
        requireAiConfigInOrganization(command.aiConfigId(), command.organizationId());
        var entity = new DeploymentPipelineEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(command.organizationId());
        entity.setName(command.name());
        entity.setProvider(command.provider());
        entity.setRepositoryUrl(command.repositoryUrl());
        entity.setProjectRef(command.projectRef());
        entity.setReviewPlanId(command.reviewPlanId());
        entity.setAiAnalysisEnabled(command.aiAnalysisEnabled() == null || command.aiAnalysisEnabled());
        entity.setAiConfigId(command.aiConfigId());
        entity.setActive(true);
        return toView(pipelineRepository.save(entity));
    }

    @Override
    @Transactional
    public DeploymentPipelineView update(UUID id, UUID organizationId,
                                         UpdateDeploymentPipelineCommand command) {
        var entity = require(id, organizationId);
        if (command.name() != null && !command.name().equals(entity.getName())) {
            if (pipelineRepository.existsByOrganizationIdAndName(organizationId, command.name())) {
                throw new DuplicateDeploymentPipelineNameException(command.name());
            }
            entity.setName(command.name());
        }
        if (command.provider() != null) {
            entity.setProvider(command.provider());
        }
        if (command.repositoryUrl() != null) {
            entity.setRepositoryUrl(command.repositoryUrl());
        }
        if (command.projectRef() != null) {
            entity.setProjectRef(command.projectRef());
        }
        if (Boolean.TRUE.equals(command.clearReviewPlan())) {
            entity.setReviewPlanId(null);
        } else if (command.reviewPlanId() != null) {
            requireReviewPlanInOrganization(command.reviewPlanId(), organizationId);
            entity.setReviewPlanId(command.reviewPlanId());
        }
        if (command.aiAnalysisEnabled() != null) {
            entity.setAiAnalysisEnabled(command.aiAnalysisEnabled());
        }
        if (Boolean.TRUE.equals(command.clearAiConfig())) {
            entity.setAiConfigId(null);
        } else if (command.aiConfigId() != null
                && !command.aiConfigId().equals(entity.getAiConfigId())) {
            // Only a new or changed id is a binding to check. The settings form sends the stored id
            // back with every save, and with no foreign key a deleted configuration leaves its id
            // behind: checking that again would refuse every later save of the pipeline.
            requireAiConfigInOrganization(command.aiConfigId(), organizationId);
            entity.setAiConfigId(command.aiConfigId());
        }
        if (command.active() != null) {
            entity.setActive(command.active());
        }
        return toView(pipelineRepository.save(entity));
    }

    @Override
    @Transactional
    public void delete(UUID id, UUID organizationId) {
        var entity = require(id, organizationId);
        // Environments, freeze windows, and permission grants cascade at the database level.
        pipelineRepository.delete(entity);
    }

    @Override
    @Transactional(readOnly = true)
    public List<DeploymentEnvironmentView> listEnvironments(UUID pipelineId, UUID organizationId) {
        require(pipelineId, organizationId);
        return environmentRepository.findByPipelineIdOrderBySortOrderAscNameAsc(pipelineId).stream()
                .map(e -> DeploymentEnvironmentViewMapper.toView(e, verificationCodec))
                .toList();
    }

    @Override
    @Transactional
    public DeploymentEnvironmentView createEnvironment(UUID pipelineId, UUID organizationId,
                                                       CreateDeploymentEnvironmentCommand command) {
        require(pipelineId, organizationId);
        if (environmentRepository.existsByPipelineIdAndName(pipelineId, command.name())) {
            throw new DuplicateDeploymentEnvironmentNameException(command.name());
        }
        requireReviewPlanInOrganization(command.reviewPlanId(), organizationId);
        requireDatasourceInOrganization(command.datasourceId(), organizationId);
        // Null appends to the ladder; an explicit position must be free (#877).
        int sortOrder = command.sortOrder() != null ? command.sortOrder() : nextSortOrder(pipelineId);
        if (command.sortOrder() != null
                && environmentRepository.existsByPipelineIdAndSortOrder(pipelineId, sortOrder)) {
            throw new DeploymentEnvironmentSortOrderConflictException(sortOrder);
        }
        var entity = new DeploymentEnvironmentEntity();
        entity.setId(UUID.randomUUID());
        entity.setPipelineId(pipelineId);
        entity.setName(command.name());
        entity.setSortOrder(sortOrder);
        entity.setRequireReview(command.requireReview() == null || command.requireReview());
        entity.setRequiredApprovals(command.requiredApprovals());
        entity.setReviewPlanId(command.reviewPlanId());
        entity.setAllowBreakGlass(Boolean.TRUE.equals(command.allowBreakGlass()));
        entity.setTags(toTagArray(command.tags()));
        entity.setDatasourceId(command.datasourceId());
        entity.setChangeTicketRequired(Boolean.TRUE.equals(command.changeTicketRequired()));
        if (command.verification() != null) {
            var resolved = credentialResolver.resolve(command.verification(),
                    command.verificationCredentials(), null);
            verificationValidator.validate(resolved);
            entity.setVerification(verificationCodec.toJson(resolved));
        }
        return DeploymentEnvironmentViewMapper.toView(saveEnvironment(entity), verificationCodec);
    }

    @Override
    @Transactional
    public DeploymentEnvironmentView updateEnvironment(UUID pipelineId, UUID organizationId,
                                                       UUID environmentId,
                                                       UpdateDeploymentEnvironmentCommand command) {
        require(pipelineId, organizationId);
        var entity = requireEnvironment(pipelineId, environmentId);
        if (command.name() != null && !command.name().equals(entity.getName())) {
            if (environmentRepository.existsByPipelineIdAndName(pipelineId, command.name())) {
                throw new DuplicateDeploymentEnvironmentNameException(command.name());
            }
            entity.setName(command.name());
        }
        // The edit form always resends the current position, so an unchanged value is never a conflict.
        if (command.sortOrder() != null && command.sortOrder() != entity.getSortOrder()) {
            if (environmentRepository.existsByPipelineIdAndSortOrderAndIdNot(
                    pipelineId, command.sortOrder(), entity.getId())) {
                throw new DeploymentEnvironmentSortOrderConflictException(command.sortOrder());
            }
            entity.setSortOrder(command.sortOrder());
        }
        if (command.requireReview() != null) {
            entity.setRequireReview(command.requireReview());
        }
        if (Boolean.TRUE.equals(command.clearRequiredApprovals())) {
            entity.setRequiredApprovals(null);
        } else if (command.requiredApprovals() != null) {
            entity.setRequiredApprovals(command.requiredApprovals());
        }
        if (Boolean.TRUE.equals(command.clearReviewPlan())) {
            entity.setReviewPlanId(null);
        } else if (command.reviewPlanId() != null) {
            requireReviewPlanInOrganization(command.reviewPlanId(), organizationId);
            entity.setReviewPlanId(command.reviewPlanId());
        }
        if (command.allowBreakGlass() != null) {
            entity.setAllowBreakGlass(command.allowBreakGlass());
        }
        if (command.changeTicketRequired() != null) {
            entity.setChangeTicketRequired(command.changeTicketRequired());
        }
        if (command.tags() != null) {
            entity.setTags(toTagArray(command.tags()));
        }
        if (Boolean.TRUE.equals(command.clearDatasource())) {
            entity.setDatasourceId(null);
        } else if (command.datasourceId() != null) {
            requireDatasourceInOrganization(command.datasourceId(), organizationId);
            entity.setDatasourceId(command.datasourceId());
        }
        if (Boolean.TRUE.equals(command.clearVerification())) {
            entity.setVerification(null);
        } else if (command.verification() != null) {
            // Credentials are write-only: resolve each against the stored check of the same name (#1333).
            var resolved = credentialResolver.resolve(command.verification(),
                    command.verificationCredentials(), storedVerification(entity));
            verificationValidator.validate(resolved);
            entity.setVerification(verificationCodec.toJson(resolved));
        }
        return DeploymentEnvironmentViewMapper.toView(saveEnvironment(entity), verificationCodec);
    }

    @Override
    @Transactional
    public void deleteEnvironment(UUID pipelineId, UUID organizationId, UUID environmentId) {
        require(pipelineId, organizationId);
        environmentRepository.delete(requireEnvironment(pipelineId, environmentId));
    }

    private DeploymentPipelineEntity require(UUID id, UUID organizationId) {
        return pipelineRepository.findByIdAndOrganizationId(id, organizationId)
                .orElseThrow(() -> new DeploymentPipelineNotFoundException(id));
    }

    private DeploymentEnvironmentEntity requireEnvironment(UUID pipelineId, UUID environmentId) {
        return environmentRepository.findById(environmentId)
                .filter(e -> e.getPipelineId().equals(pipelineId))
                .orElseThrow(() -> new DeploymentEnvironmentNotFoundException(environmentId));
    }

    /** A cross-org plan id must read as "not found" — never reveal that the id exists elsewhere. */
    private void requireReviewPlanInOrganization(UUID reviewPlanId, UUID organizationId) {
        if (reviewPlanId == null) {
            return;
        }
        reviewPlanLookupService.findById(reviewPlanId)
                .filter(plan -> organizationId.equals(plan.organizationId()))
                .orElseThrow(() -> new ReviewPlanNotFoundException(reviewPlanId));
    }

    /**
     * The column has no foreign key, so nothing else stops an id of another organization — whose
     * provider key would then pay for this pipeline's analyses and see its release metadata. An
     * unknown id is refused the same way, so the answer does not confirm that an id exists elsewhere.
     */
    private void requireAiConfigInOrganization(UUID aiConfigId, UUID organizationId) {
        if (aiConfigId != null && !aiConfigLookupService.existsInOrganization(aiConfigId, organizationId)) {
            throw new IllegalAiConfigBindingException(aiConfigId);
        }
    }

    /**
     * Same shape for the datasource binding (#877): {@code getForAdmin} throws
     * {@code DatasourceNotFoundException} both when the id is unknown and when it belongs to
     * another organization, so the caller sees one 404 either way.
     */
    private void requireDatasourceInOrganization(UUID datasourceId, UUID organizationId) {
        if (datasourceId == null) {
            return;
        }
        datasourceAdminService.getForAdmin(datasourceId, organizationId);
    }

    private int nextSortOrder(UUID pipelineId) {
        var max = environmentRepository.findMaxSortOrderByPipelineId(pipelineId);
        return max == null ? 0 : max + 1;
    }

    /** The stored config, or null when there is none or it cannot be read — then nothing is retained. */
    private DeploymentVerificationConfig storedVerification(DeploymentEnvironmentEntity entity) {
        try {
            return verificationCodec.fromJson(entity.getVerification());
        } catch (VerificationConfigParseException ex) {
            log.warn("Stored verification config of deployment environment {} is unreadable; "
                    + "no credential is retained", entity.getId());
            return null;
        }
    }

    /**
     * The pre-checks above lose a race between two admins; the unique constraint does not. Only the
     * ladder-position constraint is translated — any other violation keeps its own identity rather
     * than surfacing as a misleading "sort order in use" 409. The catch is the {@code
     * DataIntegrityViolationException} superclass on purpose: Hibernate's translator maps a PG
     * 23505 raised through {@code saveAndFlush} to exactly that type (no {@code
     * SQLExceptionTranslator} is wired, so it is never narrowed to {@code DuplicateKeyException}).
     */
    private DeploymentEnvironmentEntity saveEnvironment(DeploymentEnvironmentEntity entity) {
        try {
            return environmentRepository.saveAndFlush(entity);
        } catch (DataIntegrityViolationException ex) {
            var cause = ex.getMostSpecificCause().getMessage();
            if (cause != null && cause.contains(SORT_ORDER_CONSTRAINT)) {
                throw new DeploymentEnvironmentSortOrderConflictException(entity.getSortOrder());
            }
            throw ex;
        }
    }

    private static DeploymentPipelineView toView(DeploymentPipelineEntity e) {
        return new DeploymentPipelineView(
                e.getId(), e.getOrganizationId(), e.getName(), e.getProvider(),
                e.getRepositoryUrl(), e.getProjectRef(), e.getReviewPlanId(),
                e.isAiAnalysisEnabled(), e.getAiConfigId(), e.isActive(),
                e.getCreatedAt(), e.getUpdatedAt());
    }

    private static String[] toTagArray(List<String> tags) {
        if (tags == null) {
            return new String[0];
        }
        return tags.stream()
                .filter(t -> t != null && !t.isBlank())
                .map(String::trim)
                .distinct()
                .toArray(String[]::new);
    }

    private static <T> PageResponse<T> toPageResponse(Page<T> page) {
        return new PageResponse<>(page.getContent(), page.getNumber(),
                page.getSize() <= 0 ? 1 : page.getSize(), page.getTotalElements(), page.getTotalPages());
    }
}
