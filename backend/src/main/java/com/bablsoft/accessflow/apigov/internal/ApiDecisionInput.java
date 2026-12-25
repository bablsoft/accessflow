package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiOperation;
import com.bablsoft.accessflow.core.api.AiOutcome;
import com.bablsoft.accessflow.core.api.RiskLevel;

import java.util.List;
import java.util.UUID;

/**
 * Everything {@link ApiDecisionEvaluator} needs about one API call, real or hypothetical (issue
 * AF-967).
 *
 * <p>An explicit record rather than the request entity: the live path builds it from a persisted row
 * and the simulator builds it from a lookup view, and neither should have to fake the other's shape.
 * The connector fields are the governance-relevant ones only. {@code budgetUsedPercent} is the
 * connector's month-to-date spend against its budget (#973), null when unbudgeted or unpriced.
 * {@code namesNoCatalogOperation} is {@link #namesNoCatalogOperation(String, List)} for the call.
 */
record ApiDecisionInput(UUID organizationId, UUID connectorId, UUID reviewPlanId,
                        boolean requireReviewReads, boolean requireReviewWrites,
                        String verb, boolean write, String operationId, boolean namesNoCatalogOperation,
                        AiOutcome aiOutcome, RiskLevel riskLevel, Integer budgetUsedPercent) {

    /**
     * True when the connector has an operation catalog and the call names no operation in it. Such a
     * call was compared with nothing, so nothing may approve it without a human. False on a connector
     * with no catalog, where every call is like that and its review settings are all there is.
     */
    static boolean namesNoCatalogOperation(String operationId, List<ApiOperation> catalog) {
        return !catalog.isEmpty() && (operationId == null || operationId.isBlank()
                || catalog.stream().noneMatch(operation -> operationId.equals(operation.operationId())));
    }
}
