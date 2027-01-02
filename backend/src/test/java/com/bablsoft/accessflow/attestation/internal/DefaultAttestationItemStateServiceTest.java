package com.bablsoft.accessflow.attestation.internal;

import com.bablsoft.accessflow.apigov.api.ApiConnectorAdminService;
import com.bablsoft.accessflow.apigov.api.ApiConnectorPermissionLookupService;
import com.bablsoft.accessflow.apigov.api.ApiConnectorPermissionLookupService.ApiConnectorDirectPermissionView;

import com.bablsoft.accessflow.attestation.api.AttestationItemCloseReason;
import com.bablsoft.accessflow.attestation.api.AttestationItemDecision;
import com.bablsoft.accessflow.attestation.api.AttestationItemNotFoundException;
import com.bablsoft.accessflow.attestation.internal.persistence.entity.AttestationItemEntity;
import com.bablsoft.accessflow.attestation.internal.persistence.repo.AttestationItemRepository;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionLookupService;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultAttestationItemStateServiceTest {

    @Mock AttestationItemRepository itemRepository;
    @Mock DatasourceAdminService datasourceAdminService;
    @Mock DatasourceUserPermissionLookupService datasourceUserPermissionLookupService;
    @Mock ApiConnectorAdminService apiConnectorAdminService;
    @Mock ApiConnectorPermissionLookupService apiConnectorPermissionLookupService;
    @InjectMocks DefaultAttestationItemStateService service;

    private final UUID itemId = UUID.randomUUID();
    private final UUID datasourceId = UUID.randomUUID();
    private final UUID connectorId = UUID.randomUUID();
    private final UUID subjectId = UUID.randomUUID();
    private final UUID orgId = UUID.randomUUID();
    private final UUID permissionId = UUID.randomUUID();
    private final UUID reviewerId = UUID.randomUUID();

    private AttestationItemEntity pendingItem() {
        var item = new AttestationItemEntity();
        item.setId(itemId);
        item.setOrganizationId(orgId);
        item.setDatasourceId(datasourceId);
        item.setPermissionId(permissionId);
        item.setSubjectUserId(subjectId);
        item.setDecision(AttestationItemDecision.PENDING);
        return item;
    }

    private DatasourceUserPermissionView directGrant(UUID id) {
        return new DatasourceUserPermissionView(id, subjectId, datasourceId, true, false, false,
                false, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                null, null);
    }

    @Test
    void certifyMarksItemCertified() {
        var item = pendingItem();
        when(itemRepository.findByIdForUpdate(itemId)).thenReturn(Optional.of(item));

        var outcome = service.certify(itemId, reviewerId, "ok",
                AttestationItemCloseReason.REVIEWER);

        assertThat(outcome.decision()).isEqualTo(AttestationItemDecision.CERTIFIED);
        assertThat(outcome.wasIdempotentReplay()).isFalse();
        assertThat(item.getDecision()).isEqualTo(AttestationItemDecision.CERTIFIED);
        assertThat(item.getDecidedBy()).isEqualTo(reviewerId);
        assertThat(item.getCloseReason()).isEqualTo(AttestationItemCloseReason.REVIEWER);
        verify(itemRepository).save(item);
    }

    @Test
    void certifyOnTerminalItemReplaysWithoutMutating() {
        var item = pendingItem();
        item.setDecision(AttestationItemDecision.REVOKED);
        when(itemRepository.findByIdForUpdate(itemId)).thenReturn(Optional.of(item));

        var outcome = service.certify(itemId, reviewerId, "ok",
                AttestationItemCloseReason.REVIEWER);

        assertThat(outcome.wasIdempotentReplay()).isTrue();
        assertThat(outcome.decision()).isEqualTo(AttestationItemDecision.REVOKED);
        verify(itemRepository, never()).save(any());
    }

    @Test
    void revokeRevokesLivePermissionAndMarksItemRevoked() {
        var item = pendingItem();
        when(itemRepository.findByIdForUpdate(itemId)).thenReturn(Optional.of(item));
        when(datasourceUserPermissionLookupService.findDirectFor(subjectId, datasourceId))
                .thenReturn(Optional.of(directGrant(permissionId)));

        var outcome = service.revoke(itemId, reviewerId, "gone",
                AttestationItemCloseReason.AUTO_DEFAULT_REVOKE);

        assertThat(outcome.decision()).isEqualTo(AttestationItemDecision.REVOKED);
        verify(datasourceAdminService).revokePermission(datasourceId, orgId, permissionId);
        assertThat(item.getDecision()).isEqualTo(AttestationItemDecision.REVOKED);
        assertThat(item.getCloseReason()).isEqualTo(AttestationItemCloseReason.AUTO_DEFAULT_REVOKE);
    }

    @Test
    void revokeSkipsAbsentPermissionWithoutCallingRevoke() {
        var item = pendingItem();
        when(itemRepository.findByIdForUpdate(itemId)).thenReturn(Optional.of(item));
        when(datasourceUserPermissionLookupService.findDirectFor(subjectId, datasourceId))
                .thenReturn(Optional.empty());

        var outcome = service.revoke(itemId, reviewerId, "gone",
                AttestationItemCloseReason.REVIEWER);

        assertThat(outcome.decision()).isEqualTo(AttestationItemDecision.REVOKED);
        assertThat(item.getDecision()).isEqualTo(AttestationItemDecision.REVOKED);
        verify(datasourceAdminService, never()).revokePermission(any(), any(), any());
        verify(itemRepository).save(item);
    }

    @Test
    void revokeLeavesAReplacementGrantAlone() {
        var item = pendingItem();
        when(itemRepository.findByIdForUpdate(itemId)).thenReturn(Optional.of(item));
        when(datasourceUserPermissionLookupService.findDirectFor(subjectId, datasourceId))
                .thenReturn(Optional.of(directGrant(UUID.randomUUID())));

        var outcome = service.revoke(itemId, reviewerId, "gone",
                AttestationItemCloseReason.REVIEWER);

        assertThat(outcome.decision()).isEqualTo(AttestationItemDecision.REVOKED);
        assertThat(item.getDecision()).isEqualTo(AttestationItemDecision.REVOKED);
        verify(datasourceAdminService, never()).revokePermission(any(), any(), any());
        verify(itemRepository).save(item);
    }

    @Test
    void missingItemThrows() {
        when(itemRepository.findByIdForUpdate(itemId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.certify(itemId, reviewerId, null,
                AttestationItemCloseReason.REVIEWER))
                .isInstanceOf(AttestationItemNotFoundException.class);
    }

    private AttestationItemEntity pendingConnectorItem() {
        var item = pendingItem();
        item.setDatasourceId(null);
        item.setConnectorId(connectorId);
        item.setSubjectUserId(subjectId);
        return item;
    }

    private void liveGrant(UUID id) {
        when(apiConnectorPermissionLookupService.findDirectFor(connectorId, subjectId))
                .thenReturn(Optional.of(new ApiConnectorDirectPermissionView(id, connectorId,
                        subjectId, List.of(), null)));
    }

    @Test
    void revokeOfAConnectorItemRevokesTheConnectorGrant() {
        var item = pendingConnectorItem();
        when(itemRepository.findByIdForUpdate(itemId)).thenReturn(Optional.of(item));
        liveGrant(permissionId);

        var outcome = service.revoke(itemId, reviewerId, "gone",
                AttestationItemCloseReason.REVIEWER);

        assertThat(outcome.decision()).isEqualTo(AttestationItemDecision.REVOKED);
        verify(apiConnectorAdminService).revokePermission(connectorId, orgId, permissionId);
        verify(datasourceAdminService, never()).revokePermission(any(), any(), any());
        verify(itemRepository).save(item);
    }

    /**
     * An absent grant must be detected before calling apigov, never by catching its exception: the
     * callee is transactional, so a thrown not-found would mark this transaction rollback-only.
     */
    @Test
    void revokeOfAConnectorItemSkipsTheCallWhenTheGrantIsAlreadyGone() {
        var item = pendingConnectorItem();
        when(itemRepository.findByIdForUpdate(itemId)).thenReturn(Optional.of(item));
        when(apiConnectorPermissionLookupService.findDirectFor(connectorId, subjectId))
                .thenReturn(Optional.empty());

        var outcome = service.revoke(itemId, reviewerId, null, AttestationItemCloseReason.REVIEWER);

        assertThat(outcome.decision()).isEqualTo(AttestationItemDecision.REVOKED);
        assertThat(item.getDecision()).isEqualTo(AttestationItemDecision.REVOKED);
        verify(apiConnectorAdminService, never()).revokePermission(any(), any(), any());
    }

    @Test
    void revokeOfAConnectorItemLeavesAReplacementGrantAlone() {
        var item = pendingConnectorItem();
        when(itemRepository.findByIdForUpdate(itemId)).thenReturn(Optional.of(item));
        liveGrant(UUID.randomUUID());

        var outcome = service.revoke(itemId, reviewerId, null,
                AttestationItemCloseReason.AUTO_DEFAULT_REVOKE);

        assertThat(outcome.decision()).isEqualTo(AttestationItemDecision.REVOKED);
        verify(apiConnectorAdminService, never()).revokePermission(any(), any(), any());
        verify(itemRepository).save(item);
    }
}
