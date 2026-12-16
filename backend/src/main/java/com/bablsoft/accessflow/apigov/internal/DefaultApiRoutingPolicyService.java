package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiConnectorNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiRoutingAction;
import com.bablsoft.accessflow.apigov.api.ApiRoutingConditions;
import com.bablsoft.accessflow.apigov.api.ApiRoutingPolicyConcurrentUpdateException;
import com.bablsoft.accessflow.apigov.api.ApiRoutingPolicyNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiRoutingPolicyService;
import com.bablsoft.accessflow.apigov.api.ApiRoutingPolicyView;
import com.bablsoft.accessflow.apigov.api.CreateApiRoutingPolicyCommand;
import com.bablsoft.accessflow.apigov.api.IllegalApiRoutingPolicyException;
import com.bablsoft.accessflow.apigov.api.UpdateApiRoutingPolicyCommand;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRoutingPolicyEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiRoutingPolicyRepository;
import com.bablsoft.accessflow.apigov.internal.routing.ApiRoutingConditionCodec;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Admin CRUD over API routing policies (#1330). Validation happens here, at write time, because the
 * engine reads conditions leniently: a policy it cannot understand must be refused when it is
 * saved, not discovered when it routes a call the wrong way.
 */
@Service
@RequiredArgsConstructor
class DefaultApiRoutingPolicyService implements ApiRoutingPolicyService {

    private static final Set<String> HTTP_VERBS =
            Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS", "TRACE");

    private final ApiRoutingPolicyRepository routingPolicyRepository;
    private final ApiConnectorRepository connectorRepository;
    private final ApiRoutingConditionCodec conditionCodec;
    private final MessageSource messageSource;

    @Override
    @Transactional(readOnly = true)
    public List<ApiRoutingPolicyView> list(UUID organizationId, UUID connectorId) {
        requireConnectorInOrg(connectorId, organizationId);
        return routingPolicyRepository
                .findByOrganizationIdOrderByPriorityAscCreatedAtAscIdAsc(organizationId).stream()
                .filter(policy -> connectorId == null || policy.getConnectorId() == null
                        || policy.getConnectorId().equals(connectorId))
                .map(this::toView)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public ApiRoutingPolicyView get(UUID id, UUID organizationId) {
        return toView(require(id, organizationId));
    }

    @Override
    @Transactional
    public ApiRoutingPolicyView create(UUID organizationId, CreateApiRoutingPolicyCommand command) {
        validateAction(command.action(), command.requiredApprovals());
        var conditions = normalized(command.conditions());
        requireConnectorInOrg(command.connectorId(), organizationId);

        var entity = new ApiRoutingPolicyEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(organizationId);
        entity.setConnectorId(command.connectorId());
        entity.setName(command.name());
        entity.setConditions(conditionCodec.toJson(conditions));
        entity.setAction(command.action());
        entity.setRequiredApprovals(normalizedApprovals(command.action(), command.requiredApprovals()));
        entity.setPriority(command.priority());
        entity.setEnabled(command.enabled());
        return toView(routingPolicyRepository.saveAndFlush(entity));
    }

    @Override
    @Transactional
    public ApiRoutingPolicyView update(UUID id, UUID organizationId,
                                       UpdateApiRoutingPolicyCommand command) {
        var entity = require(id, organizationId);
        if (entity.getVersion() != command.version()) {
            throw new ApiRoutingPolicyConcurrentUpdateException(id);
        }
        validateAction(command.action(), command.requiredApprovals());
        var conditions = normalized(command.conditions());
        requireConnectorInOrg(command.connectorId(), organizationId);

        entity.setConnectorId(command.connectorId());
        entity.setName(command.name());
        entity.setConditions(conditionCodec.toJson(conditions));
        entity.setAction(command.action());
        entity.setRequiredApprovals(normalizedApprovals(command.action(), command.requiredApprovals()));
        entity.setPriority(command.priority());
        entity.setEnabled(command.enabled());
        try {
            return toView(routingPolicyRepository.saveAndFlush(entity));
        } catch (OptimisticLockingFailureException ex) {
            // Two saves that both passed the version check above; the loser lands here.
            throw new ApiRoutingPolicyConcurrentUpdateException(id);
        }
    }

    @Override
    @Transactional
    public ApiRoutingPolicyView delete(UUID id, UUID organizationId) {
        var entity = require(id, organizationId);
        var view = toView(entity);
        try {
            routingPolicyRepository.delete(entity);
            routingPolicyRepository.flush();
        } catch (OptimisticLockingFailureException ex) {
            // Lost to a concurrent save: the caller is deleting a policy it has not seen.
            throw new ApiRoutingPolicyConcurrentUpdateException(id);
        }
        return view;
    }

    private ApiRoutingPolicyEntity require(UUID id, UUID organizationId) {
        return routingPolicyRepository.findByIdAndOrganizationId(id, organizationId)
                .orElseThrow(() -> new ApiRoutingPolicyNotFoundException(id));
    }

    private void requireConnectorInOrg(UUID connectorId, UUID organizationId) {
        if (connectorId == null) {
            return;
        }
        connectorRepository.findByIdAndOrganizationId(connectorId, organizationId)
                .orElseThrow(() -> new ApiConnectorNotFoundException(connectorId));
    }

    private void validateAction(ApiRoutingAction action, Integer requiredApprovals) {
        boolean needsApprovals = action == ApiRoutingAction.REQUIRE_APPROVALS
                || action == ApiRoutingAction.ESCALATE;
        if (needsApprovals && (requiredApprovals == null || requiredApprovals < 1)) {
            throw new IllegalApiRoutingPolicyException(msg("error.api_routing_policy_approvals_required"));
        }
    }

    /**
     * Upper-cases the verbs and refuses anything but an HTTP verb (#1330 scoped {@code verbs} to
     * those). GraphQL, gRPC and SOAP calls carry protocol verbs the engine would match but this
     * list cannot name; policies reach them through {@code write} and {@code operations}.
     */
    private ApiRoutingConditions normalized(ApiRoutingConditions conditions) {
        if (conditions == null) {
            return ApiRoutingConditions.NONE;
        }
        var verbs = conditions.verbs().stream().map(verb -> verb.toUpperCase(Locale.ROOT)).toList();
        for (var verb : verbs) {
            if (!HTTP_VERBS.contains(verb)) {
                throw new IllegalApiRoutingPolicyException(
                        msg("error.api_routing_policy_invalid_verb", verb));
            }
        }
        return new ApiRoutingConditions(conditions.write(), verbs, conditions.operations(),
                conditions.minRiskLevel(), conditions.budgetExhausted(),
                conditions.minBudgetUsedPercent());
    }

    private static Integer normalizedApprovals(ApiRoutingAction action, Integer requiredApprovals) {
        return switch (action) {
            case REQUIRE_APPROVALS, ESCALATE -> requiredApprovals;
            case AUTO_APPROVE, AUTO_REJECT -> null;
        };
    }

    private ApiRoutingPolicyView toView(ApiRoutingPolicyEntity entity) {
        var decoded = conditionCodec.fromJson(entity.getConditions());
        return new ApiRoutingPolicyView(entity.getId(), entity.getOrganizationId(),
                entity.getConnectorId(), entity.getName(), decoded.conditions(), decoded.unknownKeys(),
                entity.getAction(), entity.getRequiredApprovals(), entity.getPriority(),
                entity.isEnabled(), entity.getCreatedAt(), entity.getUpdatedAt(), entity.getVersion());
    }

    private String msg(String key, Object... args) {
        return messageSource.getMessage(key, args, LocaleContextHolder.getLocale());
    }
}
