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
import com.bablsoft.accessflow.lifecycle.api.ErasureRequestService;
import com.bablsoft.accessflow.lifecycle.api.ErasureReviewService;
import com.bablsoft.accessflow.lifecycle.api.RetentionPolicyService;
import com.bablsoft.accessflow.requestgroups.api.GroupReviewService;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupService;
import com.bablsoft.accessflow.workflow.api.QuerySnapshotService;

import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Every method of every guarded service, and what the guard does with it. A method missing here
 * makes the guard refuse the call, so a method added to a guarded interface fails closed until it
 * is classified ({@code NetworkZoneRulesTest} fails the build first).
 */
final class NetworkZoneRules {

    enum Rule {
        /** Deny on any out-of-zone reference in the arguments, and filter the result. */
        CHECKED,
        /** Rewrite the {@code QueryListFilter} argument to the datasources the zone reaches. */
        QUERY_LIST_FILTER,
        /** Pass the datasources the zone reaches into the reviewer queue query. */
        PENDING_FOR_REVIEWER,
        /** Not guarded, for the reason given in the table. */
        EXEMPT
    }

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
                rule(Rule.QUERY_LIST_FILTER, "findForOrganization", "countForOrganization",
                        "streamForOrganization", "streamCorpusForOrganization"),
                rule(Rule.PENDING_FOR_REVIEWER, "findPendingForReviewer"),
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
                checked("recordOnExecution", "find", "findForPeriod"));
        guard(RequestGroupService.class, Map.of("id", ReferenceKind.REQUEST_GROUP), Map.of(),
                checked("createDraft", "updateDraft", "submit", "list", "get", "getDetail", "deleteDraft",
                        "cancel", "execute"));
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

    static Rule rule(Class<?> type, String methodName) {
        var rules = RULES.get(type);
        return rules == null ? null : rules.get(methodName);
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
