package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.access.api.AccessRequestService;
import com.bablsoft.accessflow.access.api.AccessReviewService;
import com.bablsoft.accessflow.core.api.DataBudgetAdminService;
import com.bablsoft.accessflow.core.api.DataClassificationAdminService;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DatasourceReviewerService;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionLookupService;
import com.bablsoft.accessflow.core.api.ExportPolicyAdminService;
import com.bablsoft.accessflow.core.api.MaskingPolicyAdminService;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryResultPersistenceService;
import com.bablsoft.accessflow.core.api.RowLimitPolicyAdminService;
import com.bablsoft.accessflow.core.api.RowSecurityPolicyAdminService;
import com.bablsoft.accessflow.discovery.api.DiscoveryFindingService;
import com.bablsoft.accessflow.lifecycle.api.ErasureRequestService;
import com.bablsoft.accessflow.lifecycle.api.ErasureReviewService;
import com.bablsoft.accessflow.lifecycle.api.RetentionPolicyService;
import com.bablsoft.accessflow.requestgroups.api.GroupReviewService;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupService;
import com.bablsoft.accessflow.schemachange.api.SchemaChangePromotionService;
import com.bablsoft.accessflow.schemachange.api.SchemaDriftService;
import com.bablsoft.accessflow.workflow.api.BreakGlassAdminService;
import com.bablsoft.accessflow.workflow.api.QuerySnapshotService;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Every method of every guarded service, and what the guard does with it. A method missing here
 * makes the guard refuse the call, so a method added to a guarded interface fails closed until it
 * is classified ({@code NetworkZoneRulesTest} fails the build first).
 */
final class NetworkZoneRules {

    enum Rule {
        /** Deny on any out-of-zone reference in the arguments, and filter the result. */
        CHECKED,
        /**
         * Narrow the list to the datasources the zone reaches, so paging and counts come from the
         * query itself: the list filter argument ({@code QueryListFilter},
         * {@code RequestGroupListFilter}, {@code BreakGlassEventFilter}, the schema drift scan and
         * finding filters) is rewritten, otherwise the method's {@code Set<UUID> datasourceIds}
         * parameter is.
         */
        LIST_FILTER,
        /** Pass the datasources the zone reaches into the reviewer queue query. */
        PENDING_FOR_REVIEWER,
        /** The short reviewer queue overload, answered through {@link #PENDING_FOR_REVIEWER}. */
        PENDING_FOR_REVIEWER_SHORT,
        /**
         * A report or export: run it when every datasource it covers is reachable, refuse it
         * otherwise. Never narrowed, so a document is complete or not produced.
         */
        COMPLETE_OR_REFUSE,
        /** Not guarded, for the reason given in the table. */
        EXEMPT
    }

    /**
     * {@code UUID} names that never point at datasource-scoped data on any guarded interface: the
     * caller, the organization, and people or user groups named as actors or audiences. Every other
     * name the guard does not read is ignored per interface, separately for arguments and results
     * ({@link #ignoredArgumentIds}, {@link #ignoredResultIds}); {@code NetworkZoneNamingConventionTest}
     * fails the build on any other name, so a new reference is classified before it can pass unseen.
     */
    static final Set<String> PRINCIPAL_IDS = Set.of("organizationId", "userId", "actorId", "actorUserId",
            "callerUserId", "createdBy", "grantedByUserId", "onBehalfOfUserId", "requestedBy", "requesterId",
            "reviewerId", "submittedByUserId", "submitterId", "submitterUserId", "submittedBy", "decidedBy",
            "promotedBy", "reviewedByUserId", "appliesToGroupIds", "appliesToUserIds", "revealToGroupIds",
            "revealToUserIds");

    private static final Map<Class<?>, Map<String, Rule>> RULES = new LinkedHashMap<>();
    private static final Map<Class<?>, Map<String, ReferenceKind>> PARAMETER_NAMES = new HashMap<>();
    private static final Map<Class<?>, Map<String, ReferenceKind>> COMPONENT_NAMES = new HashMap<>();
    private static final Map<Class<?>, Ignored> IGNORED_IDS = new HashMap<>();

