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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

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
         * Rewrite the list filter argument ({@code QueryListFilter}, {@code RequestGroupListFilter},
         * the schema drift scan and finding filters) to the datasources the zone reaches, so paging
         * and counts come from the query itself.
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
     * {@code UUID} names in the arguments of checked methods that never point at datasource-scoped
     * data: the caller, the organization, and ids whose record the call reaches through one of
     * the names the guard does read. {@code NetworkZoneNamingConventionTest} fails the build on
     * any other name, so a new reference is classified before it can pass unseen.
     */
    static final Set<String> IGNORED_IDS = Stream.of(
            // The caller, the organization, and people or groups named as actors or audiences.
            Stream.of("organizationId", "userId", "actorId", "actorUserId", "callerUserId", "createdBy",
                    "grantedByUserId", "onBehalfOfUserId", "requestedBy", "requesterId", "reviewerId",
                    "submittedByUserId", "submitterId", "submitterUserId", "groupId", "appliesToGroupIds",
                    "appliesToUserIds", "revealToGroupIds", "revealToUserIds"),
            // Children of the datasourceId in the same call; each service refuses a child of
            // another datasource (policy, budget, tag, replica, discovery finding).
            Stream.of("policyId", "budgetId", "tagId", "replicaId", "id", "findingIds"),
            // Org-level configuration a datasource points at, not datasource-scoped data.
            Stream.of("aiConfigId", "reviewPlanId", "customDriverId", "accessGrantRequestId"),
            // API connectors, not datasources.
            Stream.of("apiConnectorId", "connectorId"),
            // A query excluded from a lookup that is already scoped by the datasource it names.
            Stream.of("excludeQueryId", "excludingQueryId"),
            // A schema change set spans its pipeline's whole ladder; what a promotion call touches is
            // named by its environmentId or promotionId.
            Stream.of("changeSetId"))
            .flatMap(names -> names)
            .collect(Collectors.toUnmodifiableSet());

    private static final Map<Class<?>, Map<String, Rule>> RULES = new LinkedHashMap<>();
    private static final Map<Class<?>, Map<String, ReferenceKind>> PARAMETER_NAMES = new HashMap<>();
    private static final Map<Class<?>, Map<String, ReferenceKind>> COMPONENT_NAMES = new HashMap<>();

    static {
        guard(DatasourceAdminService.class, Map.of("id", ReferenceKind.DATASOURCE), Map.of(),
                checked("listForAdmin", "listForUser", "getForAdmin", "getForUser", "isVisibleToUser",
                        "create", "update", "deactivate", "test", "testReplica", "introspectSchema",
                        "introspectSchemaForSystem", "listPermissions", "grantPermission",
                        "listGroupPermissions", "grantGroupPermission"),
                // Taking access away must work from any network.
                exempt("revokePermission", "revokeGroupPermission"));
        guard(DatasourceLookupService.class, Map.of(), Map.of(),
                // The connection descriptor every execution path resolves.
                checked("findById"),
                // Names for views, org-wide integrity checks (AI config in use), and the guard's
                // own lookups; the user-facing reads are guarded at their own services.
                exempt("findRef", "findActiveRefsByOrganization", "findRefsByAiConfigId",
                        "countsByAiConfigIds", "findActiveAiAnalysisAiConfigIdsByOrganization",
                        "findByCredentialReference", "findScope", "findScopesByOrganization"));
        guard(DatasourceUserPermissionLookupService.class, Map.of(), Map.of(),
                checked("findFor", "findDirectFor", "findContributions", "findContributionsForDatasource",
                        "findBreakGlassContributionsForOrganization", "findBreakGlassEligible"),
                // Pure merge of contributions that were read through the guarded methods.
                exempt("mergeContributions"));
        guard(QueryRequestLookupService.class, Map.of("parentId", ReferenceKind.QUERY_REQUEST), Map.of(),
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
                        "findScheduledDueIds", "findRecurringDueIds", "findStrandedExecutionIds"));
        guard(QueryResultPersistenceService.class, Map.of(), Map.of(), checked("save", "find"));
        for (var policyService : List.of(MaskingPolicyAdminService.class, RowSecurityPolicyAdminService.class,
                ExportPolicyAdminService.class, RowLimitPolicyAdminService.class, DataBudgetAdminService.class)) {
            guard(policyService, Map.of(), Map.of(), checked("listForDatasource", "create", "update", "delete"));
        }
        guard(DataClassificationAdminService.class, Map.of(), Map.of(),
                checked("listForDatasource", "create", "delete", "previewDerivation", "listForOrganization"));
        guard(DatasourceReviewerService.class, Map.of(), Map.of(),
                checked("listForDatasource", "add"),
                // Taking a reviewer assignment away must work from any network.
                exempt("remove"));
        guard(QuerySnapshotService.class, Map.of(), Map.of(),
                checked("recordOnExecution", "find"),
                // Signed compliance reports.
                rule(Rule.COMPLETE_OR_REFUSE, "findForPeriod"));
        guard(RequestGroupService.class, Map.of("id", ReferenceKind.REQUEST_GROUP), Map.of(),
                checked("createDraft", "updateDraft", "submit", "get", "getDetail", "deleteDraft",
                        "cancel", "execute"),
                rule(Rule.LIST_FILTER, "list"));
        guard(GroupReviewService.class, Map.of(), Map.of(), checked("listPending", "approve", "reject"));
        var policyId = Map.of("policyId", ReferenceKind.RETENTION_POLICY);
        guard(RetentionPolicyService.class, policyId, policyId,
                checked("create", "update", "get", "list", "delete", "preview"));
        var requestId = Map.of("requestId", ReferenceKind.ERASURE_REQUEST);
        guard(ErasureRequestService.class, requestId, Map.of(), checked("submit", "listMine", "get", "cancel"));
        guard(ErasureReviewService.class, requestId, Map.of(), checked("listPending", "approve", "reject"));
        var accessRequestId = Map.of("accessRequestId", ReferenceKind.ACCESS_REQUEST);
        guard(AccessRequestService.class, accessRequestId, Map.of(),
                checked("submit", "listMine", "cancel", "listRequestableDatasources",
                        "introspectRequestableDatasourceSchema"),
                // API connectors, not datasources.
                exempt("listRequestableConnectors", "listRequestableConnectorOperations"));
        guard(DiscoveryFindingService.class, Map.of(), Map.of(), checked("find", "decide"));
        guard(BreakGlassAdminService.class, Map.of("eventId", ReferenceKind.BREAK_GLASS_EVENT), Map.of(),
                checked("list", "get", "acknowledge"));
        guard(SchemaDriftService.class,
                Map.of("environmentId", ReferenceKind.DEPLOYMENT_ENVIRONMENT,
                        "findingId", ReferenceKind.SCHEMA_DRIFT_FINDING), Map.of(),
                // Narrowed to the scans and findings of datasources the zone reaches.
                rule(Rule.LIST_FILTER, "listScans", "listFindings"),
                checked("scanNow", "acknowledge"));
        guard(SchemaChangePromotionService.class, Map.of("promotionId", ReferenceKind.SCHEMA_CHANGE_PROMOTION),
                Map.of("environmentId", ReferenceKind.DEPLOYMENT_ENVIRONMENT),
                checked("promote", "get", "listForChangeSet", "cancel"));
        guard(AccessReviewService.class, accessRequestId, Map.of(),
                checked("listPendingForReviewer", "approve", "reject"),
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

    @SafeVarargs
    private static void guard(Class<?> type, Map<String, ReferenceKind> parameterNames,
                              Map<String, ReferenceKind> componentNames, Map<String, Rule>... rules) {
        var merged = new HashMap<String, Rule>();
        Arrays.stream(rules).forEach(merged::putAll);
        RULES.put(type, Map.copyOf(merged));
        PARAMETER_NAMES.put(type, parameterNames);
        COMPONENT_NAMES.put(type, componentNames);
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
