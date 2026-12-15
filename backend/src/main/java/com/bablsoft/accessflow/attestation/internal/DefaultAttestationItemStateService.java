package com.bablsoft.accessflow.attestation.internal;

import com.bablsoft.accessflow.apigov.api.ApiConnectorAdminService;
import com.bablsoft.accessflow.apigov.api.ApiConnectorPermissionLookupService;
import com.bablsoft.accessflow.attestation.api.AttestationItemCloseReason;
import com.bablsoft.accessflow.attestation.api.AttestationItemDecision;
import com.bablsoft.accessflow.attestation.api.AttestationItemNotFoundException;
import com.bablsoft.accessflow.attestation.api.AttestationReviewService.ItemDecisionOutcome;
import com.bablsoft.accessflow.attestation.internal.persistence.entity.AttestationItemEntity;
import com.bablsoft.accessflow.attestation.internal.persistence.repo.AttestationItemRepository;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionLookupService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
class DefaultAttestationItemStateService implements AttestationItemStateService {

    private final AttestationItemRepository itemRepository;
    private final DatasourceAdminService datasourceAdminService;
    private final DatasourceUserPermissionLookupService datasourceUserPermissionLookupService;
    private final ApiConnectorAdminService apiConnectorAdminService;
    private final ApiConnectorPermissionLookupService apiConnectorPermissionLookupService;

    @Override
    @Transactional
    public ItemDecisionOutcome certify(UUID itemId, UUID reviewerId, String comment,
                                       AttestationItemCloseReason reason) {
        var item = lockOrThrow(itemId);
        if (item.getDecision() != AttestationItemDecision.PENDING) {
            return replay(item);
        }
        applyDecision(item, AttestationItemDecision.CERTIFIED, reviewerId, comment, reason);
        return new ItemDecisionOutcome(itemId, AttestationItemDecision.CERTIFIED, false);
    }

    @Override
    @Transactional
    public ItemDecisionOutcome revoke(UUID itemId, UUID reviewerId, String comment,
                                      AttestationItemCloseReason reason) {
        var item = lockOrThrow(itemId);
        if (item.getDecision() != AttestationItemDecision.PENDING) {
            return replay(item);
        }
        revokeUnderlyingPermission(item);
        applyDecision(item, AttestationItemDecision.REVOKED, reviewerId, comment, reason);
        return new ItemDecisionOutcome(itemId, AttestationItemDecision.REVOKED, false);
    }

    private void revokeUnderlyingPermission(AttestationItemEntity item) {
        if (item.getConnectorId() != null) {
            revokeConnectorPermission(item);
            return;
        }
        revokeDatasourcePermission(item);
    }

    /**
     * Checks for the attested grant before revoking it, rather than catching core's not-found
     * exception: {@code revokePermission} is transactional and joins this transaction, so an
     * exception thrown inside it marks the whole transaction rollback-only even when caught here —
     * the decision (and, in {@code closeCampaign}, every other auto-default) would then fail to
     * commit. A grant revoked out-of-band, replaced by a new row, or gone with its deleted
     * datasource means the attested access no longer exists, so the REVOKED decision stands.
     */
    private void revokeDatasourcePermission(AttestationItemEntity item) {
        boolean live = datasourceUserPermissionLookupService
                .findDirectFor(item.getSubjectUserId(), item.getDatasourceId())
                .filter(p -> p.id().equals(item.getPermissionId()))
                .isPresent();
        if (!live) {
            log.warn("Permission {} for attestation item {} already absent during revoke",
                    item.getPermissionId(), item.getId());
            return;
        }
        datasourceAdminService.revokePermission(item.getDatasourceId(), item.getOrganizationId(),
                item.getPermissionId());
    }

    /**
     * Checks for the attested grant before revoking it, rather than catching apigov's not-found
     * exceptions: {@code revokePermission} is transactional and joins this transaction, so an
     * exception thrown inside it marks the whole transaction rollback-only even when caught here —
     * the decision (and, in {@code closeCampaign}, every other auto-default) would then fail to
     * commit. A grant revoked out-of-band, or gone with its deleted connector (grants cascade), means
     * the access no longer exists, so the REVOKED decision stands.
     */
    private void revokeConnectorPermission(AttestationItemEntity item) {
        boolean live = apiConnectorPermissionLookupService
                .findDirectFor(item.getConnectorId(), item.getSubjectUserId())
                .filter(p -> p.id().equals(item.getPermissionId()))
                .isPresent();
        if (!live) {
            log.warn("Connector permission {} for attestation item {} already absent during revoke",
                    item.getPermissionId(), item.getId());
            return;
        }
        apiConnectorAdminService.revokePermission(item.getConnectorId(), item.getOrganizationId(),
                item.getPermissionId());
    }

    private void applyDecision(AttestationItemEntity item, AttestationItemDecision decision,
                               UUID reviewerId, String comment, AttestationItemCloseReason reason) {
        item.setDecision(decision);
        item.setCloseReason(reason);
        item.setDecidedBy(reviewerId);
        item.setDecidedAt(Instant.now());
        item.setDecisionComment(comment);
        itemRepository.save(item);
    }

    private static ItemDecisionOutcome replay(AttestationItemEntity item) {
        return new ItemDecisionOutcome(item.getId(), item.getDecision(), true);
    }

    private AttestationItemEntity lockOrThrow(UUID itemId) {
        return itemRepository.findByIdForUpdate(itemId)
                .orElseThrow(() -> new AttestationItemNotFoundException(itemId));
    }
}