    static {
        guard(DatasourceAdminService.class, Map.of("id", ReferenceKind.DATASOURCE), Map.of(),
                // A user group granted access, a pending grant request, a read replica (its own id in a
                // command or result), and org-level configuration the datasource points at.
                ignore(Set.of("groupId", "accessGrantRequestId", "replicaId", "id", "aiConfigId", "reviewPlanId",
                                "customDriverId"),
                        Set.of("id", "groupId", "aiConfigId", "reviewPlanId", "customDriverId")),
                // Narrowed in the query to the datasources the zone reaches.
                rule(Rule.LIST_FILTER, "listForAdmin/3", "listForAdmin/4", "listForUser/4", "listForUser/5"),
                checked("getForAdmin", "getForUser", "isVisibleToUser",
                        "create", "update", "deactivate", "test", "testReplica", "introspectSchema",
                        "introspectSchemaForSystem", "listPermissions", "grantPermission",
                        "listGroupPermissions", "grantGroupPermission"),
                // Taking access away must work from any network.
                exempt("revokePermission", "revokePermissionIfPresent", "revokeGroupPermission"));
        guard(DatasourceLookupService.class, Map.of(), Map.of(),
                // A replica's own id and org-level configuration on the connection descriptor.
                ignore(Set.of(),
                        Set.of("id", "aiConfigId", "customDriverId")),
                // The connection descriptor every execution path resolves.
                checked("findById"),
                // Names for views, org-wide integrity checks (AI config in use), and the guard's
                // own lookups; the user-facing reads are guarded at their own services.
                exempt("findRef", "findActiveRefsByOrganization", "findRefsByAiConfigId",
                        "countsByAiConfigIds", "findActiveAiAnalysisAiConfigIdsByOrganization",
                        "findByCredentialReference", "findScope", "findScopesByOrganization"));
        guard(DatasourceUserPermissionLookupService.class, Map.of(), Map.of(),
                // Permission rows: their own id, and the grant or user group they come from.
                ignore(Set.of(),
                        Set.of("id", "sourceId", "groupId", "accessGrantRequestId")),
                checked("findFor", "findDirectFor", "findContributions", "findContributionsForUser",
                        "findContributionsForDatasource", "findBreakGlassContributionsForOrganization",
                        "findBreakGlassEligible"),
                // A pure merge of contributions that were read through the guarded methods, and the row
                // an ended access request leaves behind: taking access away must work from any network.
                exempt("mergeContributions", "findDirectRefFor"));
        guard(QueryRequestLookupService.class, Map.of("parentId", ReferenceKind.QUERY_REQUEST), Map.of(),
                // A query excluded from a lookup scoped by the datasource it names; on the result, the
                // query's own id, its other runs, its AI analysis and the approving grant. A linked
                // resubmission may be on another datasource; it shows an id and a status only (docs/07).
                ignore(Set.of("excludeQueryId", "excludingQueryId"),
                        Set.of("id", "aiAnalysisId", "approvedByGrantId", "previousRunId", "recurringParentId",
                                "resubmissionOfId", "resubmittedAsId")),
                checked("findById", "findCreatedAt", "findPendingReview", "findLastApprovalInstant",
                        "findOccurrences", "findDetailById", "findPreviousRunId"),
                // The list and the policy simulations read what the zone may see.
                rule(Rule.LIST_FILTER, "findForOrganization", "streamCorpusForOrganization"),
                // The query CSV export.
                rule(Rule.COMPLETE_OR_REFUSE, "countForOrganization", "streamForOrganization"),
                rule(Rule.PENDING_FOR_REVIEWER, "findPendingForReviewer/7"),
                rule(Rule.PENDING_FOR_REVIEWER_SHORT, "findPendingForReviewer/6"),
                // Scheduler id scans; they never run on a client request.
                exempt("findTimedOutPendingReviewIds", "findEscalationDueIds", "findNudgeDueIds",
                        "findScheduledDueIds", "findRecurringDueIds", "findStrandedExecutionIds",
                        "findStrandedAnalysisIds"));
        guard(QueryResultPersistenceService.class, Map.of(), Map.of(), ignore(Set.of(), Set.of()),
                checked("save", "find"));
        // A policy or budget is a child of the datasourceId named in the same call (each service
        // refuses one of another datasource); its own id comes back on the result.
        for (var policyService : List.of(MaskingPolicyAdminService.class, RowSecurityPolicyAdminService.class,
                ExportPolicyAdminService.class, RowLimitPolicyAdminService.class)) {
            guard(policyService, Map.of(), Map.of(), ignore(Set.of("policyId"), Set.of("id")),
                    checked("listForDatasource", "create", "update", "delete"));
        }
        guard(DataBudgetAdminService.class, Map.of(), Map.of(), ignore(Set.of("budgetId"), Set.of("id")),
                checked("listForDatasource", "create", "update", "delete"));
        guard(DataClassificationAdminService.class, Map.of(), Map.of(),
                // A tag of the datasourceId in the same call; its own id on the result.
                ignore(Set.of("tagId"),
                        Set.of("id")),
                checked("listForDatasource", "create", "delete", "previewDerivation", "listForOrganization"));
        guard(DatasourceReviewerService.class, Map.of(), Map.of(),
                // The user group assigned as reviewer; the assignment's own id.
                ignore(Set.of("groupId"),
                        Set.of("id", "groupId")),
                checked("listForDatasource", "add"),
                // Taking a reviewer assignment away must work from any network.
                exempt("remove"));
        guard(QuerySnapshotService.class, Map.of(), Map.of(),
                // The snapshot's own id; it names its query and datasource.
                ignore(Set.of(),
                        Set.of("id")),
                checked("recordOnExecution", "find"),
                // Signed compliance reports.
                rule(Rule.COMPLETE_OR_REFUSE, "findForPeriod"));
        guard(RequestGroupService.class, Map.of("id", ReferenceKind.REQUEST_GROUP), Map.of(),
                // API-call members name connectors, not datasources; the group's, members' and decisions'
                // own ids and the AI analyses on the result.
                ignore(Set.of("apiConnectorId"),
                        Set.of("id", "aiAnalysisId", "apiConnectorId")),
                checked("createDraft", "updateDraft", "submit", "get", "getDetail", "deleteDraft",
                        "cancel", "execute"),
                rule(Rule.LIST_FILTER, "list"));
        guard(GroupReviewService.class, Map.of(), Map.of(),
                // The decision row a review creates.
                ignore(Set.of(),
                        Set.of("decisionId")),
                rule(Rule.LIST_FILTER, "listPending"),
                checked("approve", "reject"));
        var policyId = Map.of("policyId", ReferenceKind.RETENTION_POLICY);
        guard(RetentionPolicyService.class, policyId, policyId,
                // The policy's own id on the result; arguments name it policyId.
                ignore(Set.of(),
                        Set.of("id")),
                checked("create", "update", "get", "list", "delete", "preview"));
        var requestId = Map.of("requestId", ReferenceKind.ERASURE_REQUEST);
        guard(ErasureRequestService.class, requestId, Map.of(),
                // The request's own id and its AI scope analysis.
                ignore(Set.of(),
                        Set.of("id", "aiScopeAnalysisId")),
                checked("submit", "listMine", "get", "cancel"));
        guard(ErasureReviewService.class, requestId, Map.of(),
                // The request's own id and its AI scope analysis.
                ignore(Set.of(),
                        Set.of("id", "aiScopeAnalysisId")),
                rule(Rule.LIST_FILTER, "listPending"),
                checked("approve", "reject"));
        var accessRequestId = Map.of("accessRequestId", ReferenceKind.ACCESS_REQUEST);
        guard(AccessRequestService.class, accessRequestId, Map.of(),
                // API connectors, not datasources; the request's own id and the permission it granted.
                ignore(Set.of("connectorId"),
                        Set.of("id", "connectorId", "grantedPermissionId")),
                checked("submit", "listMine", "cancel", "listRequestableDatasources",
                        "introspectRequestableDatasourceSchema"),
                // API connectors, not datasources.
                exempt("listRequestableConnectors", "listRequestableConnectorOperations"));
        guard(DiscoveryFindingService.class, Map.of(), Map.of(),
                // Findings of the datasourceId in the same call (the service refuses another datasource's);
                // their own ids on the result.
                ignore(Set.of("findingIds"),
                        Set.of("id", "findingId")),
                // The service answers a datasource outside the zone with its not-found error.
                rule(Rule.LIST_FILTER, "find"),
                checked("decide"));
        guard(BreakGlassAdminService.class, Map.of("eventId", ReferenceKind.BREAK_GLASS_EVENT), Map.of(),
                // API and deployment break-glass events name requests, connectors and pipelines, not
                // datasources; the event's own id.
                ignore(Set.of(),
                        Set.of("id", "apiRequestId", "connectorId", "deploymentRequestId", "pipelineId")),
                rule(Rule.LIST_FILTER, "list"),
                checked("get", "acknowledge"));
        guard(SchemaDriftService.class,
                Map.of("environmentId", ReferenceKind.DEPLOYMENT_ENVIRONMENT,
                        "findingId", ReferenceKind.SCHEMA_DRIFT_FINDING), Map.of(),
                // A scan's or finding's own id, pipeline and environment on the result; each names its
                // datasource.
                ignore(Set.of(),
                        Set.of("id", "environmentId", "pipelineId", "scanId")),
                // Narrowed to the scans and findings of datasources the zone reaches.
                rule(Rule.LIST_FILTER, "listScans", "listFindings"),
                checked("scanNow", "acknowledge"));
        guard(SchemaChangePromotionService.class, Map.of("promotionId", ReferenceKind.SCHEMA_CHANGE_PROMOTION),
                Map.of("environmentId", ReferenceKind.DEPLOYMENT_ENVIRONMENT),
                // A change set spans its pipeline's whole ladder; what a promotion call touches is named by
                // its environmentId or promotionId. A promotion's own id, set and environment on the result.
                ignore(Set.of("changeSetId"),
                        Set.of("id", "changeSetId", "environmentId")),
                checked("promote", "get", "listForChangeSet", "cancel"));
        guard(AccessReviewService.class, accessRequestId, Map.of(),
                // API connectors, not datasources; the request's own id and the decision row.
                ignore(Set.of(),
                        Set.of("id", "connectorId", "decisionId")),
                rule(Rule.LIST_FILTER, "listPendingForReviewer"),
                checked("approve", "reject"),
                // Taking access away must work from any network.
                exempt("revoke"));
    }

