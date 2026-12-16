package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiConnectorNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiRoutingAction;
import com.bablsoft.accessflow.apigov.api.ApiRoutingConditions;
import com.bablsoft.accessflow.apigov.api.ApiRoutingPolicyConcurrentUpdateException;
import com.bablsoft.accessflow.apigov.api.ApiRoutingPolicyNotFoundException;
import com.bablsoft.accessflow.apigov.api.CreateApiRoutingPolicyCommand;
import com.bablsoft.accessflow.apigov.api.IllegalApiRoutingPolicyException;
import com.bablsoft.accessflow.apigov.api.UpdateApiRoutingPolicyCommand;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRoutingPolicyEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiRoutingPolicyRepository;
import com.bablsoft.accessflow.apigov.internal.routing.ApiRoutingConditionCodec;
import com.bablsoft.accessflow.core.api.RiskLevel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.MessageSource;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultApiRoutingPolicyServiceTest {

    @Mock private ApiRoutingPolicyRepository routingPolicyRepository;
    @Mock private ApiConnectorRepository connectorRepository;
    @Mock private MessageSource messageSource;

    private DefaultApiRoutingPolicyService service;

    private final UUID orgId = UUID.randomUUID();
    private final UUID connectorId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new DefaultApiRoutingPolicyService(routingPolicyRepository, connectorRepository,
                new ApiRoutingConditionCodec(JsonMapper.builder().build()), messageSource);
        lenient().when(messageSource.getMessage(any(String.class), any(), any()))
                .thenAnswer(i -> i.getArgument(0));
        lenient().when(routingPolicyRepository.saveAndFlush(any(ApiRoutingPolicyEntity.class)))
                .thenAnswer(i -> i.getArgument(0));
    }

    private void connectorExists() {
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId))
                .thenReturn(Optional.of(new ApiConnectorEntity()));
    }

    private ApiRoutingPolicyEntity stored(UUID connector, String conditions, int priority) {
        var entity = new ApiRoutingPolicyEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(orgId);
        entity.setConnectorId(connector);
        entity.setName("policy-" + priority);
        entity.setConditions(conditions);
        entity.setAction(ApiRoutingAction.AUTO_REJECT);
        entity.setPriority(priority);
        return entity;
    }

    private ApiRoutingPolicyEntity persisted(ApiRoutingPolicyEntity entity) {
        when(routingPolicyRepository.findByIdAndOrganizationId(entity.getId(), orgId))
                .thenReturn(Optional.of(entity));
        return entity;
    }

    private ApiRoutingPolicyEntity saved() {
        var captor = ArgumentCaptor.forClass(ApiRoutingPolicyEntity.class);
        verify(routingPolicyRepository).saveAndFlush(captor.capture());
        return captor.getValue();
    }

    @Test
    void listWithoutConnectorReturnsEveryPolicy() {
        when(routingPolicyRepository.findByOrganizationIdOrderByPriorityAscCreatedAtAscIdAsc(orgId))
                .thenReturn(List.of(stored(null, "{}", 1), stored(UUID.randomUUID(), "{}", 2)));

        assertThat(service.list(orgId, null)).hasSize(2);
        verify(connectorRepository, never()).findByIdAndOrganizationId(any(), any());
    }

    @Test
    void listForConnectorKeepsItsPoliciesAndTheOrgWideOnes() {
        connectorExists();
        when(routingPolicyRepository.findByOrganizationIdOrderByPriorityAscCreatedAtAscIdAsc(orgId))
                .thenReturn(List.of(stored(null, "{}", 1), stored(UUID.randomUUID(), "{}", 2),
                        stored(connectorId, "{}", 3)));

        var views = service.list(orgId, connectorId);

        assertThat(views).extracting(view -> view.priority()).containsExactly(1, 3);
    }

    @Test
    void listForAForeignConnectorIsNotFound() {
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.list(orgId, connectorId))
                .isInstanceOf(ApiConnectorNotFoundException.class);
    }

    @Test
    void getReturnsTheViewWithUnknownKeys() {
        var entity = persisted(stored(connectorId, "{\"wirte\":true,\"minRiskLevel\":\"HIGH\"}", 5));

        var view = service.get(entity.getId(), orgId);

        assertThat(view.unknownConditionKeys()).containsExactly("wirte");
        assertThat(view.conditions().minRiskLevel()).isEqualTo(RiskLevel.HIGH);
        assertThat(view.connectorId()).isEqualTo(connectorId);
        assertThat(view.organizationId()).isEqualTo(orgId);
    }

    @Test
    void getOfAForeignPolicyIsNotFound() {
        var id = UUID.randomUUID();
        when(routingPolicyRepository.findByIdAndOrganizationId(id, orgId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.get(id, orgId))
                .isInstanceOf(ApiRoutingPolicyNotFoundException.class);
    }

    @Test
    void createPersistsTheStoredConditionKeysAndUpperCasesVerbs() {
        connectorExists();
        var command = new CreateApiRoutingPolicyCommand(connectorId, "Stop on budget",
                new ApiRoutingConditions(true, List.of("post"), List.of("createInvoice"), RiskLevel.HIGH,
                        true, 80),
                ApiRoutingAction.AUTO_REJECT, null, 10, true);

        var view = service.create(orgId, command);

        var entity = saved();
        assertThat(entity.getOrganizationId()).isEqualTo(orgId);
        assertThat(entity.getConnectorId()).isEqualTo(connectorId);
        assertThat(entity.getConditions()).contains("\"verbs\":[\"POST\"]")
                .contains("\"minRiskLevel\":\"HIGH\"").contains("\"budgetExhausted\":true")
                .contains("\"minBudgetUsedPercent\":80");
        assertThat(view.conditions().verbs()).containsExactly("POST");
        assertThat(view.priority()).isEqualTo(10);
    }

    @Test
    void createOrgWideSkipsTheConnectorLookup() {
        service.create(orgId, new CreateApiRoutingPolicyCommand(null, "All", null,
                ApiRoutingAction.AUTO_APPROVE, null, 100, false));

        var entity = saved();
        assertThat(entity.getConnectorId()).isNull();
        assertThat(entity.getConditions()).isEqualTo("{}");
        assertThat(entity.isEnabled()).isFalse();
        verify(connectorRepository, never()).findByIdAndOrganizationId(any(), any());
    }

    @Test
    void createForAForeignConnectorIsNotFound() {
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.create(orgId, new CreateApiRoutingPolicyCommand(connectorId, "x",
                ApiRoutingConditions.NONE, ApiRoutingAction.AUTO_APPROVE, null, 1, true)))
                .isInstanceOf(ApiConnectorNotFoundException.class);
        verify(routingPolicyRepository, never()).saveAndFlush(any());
    }

    @ParameterizedTest
    @EnumSource(value = ApiRoutingAction.class, names = {"REQUIRE_APPROVALS", "ESCALATE"})
    void reviewActionsNeedAnApprovalCount(ApiRoutingAction action) {
        assertThatThrownBy(() -> service.create(orgId, new CreateApiRoutingPolicyCommand(null, "x",
                ApiRoutingConditions.NONE, action, null, 1, true)))
                .isInstanceOf(IllegalApiRoutingPolicyException.class)
                .hasMessage("error.api_routing_policy_approvals_required");
        assertThatThrownBy(() -> service.create(orgId, new CreateApiRoutingPolicyCommand(null, "x",
                ApiRoutingConditions.NONE, action, 0, 1, true)))
                .isInstanceOf(IllegalApiRoutingPolicyException.class);
    }

    @ParameterizedTest
    @EnumSource(value = ApiRoutingAction.class, names = {"REQUIRE_APPROVALS", "ESCALATE"})
    void reviewActionsKeepTheirApprovalCount(ApiRoutingAction action) {
        service.create(orgId, new CreateApiRoutingPolicyCommand(null, "x", ApiRoutingConditions.NONE,
                action, 2, 1, true));

        assertThat(saved().getRequiredApprovals()).isEqualTo(2);
    }

    @ParameterizedTest
    @EnumSource(value = ApiRoutingAction.class, names = {"AUTO_APPROVE", "AUTO_REJECT"})
    void autoActionsDropTheApprovalCount(ApiRoutingAction action) {
        service.create(orgId, new CreateApiRoutingPolicyCommand(null, "x", ApiRoutingConditions.NONE,
                action, 3, 1, true));

        assertThat(saved().getRequiredApprovals()).isNull();
    }

    @Test
    void anUnknownVerbIsRefused() {
        assertThatThrownBy(() -> service.create(orgId, new CreateApiRoutingPolicyCommand(null, "x",
                new ApiRoutingConditions(null, List.of("GET", "FETCH"), null, null, null, null),
                ApiRoutingAction.AUTO_APPROVE, null, 1, true)))
                .isInstanceOf(IllegalApiRoutingPolicyException.class)
                .hasMessage("error.api_routing_policy_invalid_verb");
        verify(routingPolicyRepository, never()).saveAndFlush(any());
    }

    @Test
    void updateReplacesEveryField() {
        connectorExists();
        var entity = persisted(stored(null, "{\"write\":true}", 5));
        entity.setRequiredApprovals(4);

        var view = service.update(entity.getId(), orgId, new UpdateApiRoutingPolicyCommand(connectorId,
                "renamed", null, ApiRoutingAction.REQUIRE_APPROVALS, 2, 7, false, 0));

        assertThat(entity.getConnectorId()).isEqualTo(connectorId);
        assertThat(entity.getName()).isEqualTo("renamed");
        assertThat(entity.getConditions()).isEqualTo("{}");
        assertThat(entity.getAction()).isEqualTo(ApiRoutingAction.REQUIRE_APPROVALS);
        assertThat(entity.getRequiredApprovals()).isEqualTo(2);
        assertThat(entity.getPriority()).isEqualTo(7);
        assertThat(entity.isEnabled()).isFalse();
        assertThat(view.name()).isEqualTo("renamed");
    }

    @Test
    void updateWithANullConnectorMakesThePolicyOrgWide() {
        var entity = persisted(stored(connectorId, "{}", 5));

        service.update(entity.getId(), orgId, new UpdateApiRoutingPolicyCommand(null, "x",
                ApiRoutingConditions.NONE, ApiRoutingAction.AUTO_REJECT, null, 5, true, 0));

        assertThat(entity.getConnectorId()).isNull();
    }

    @Test
    void updateWithAStaleVersionIsAConflictAndChangesNothing() {
        var entity = persisted(stored(null, "{}", 5));

        assertThatThrownBy(() -> service.update(entity.getId(), orgId,
                new UpdateApiRoutingPolicyCommand(null, "renamed", ApiRoutingConditions.NONE,
                        ApiRoutingAction.AUTO_REJECT, null, 5, true, 3)))
                .isInstanceOf(ApiRoutingPolicyConcurrentUpdateException.class);
        assertThat(entity.getName()).isEqualTo("policy-5");
        verify(routingPolicyRepository, never()).saveAndFlush(any());
    }

    @Test
    void aLostOptimisticLockRaceIsTheSameConflict() {
        var entity = persisted(stored(null, "{}", 5));
        when(routingPolicyRepository.saveAndFlush(entity))
                .thenThrow(new ObjectOptimisticLockingFailureException(ApiRoutingPolicyEntity.class,
                        entity.getId()));

        assertThatThrownBy(() -> service.update(entity.getId(), orgId,
                new UpdateApiRoutingPolicyCommand(null, "x", ApiRoutingConditions.NONE,
                        ApiRoutingAction.AUTO_REJECT, null, 5, true, 0)))
                .isInstanceOf(ApiRoutingPolicyConcurrentUpdateException.class);
    }

    @Test
    void updateValidatesBeforeTouchingTheEntity() {
        var entity = persisted(stored(null, "{}", 5));

        assertThatThrownBy(() -> service.update(entity.getId(), orgId,
                new UpdateApiRoutingPolicyCommand(null, "renamed", ApiRoutingConditions.NONE,
                        ApiRoutingAction.ESCALATE, null, 5, true, 0)))
                .isInstanceOf(IllegalApiRoutingPolicyException.class);
        assertThat(entity.getName()).isEqualTo("policy-5");
    }

    @Test
    void updateOfAForeignPolicyIsNotFound() {
        var id = UUID.randomUUID();
        when(routingPolicyRepository.findByIdAndOrganizationId(id, orgId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.update(id, orgId, new UpdateApiRoutingPolicyCommand(null, "x",
                ApiRoutingConditions.NONE, ApiRoutingAction.AUTO_REJECT, null, 5, true, 0)))
                .isInstanceOf(ApiRoutingPolicyNotFoundException.class);
    }

    @Test
    void deleteRemovesThePolicyAndReturnsWhatItWas() {
        var entity = persisted(stored(connectorId, "{}", 5));

        var view = service.delete(entity.getId(), orgId);

        verify(routingPolicyRepository).delete(entity);
        assertThat(view.id()).isEqualTo(entity.getId());
        assertThat(view.name()).isEqualTo("policy-5");
    }

    @Test
    void aDeleteThatLosesToAConcurrentSaveIsAConflict() {
        var entity = persisted(stored(null, "{}", 5));
        org.mockito.Mockito.doThrow(new ObjectOptimisticLockingFailureException(
                ApiRoutingPolicyEntity.class, entity.getId())).when(routingPolicyRepository).flush();

        assertThatThrownBy(() -> service.delete(entity.getId(), orgId))
                .isInstanceOf(ApiRoutingPolicyConcurrentUpdateException.class);
    }

    @Test
    void traceIsAnAcceptedVerb() {
        service.create(orgId, new CreateApiRoutingPolicyCommand(null, "x",
                new ApiRoutingConditions(null, List.of("trace"), null, null, null, null),
                ApiRoutingAction.AUTO_REJECT, null, 1, true));

        assertThat(saved().getConditions()).contains("\"verbs\":[\"TRACE\"]");
    }

    @Test
    void deleteOfAForeignPolicyIsNotFound() {
        var id = UUID.randomUUID();
        when(routingPolicyRepository.findByIdAndOrganizationId(id, orgId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.delete(id, orgId))
                .isInstanceOf(ApiRoutingPolicyNotFoundException.class);
        verify(routingPolicyRepository, never()).delete(any(ApiRoutingPolicyEntity.class));
    }
}
