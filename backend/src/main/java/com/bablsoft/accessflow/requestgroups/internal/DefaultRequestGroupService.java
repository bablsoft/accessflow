package com.bablsoft.accessflow.requestgroups.internal;

import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiCallAccessPolicy;
import com.bablsoft.accessflow.apigov.api.ApiConnectorGovernanceView;
import com.bablsoft.accessflow.apigov.api.ApiConnectorLookupService;
import com.bablsoft.accessflow.apigov.api.ApiRequestPathPolicy;
import com.bablsoft.accessflow.apigov.api.ApiRequestPermissionException;
import com.bablsoft.accessflow.apigov.api.ApiRequestValidationException;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.core.api.AiAnalysisLookupService;
import com.bablsoft.accessflow.core.api.AllowedTables;
import com.bablsoft.accessflow.core.api.DataChangeOrigin;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DatasourceRef;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionLookupService;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionView;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.DeniedColumns;
import com.bablsoft.accessflow.core.api.DeniedShapes;
import com.bablsoft.accessflow.core.api.DeniedTables;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.QueryDetailView;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SqlParseResult;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.proxy.api.DataChangeSubmissionGuard;
import com.bablsoft.accessflow.proxy.api.QueryParser;
import com.bablsoft.accessflow.requestgroups.api.CreateRequestGroupCommand;
import com.bablsoft.accessflow.requestgroups.api.GroupReviewDecisionView;
import com.bablsoft.accessflow.requestgroups.api.GroupReviewService;
import com.bablsoft.accessflow.requestgroups.api.GroupReviewerRef;
import com.bablsoft.accessflow.requestgroups.api.IllegalRequestGroupStateException;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupItemInput;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupListFilter;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupNotFoundException;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupPermissionException;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupService;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupStatus;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupSubmissionResult;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupTargetKind;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupValidationException;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupView;
import com.bablsoft.accessflow.requestgroups.api.SubmitRequestGroupCommand;
import com.bablsoft.accessflow.requestgroups.api.UpdateRequestGroupCommand;
import com.bablsoft.accessflow.requestgroups.events.RequestGroupSubmittedEvent;
import com.bablsoft.accessflow.requestgroups.internal.persistence.entity.GroupReviewDecisionEntity;
import com.bablsoft.accessflow.requestgroups.internal.persistence.entity.RequestGroupEntity;
import com.bablsoft.accessflow.requestgroups.internal.persistence.entity.RequestGroupItemEntity;
import com.bablsoft.accessflow.requestgroups.internal.persistence.repo.GroupReviewDecisionRepository;
import com.bablsoft.accessflow.requestgroups.internal.persistence.repo.RequestGroupItemRepository;
import com.bablsoft.accessflow.requestgroups.internal.persistence.repo.RequestGroupRepository;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewFinding;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewFindingService;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class DefaultRequestGroupService implements RequestGroupService {

    private static final Logger log = LoggerFactory.getLogger(DefaultRequestGroupService.class);

    private final RequestGroupRepository groupRepository;
    private final RequestGroupItemRepository itemRepository;
    private final GroupReviewDecisionRepository decisionRepository;
    private final DefaultGroupReviewService groupReviewService;
    private final GroupReviewProgressService reviewProgressService;
    private final RequestGroupStateService stateService;
    private final GroupExecutionService executionService;
    private final QueryParser queryParser;
    private final DataChangeSubmissionGuard dataChangeSubmissionGuard;
    private final DatasourceLookupService datasourceLookupService;
    private final AiAnalysisLookupService aiAnalysisLookupService;
    private final DatasourceUserPermissionLookupService datasourcePermissionLookupService;
    private final ApiCallAccessPolicy apiCallAccessPolicy;
    private final ApiRequestPathPolicy apiRequestPathPolicy;
    private final ApiConnectorLookupService apiConnectorLookupService;
    private final UserQueryService userQueryService;
    private final SqlReviewService sqlReviewService;
    private final SqlReviewFindingService sqlReviewFindingService;
    private final AuditLogService auditLogService;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;

    @Override
    @Transactional
    public RequestGroupView createDraft(CreateRequestGroupCommand command) {
        requireItems(command.items());
        var group = new RequestGroupEntity();
        group.setId(UUID.randomUUID());
        group.setOrganizationId(command.organizationId());
        group.setSubmittedBy(command.submitterUserId());
        group.setOnBehalfOfUserId(command.onBehalfOfUserId());
        group.setName(command.name());
        group.setDescription(command.description());
        group.setContinueOnError(command.continueOnError());
        group.setStatus(RequestGroupStatus.DRAFT);
        groupRepository.save(group);
        persistItems(group, command.items(), command.submitterUserId(), command.admin(), false);
        return assembleView(group);
    }

    @Override
    @Transactional
    public RequestGroupView updateDraft(UpdateRequestGroupCommand command) {
        var group = requireOwnedForUpdate(command.requestGroupId(), command.organizationId(),
                command.callerUserId(), command.admin());
        if (group.getStatus() != RequestGroupStatus.DRAFT) {
            throw new IllegalRequestGroupStateException(group.getStatus(),
                    "Only DRAFT groups can be edited");
        }
        requireItems(command.items());
        group.setName(command.name());
        group.setDescription(command.description());
        group.setContinueOnError(command.continueOnError());
        groupRepository.save(group);
        itemRepository.deleteByGroupId(group.getId());
        persistItems(group, command.items(), group.getSubmittedBy(), command.admin(), false);
        return assembleView(group);
    }

    @Override
    @Transactional
    public RequestGroupSubmissionResult submit(SubmitRequestGroupCommand command) {
        var group = requireOwnedForUpdate(command.requestGroupId(), command.organizationId(),
                command.callerUserId(), command.admin());
        if (group.getStatus() != RequestGroupStatus.DRAFT) {
            throw new IllegalRequestGroupStateException(group.getStatus(),
                    "Only DRAFT groups can be submitted");
        }
        var items = itemRepository.findByGroupIdOrderBySequenceOrderAsc(group.getId());
        requireItems(items.stream().map(i -> (Object) i).toList());
        // Re-validate each member's permission at submit (break-glass requires can_break_glass on
        // every target — for everyone, including admins).
        for (RequestGroupItemEntity item : items) {
            validatePermission(item, group.getOrganizationId(), group.getSubmittedBy(), command.admin(),
                    command.breakGlass());
        }
        if (!command.breakGlass()) {
            requireRecordableMembers(group, items);
        }
        // Deterministic SQL review per QUERY member, on both branches (#864): a member's BLOCK forces
        // the whole group to human review in GroupAiAnalysisListener; break-glass records the
        // findings for the retro-review but is never gated by them.
        for (RequestGroupItemEntity item : items) {
            if (item.getTargetKind() == RequestGroupTargetKind.QUERY) {
                sqlReviewFindingService.recordForGroupItem(item.getId(), sqlReviewService.evaluate(
                        group.getOrganizationId(), item.getDatasourceId(), item.getSqlText()));
            }
        }
        group.setScheduledFor(command.scheduledFor());
        group.setSubmittedIp(command.submittedIp());
        group.setSubmittedUserAgent(command.submittedUserAgent());
        // A draft created without the header and submitted with it must not silently drop the
        // principal; a draft that already names a different one cannot be re-attributed (#874).
        if (command.onBehalfOfUserId() != null) {
            if (group.getOnBehalfOfUserId() != null
                    && !group.getOnBehalfOfUserId().equals(command.onBehalfOfUserId())) {
                throw new IllegalRequestGroupStateException.OnBehalfOfConflict(group.getStatus());
            }
            group.setOnBehalfOfUserId(command.onBehalfOfUserId());
        }

        if (command.breakGlass()) {
            group.setSubmissionReason(com.bablsoft.accessflow.core.api.SubmissionReason.EMERGENCY_ACCESS);
            stateService.apply(group, RequestGroupStatus.APPROVED);
            audit(AuditAction.REQUEST_GROUP_SUBMITTED, group, command.callerUserId(),
                    Map.of("break_glass", true, "member_count", items.size()));
            executionService.execute(group.getId(), command.callerUserId(), "break_glass");
            var refreshed = groupRepository.findById(group.getId()).orElse(group);
            return new RequestGroupSubmissionResult(refreshed.getId(), refreshed.getStatus());
        }

        stateService.apply(group, RequestGroupStatus.PENDING_AI);
        audit(AuditAction.REQUEST_GROUP_SUBMITTED, group, command.callerUserId(),
                Map.of("member_count", items.size()));
        eventPublisher.publishEvent(new RequestGroupSubmittedEvent(group.getId()));
        return new RequestGroupSubmissionResult(group.getId(), group.getStatus());
    }

    /**
     * Refuses a member the executor would refuse after the whole group was approved (#1683). A
     * break-glass group runs at once, so there the executor is the one to answer.
     */
    private void requireRecordableMembers(RequestGroupEntity group,
                                          List<RequestGroupItemEntity> items) {
        for (RequestGroupItemEntity item : items) {
            if (item.getTargetKind() == RequestGroupTargetKind.QUERY) {
                dataChangeSubmissionGuard.requireRecordable(group.getOrganizationId(),
                        item.getDatasourceId(), DataChangeOrigin.Kind.REQUEST_GROUP_ITEM,
                        () -> parseQuery(item.getDatasourceId(), item.getSqlText()));
            }
        }
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<RequestGroupView> list(RequestGroupListFilter filter, PageRequest pageRequest) {
        var pageable = Pageable.ofSize(Math.max(1, pageRequest.size())).withPage(pageRequest.page());
        var page = groupRepository.findAll(RequestGroupSpecifications.forFilter(filter), pageable);
        var content = page.getContent().stream().map(this::assembleView).toList();
        var rebased = new PageImpl<>(content, pageable, page.getTotalElements());
        return new PageResponse<>(content, rebased.getNumber(),
                rebased.getSize() <= 0 ? 1 : rebased.getSize(),
                rebased.getTotalElements(), rebased.getTotalPages());
    }

    @Override
    @Transactional(readOnly = true)
    public RequestGroupView get(UUID id, UUID organizationId, UUID userId, boolean admin) {
        return assembleView(requireOwned(id, organizationId, userId, admin), true);
    }

    @Override
    @Transactional(readOnly = true)
    public RequestGroupView getDetail(UUID id, GroupReviewService.ReviewerContext caller, boolean admin) {
        var group = groupRepository.findByIdAndOrganizationId(id, caller.organizationId())
                .orElseThrow(() -> new RequestGroupNotFoundException(id));
        if (!admin && !group.getSubmittedBy().equals(caller.userId())
                && !decisionRepository.existsByRequestGroupIdAndReviewerId(id, caller.userId())
                && !groupReviewService.canReview(group, caller)) {
            throw new RequestGroupPermissionException("You do not have access to this group");
        }
        return assembleView(group, true, true);
    }

    @Override
    @Transactional
    public void deleteDraft(UUID id, UUID organizationId, UUID userId) {
        var group = groupRepository.findByIdAndOrganizationId(id, organizationId)
                .orElseThrow(() -> new RequestGroupNotFoundException(id));
        if (!group.getSubmittedBy().equals(userId)) {
            throw new RequestGroupPermissionException("Only the submitter can delete a group");
        }
        if (group.getStatus() != RequestGroupStatus.DRAFT) {
            throw new IllegalRequestGroupStateException(group.getStatus(),
                    "Only DRAFT groups can be deleted");
        }
        itemRepository.deleteByGroupId(group.getId());
        groupRepository.delete(group);
    }

    @Override
    @Transactional
    public void cancel(UUID id, UUID organizationId, UUID userId) {
        var group = groupRepository.findByIdAndOrganizationId(id, organizationId)
                .orElseThrow(() -> new RequestGroupNotFoundException(id));
        if (!group.getSubmittedBy().equals(userId)) {
            throw new RequestGroupPermissionException("Only the submitter can cancel a group");
        }
        var cancellable = group.getStatus() == RequestGroupStatus.DRAFT
                || group.getStatus() == RequestGroupStatus.PENDING_AI
                || group.getStatus() == RequestGroupStatus.PENDING_REVIEW
                || (group.getStatus() == RequestGroupStatus.APPROVED && group.getScheduledFor() != null
                        && group.getScheduledFor().isAfter(Instant.now()));
        if (!cancellable) {
            throw new IllegalRequestGroupStateException(group.getStatus(),
                    "Group cannot be cancelled in its current state");
        }
        stateService.apply(group, RequestGroupStatus.CANCELLED);
        audit(AuditAction.REQUEST_GROUP_CANCELLED, group, userId, Map.of());
    }

    @Override
    public RequestGroupView execute(UUID id, UUID organizationId, UUID userId, boolean admin) {
        var group = groupRepository.findByIdAndOrganizationId(id, organizationId)
                .orElseThrow(() -> new RequestGroupNotFoundException(id));
        if (!admin && !group.getSubmittedBy().equals(userId)) {
            throw new RequestGroupPermissionException("Only the submitter or an admin can run a group");
        }
        executionService.execute(id, userId, "manual");
        return assembleView(groupRepository.findById(id).orElseThrow(
                () -> new RequestGroupNotFoundException(id)), true);
    }

    // ----- helpers -----

    private void persistItems(RequestGroupEntity group, List<RequestGroupItemInput> inputs,
                              UUID submitterId, boolean admin, boolean breakGlass) {
        int order = 0;
        for (RequestGroupItemInput input : inputs) {
            var item = buildItem(group, input, order++);
            validatePermission(item, group.getOrganizationId(), submitterId, admin, breakGlass);
            if (item.getTargetKind() == RequestGroupTargetKind.API_CALL) {
                // #1523: the connector's credentials go wherever the path points; refused at draft
                // time, and the executor re-checks the final URL when the group runs.
                apiRequestPathPolicy.requireAllowed(item.getApiConnectorId(), group.getOrganizationId(),
                        item.getRequestPath());
            }
            itemRepository.save(item);
        }
    }

    private RequestGroupItemEntity buildItem(RequestGroupEntity group, RequestGroupItemInput input,
                                             int order) {
        var item = new RequestGroupItemEntity();
        item.setId(UUID.randomUUID());
        item.setGroupId(group.getId());
        item.setSequenceOrder(order);
        item.setTargetKind(input.targetKind());
        if (input.targetKind() == RequestGroupTargetKind.QUERY) {
            if (input.datasourceId() == null || input.sqlText() == null || input.sqlText().isBlank()) {
                throw new RequestGroupValidationException("Query member requires a datasource and SQL");
            }
            item.setDatasourceId(input.datasourceId());
            item.setSqlText(input.sqlText());
            item.setTransactional(input.transactional());
            item.setQueryType(classifyQuery(input.datasourceId(), input.sqlText()));
        } else {
            if (input.apiConnectorId() == null || input.verb() == null || input.verb().isBlank()
                    || input.requestPath() == null || input.requestPath().isBlank()) {
                throw new RequestGroupValidationException(
                        "API member requires a connector, verb, and request path");
            }
            item.setApiConnectorId(input.apiConnectorId());
            item.setOperationId(input.operationId());
            item.setVerb(input.verb().toUpperCase(java.util.Locale.ROOT));
            item.setRequestPath(input.requestPath());
            item.setRequestHeaders(writeJson(input.requestHeaders(), "{}"));
            item.setQueryParams(writeJson(input.queryParams(), "{}"));
            item.setBodyType(input.bodyType() == null ? ApiBodyType.RAW
                    : ApiBodyType.valueOf(input.bodyType().name()));
            item.setRequestContentType(input.requestContentType());
            item.setRequestBody(input.requestBody());
            item.setFormFields(writeJson(input.formFields(), "[]"));
            item.setBinaryFilename(input.binaryFilename());
        }
        return item;
    }

    private QueryType classifyQuery(UUID datasourceId, String sql) {
        return parseQuery(datasourceId, sql).type();
    }

    private SqlParseResult parseQuery(UUID datasourceId, String sql) {
        var dbType = datasourceLookupService.findById(datasourceId)
                .map(d -> d.dbType()).orElse(DbType.POSTGRESQL);
        return queryParser.parse(sql, dbType);
    }

    /**
     * A member may not reach a table outside its submitter's allow-list, a table or schema they
     * are denied (#939), a column they are denied (#935), nor a query shape they are denied (#940) — break-glass included, as for a
     * standalone break-glass query. The allow-list rule is
     * {@code DatasourcePermissionChecker.rejectedTables}: both lists empty means no restriction,
     * and a bare entry covers only an unqualified reference.
     */
    private void verifyTableAndColumnScope(RequestGroupItemEntity item,
                                           DatasourceUserPermissionView permission) {
        var allowedSchemas = AllowedTables.normalize(permission.allowedSchemas());
        var allowedTables = AllowedTables.normalize(permission.allowedTables());
        var restrictsTables = !allowedSchemas.isEmpty() || !allowedTables.isEmpty();
        var tablesDenied = !DeniedTables.normalize(permission.deniedSchemas()).isEmpty()
                || !DeniedTables.normalize(permission.deniedTables()).isEmpty();
        var columnsDenied = !DeniedColumns.normalize(permission.deniedColumns()).isEmpty();
        var shapesDenied = !DeniedShapes.normalize(permission.deniedShapes()).isEmpty();
        if (!restrictsTables && !tablesDenied && !columnsDenied && !shapesDenied) {
            return;
        }
        var parsed = parseQuery(item.getDatasourceId(), item.getSqlText());
        if (restrictsTables) {
            var outsideAllowList = new TreeSet<String>();
            for (String table : parsed.referencedTables()) {
                if (AllowedTables.coveringEntry(allowedSchemas, allowedTables, table) == null) {
                    outsideAllowList.add(table);
                }
            }
            if (!outsideAllowList.isEmpty()) {
                throw new RequestGroupPermissionException(
                        "Tables outside the allow-list referenced: "
                                + String.join(", ", outsideAllowList));
            }
        }
        var rejectedTables = DeniedTables.rejected(permission.deniedSchemas(),
                permission.deniedTables(), parsed.referencedTables());
        if (!rejectedTables.isEmpty()) {
            throw new RequestGroupPermissionException(
                    "Denied tables referenced: " + String.join(", ", rejectedTables));
        }
        var rejected = DeniedColumns.rejected(permission.deniedColumns(), parsed);
        if (!rejected.isEmpty()) {
            throw new RequestGroupPermissionException(
                    "Denied columns referenced: " + String.join(", ", rejected));
        }
        var rejectedShapes = DeniedShapes.rejected(permission.deniedShapes(), parsed);
        if (!rejectedShapes.isEmpty()) {
            throw new RequestGroupPermissionException("Denied query shapes: "
                    + String.join(", ", rejectedShapes.stream().map(Enum::name).toList()));
        }
    }

    private void validatePermission(RequestGroupItemEntity item, UUID organizationId, UUID submitterId,
                                    boolean admin, boolean breakGlass) {
        if (item.getTargetKind() == RequestGroupTargetKind.QUERY) {
            var perm = datasourcePermissionLookupService.findFor(submitterId, item.getDatasourceId());
            if (breakGlass) {
                if (perm.isEmpty() || !perm.get().canBreakGlass()) {
                    throw new RequestGroupPermissionException(
                            "Break-glass requires can_break_glass on every member target");
                }
                // As for a standalone break-glass query: the emergency waives review, not the
                // capability, so a reader cannot write or run DDL through a group. Admins included.
                if (!hasCapability(perm.get(), item.getQueryType())) {
                    throw new RequestGroupPermissionException(
                            "Break-glass requires the read, write or DDL capability for every member");
                }
                verifyTableAndColumnScope(item, perm.get());
                return;
            }
            if (admin) {
                return;
            }
            var ok = perm.map(p -> hasCapability(p, item.getQueryType())).orElse(false);
            if (!ok) {
                throw new RequestGroupPermissionException(
                        "You are not permitted to run this query on the selected datasource");
            }
            verifyTableAndColumnScope(item, perm.get());
        } else {
            requireApiCallAllowed(item, organizationId, submitterId, admin, breakGlass);
        }
    }

    /** Anything that is neither a read nor DDL needs {@code can_write}. */
    private static boolean hasCapability(DatasourceUserPermissionView permission, QueryType type) {
        if (type == QueryType.DDL) {
            return permission.canDdl();
        }
        return type == QueryType.SELECT ? permission.canRead() : permission.canWrite();
    }

    /**
     * An API member meets the rules the same call meets when submitted on its own: read or write
     * from the catalog operation it names, the operation allow-list, and sending what it names.
     */
    private void requireApiCallAllowed(RequestGroupItemEntity item, UUID organizationId, UUID submitterId,
                                       boolean admin, boolean breakGlass) {
        try {
            apiCallAccessPolicy.requireAllowed(new ApiCallAccessPolicy.ApiCallAccessCheck(
                    item.getApiConnectorId(), organizationId, submitterId, admin, breakGlass,
                    item.getOperationId(), item.getVerb(), item.getRequestPath(), item.getRequestHeaders(),
                    item.getQueryParams(), item.getBodyType(), item.getRequestContentType(),
                    item.getRequestBody()));
        } catch (ApiRequestPermissionException ex) {
            throw new RequestGroupPermissionException(ex.getMessage());
        } catch (ApiRequestValidationException ex) {
            throw new RequestGroupValidationException(ex.getMessage());
        }
    }

    private String writeJson(Object value, String fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (RuntimeException ex) {
            return fallback;
        }
    }

    private RequestGroupEntity requireOwned(UUID id, UUID organizationId, UUID userId, boolean admin) {
        return requireAccess(groupRepository.findByIdAndOrganizationId(id, organizationId),
                id, userId, admin);
    }

    /** Edit and submit serialize on the group row, so the members checked are the ones submitted. */
    private RequestGroupEntity requireOwnedForUpdate(UUID id, UUID organizationId, UUID userId,
                                                     boolean admin) {
        return requireAccess(groupRepository.findByIdAndOrganizationIdForUpdate(id, organizationId),
                id, userId, admin);
    }

    private static RequestGroupEntity requireAccess(Optional<RequestGroupEntity> found, UUID id,
                                                    UUID userId, boolean admin) {
        var group = found.orElseThrow(() -> new RequestGroupNotFoundException(id));
        if (!admin && !group.getSubmittedBy().equals(userId)) {
            throw new RequestGroupPermissionException("You do not have access to this group");
        }
        return group;
    }

    private void requireItems(List<?> items) {
        if (items == null || items.isEmpty()) {
            throw new RequestGroupValidationException("A request group must have at least one member");
        }
    }

    private RequestGroupView assembleView(RequestGroupEntity group) {
        return assembleView(group, false);
    }

    private RequestGroupView assembleView(RequestGroupEntity group, boolean includeAnalyses) {
        return assembleView(group, includeAnalyses, false);
    }

    private RequestGroupView assembleView(RequestGroupEntity group, boolean includeAnalyses,
                                          boolean includeReview) {
        var items = itemRepository.findByGroupIdOrderBySequenceOrderAsc(group.getId());
        var submitter = userQueryService.findById(group.getSubmittedBy()).orElse(null);
        Map<UUID, DatasourceRef> datasources = new HashMap<>();
        Map<UUID, ApiConnectorGovernanceView> connectors = new HashMap<>();
        Map<UUID, QueryDetailView.AiAnalysisDetail> analysesByItemId = new HashMap<>();
        // The detail view is the reviewer's surface for #864 findings; list rows stay lean, like
        // the embedded analyses.
        Map<UUID, List<SqlReviewFinding>> findingsByItemId = includeAnalyses
                ? sqlReviewFindingService.findByGroupItems(items.stream()
                        .map(RequestGroupItemEntity::getId).toList())
                : Map.of();
        for (RequestGroupItemEntity item : items) {
            if (item.getDatasourceId() != null && !datasources.containsKey(item.getDatasourceId())) {
                datasourceLookupService.findRef(item.getDatasourceId())
                        .ifPresent(ref -> datasources.put(item.getDatasourceId(), ref));
            }
            if (item.getApiConnectorId() != null && !connectors.containsKey(item.getApiConnectorId())) {
                // A lookup that returns empty, never one that throws: a member's connector may have
                // been deleted, and an exception out of a @Transactional service marks this
                // transaction rollback-only even when it is caught here.
                apiConnectorLookupService
                        .findGovernanceView(item.getApiConnectorId(), group.getOrganizationId())
                        .ifPresent(connector -> connectors.put(item.getApiConnectorId(), connector));
            }
            if (includeAnalyses && item.getAiAnalysisId() != null) {
                aiAnalysisLookupService.findDetailById(item.getAiAnalysisId())
                        .ifPresent(detail -> analysesByItemId.put(item.getId(), detail));
            }
        }
        if (!includeReview) {
            return RequestGroupMapper.toView(group, items, submitter, datasources, connectors,
                    analysesByItemId, findingsByItemId, objectMapper, includeAnalyses);
        }
        var decisions = decisionRepository.findByRequestGroupIdOrderByStageAscDecidedAtAsc(group.getId());
        return RequestGroupMapper.toView(group, items, submitter, datasources, connectors,
                analysesByItemId, findingsByItemId, objectMapper, includeAnalyses,
                decisionViews(decisions),
                reviewProgressService.forGroup(group, items, decisions).orElse(null));
    }

    /** Decision rows with the reviewer — and any delegator — resolved in one user lookup. */
    private List<GroupReviewDecisionView> decisionViews(List<GroupReviewDecisionEntity> decisions) {
        if (decisions.isEmpty()) {
            return List.of();
        }
        Set<UUID> userIds = new HashSet<>();
        for (GroupReviewDecisionEntity decision : decisions) {
            userIds.add(decision.getReviewerId());
            if (decision.getOnBehalfOfUserId() != null) {
                userIds.add(decision.getOnBehalfOfUserId());
            }
        }
        Map<UUID, GroupReviewerRef> refs = new HashMap<>();
        for (UserView user : userQueryService.findByIds(userIds)) {
            refs.put(user.id(), new GroupReviewerRef(user.id(), user.email(), user.displayName(),
                    user.roleName()));
        }
        return decisions.stream()
                .map(d -> new GroupReviewDecisionView(d.getId(), d.getReviewerId(),
                        decidedAs(refs.get(d.getReviewerId()), d.getReviewerRoleName()),
                        d.getOnBehalfOfUserId() == null ? null : refs.get(d.getOnBehalfOfUserId()),
                        d.getDecision(), d.getComment(), d.getStage(), d.getDecidedAt()))
                .toList();
    }

    /**
     * The reviewer with the role stored on the decision (#1368) in place of the one they hold
     * today; a decision recorded before roles were stored keeps the current role.
     */
    private static GroupReviewerRef decidedAs(GroupReviewerRef reviewer, String decidedAsRole) {
        if (reviewer == null || decidedAsRole == null) {
            return reviewer;
        }
        return new GroupReviewerRef(reviewer.id(), reviewer.email(), reviewer.displayName(),
                decidedAsRole);
    }

    private void audit(AuditAction action, RequestGroupEntity group, UUID actorId,
                       Map<String, Object> metadata) {
        try {
            auditLogService.record(new AuditEntry(action, AuditResourceType.REQUEST_GROUP, group.getId(),
                    group.getOrganizationId(), actorId, metadata, group.getSubmittedIp(),
                    group.getSubmittedUserAgent()));
        } catch (RuntimeException ex) {
            log.warn("Failed to record audit {} for group {}: {}", action, group.getId(), ex.getMessage());
        }
    }
}