    private NetworkZoneRules() {
    }

    /** The guarded interfaces, in a stable order. */
    static List<Class<?>> guarded() {
        return List.copyOf(RULES.keySet());
    }

    /**
     * The rule of {@code method} of {@code type}. An overloaded name is keyed by
     * {@code name/parameterCount}; a plain name never covers an overload.
     */
    static Rule rule(Class<?> type, Method method) {
        var rules = RULES.get(type);
        if (rules == null) {
            return null;
        }
        var byArity = rules.get(method.getName() + "/" + method.getParameterCount());
        if (byArity != null) {
            return byArity;
        }
        long sameName = Arrays.stream(type.getMethods()).filter(m -> m.getName().equals(method.getName())).count();
        return sameName == 1 ? rules.get(method.getName()) : null;
    }

    /** The keys of the rule table of {@code type}, for the completeness test. */
    static Set<String> keys(Class<?> type) {
        return RULES.getOrDefault(type, Map.of()).keySet();
    }

    /** Extra names a top-level {@code UUID} parameter of {@code type} may carry. */
    static Map<String, ReferenceKind> parameterNames(Class<?> type) {
        return PARAMETER_NAMES.getOrDefault(type, Map.of());
    }

    /** Extra names a record component inside an argument of {@code type} may carry. */
    static Map<String, ReferenceKind> componentNames(Class<?> type) {
        return COMPONENT_NAMES.getOrDefault(type, Map.of());
    }

    /** {@code UUID} names in the arguments of {@code type}'s checked methods the guard does not read. */
    static Set<String> ignoredArgumentIds(Class<?> type) {
        return withPrincipals(IGNORED_IDS.containsKey(type) ? IGNORED_IDS.get(type).arguments() : Set.of());
    }

    /** {@code UUID} names in the results of {@code type}'s checked methods the guard does not read. */
    static Set<String> ignoredResultIds(Class<?> type) {
        return withPrincipals(IGNORED_IDS.containsKey(type) ? IGNORED_IDS.get(type).results() : Set.of());
    }

    private static Set<String> withPrincipals(Set<String> names) {
        var ignored = new HashSet<>(PRINCIPAL_IDS);
        ignored.addAll(names);
        return Set.copyOf(ignored);
    }

    @SafeVarargs
    private static void guard(Class<?> type, Map<String, ReferenceKind> parameterNames,
                              Map<String, ReferenceKind> componentNames, Ignored ignored,
                              Map<String, Rule>... rules) {
        var merged = new HashMap<String, Rule>();
        Arrays.stream(rules).forEach(merged::putAll);
        RULES.put(type, Map.copyOf(merged));
        PARAMETER_NAMES.put(type, parameterNames);
        COMPONENT_NAMES.put(type, componentNames);
        IGNORED_IDS.put(type, ignored);
    }

    private static Ignored ignore(Set<String> arguments, Set<String> results) {
        return new Ignored(arguments, results);
    }

    /** The names one interface ignores, kept apart so a result's own {@code id} never hides an argument. */
    private record Ignored(Set<String> arguments, Set<String> results) {
    }

    private static Map<String, Rule> checked(String... names) {
        return rule(Rule.CHECKED, names);
    }

    private static Map<String, Rule> exempt(String... names) {
        return rule(Rule.EXEMPT, names);
    }

    private static Map<String, Rule> rule(Rule rule, String... names) {
        var map = new HashMap<String, Rule>();
        for (var name : names) {
            map.put(name, rule);
        }
        return map;
    }
}
