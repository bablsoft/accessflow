package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.AiProviderType;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.QueryListFilter;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.SortOrder;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.core.internal.persistence.entity.AiAnalysisEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.ApprovalPredictionEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.QueryRequestEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.ReviewDecisionEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.AiAnalysisRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ApprovalPredictionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.QueryRequestRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ReviewDecisionRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultQueryRequestLookupServiceTest {

    private static final Sort NEWEST_FIRST_THEN_ID =
            Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("id"));

    @Mock QueryRequestRepository queryRequestRepository;
    @Mock AiAnalysisRepository aiAnalysisRepository;
    @Mock ReviewDecisionRepository reviewDecisionRepository;
    @Mock ApprovalPredictionRepository approvalPredictionRepository;
    @Mock com.bablsoft.accessflow.core.internal.persistence.repo.QueryEstimateRepository queryEstimateRepository;
    @InjectMocks DefaultQueryRequestLookupService service;

    @Test
    void findByIdMapsFields() {
        var queryId = UUID.randomUUID();
        var datasourceId = UUID.randomUUID();
        var organizationId = UUID.randomUUID();
        var userId = UUID.randomUUID();
        var entity = entityWith(queryId, datasourceId, organizationId, userId,
                "submitter@example.com", QueryStatus.PENDING_AI);

        when(queryRequestRepository.findById(queryId)).thenReturn(Optional.of(entity));

        var result = service.findById(queryId);

        assertThat(result).isPresent();
        var snapshot = result.get();
        assertThat(snapshot.id()).isEqualTo(queryId);
        assertThat(snapshot.datasourceId()).isEqualTo(datasourceId);
        assertThat(snapshot.organizationId()).isEqualTo(organizationId);
        assertThat(snapshot.submittedByUserId()).isEqualTo(userId);
        assertThat(snapshot.sqlText()).isEqualTo("SELECT 1");
        assertThat(snapshot.queryType()).isEqualTo(QueryType.SELECT);
        assertThat(snapshot.status()).isEqualTo(QueryStatus.PENDING_AI);
    }

    // #1398
    @Test
    void findByIdMapsTheExecutionStartedStamp() {
        var queryId = UUID.randomUUID();
        var entity = entityWith(queryId, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "submitter@example.com", QueryStatus.APPROVED);
        var startedAt = java.time.Instant.parse("2026-12-01T10:00:00Z");
        entity.setExecutionStartedAt(startedAt);
        when(queryRequestRepository.findById(queryId)).thenReturn(Optional.of(entity));

        assertThat(service.findById(queryId)).get()
                .extracting(com.bablsoft.accessflow.core.api.QueryRequestSnapshot::executionStartedAt)
                .isEqualTo(startedAt);
    }

    @Test
    void findStrandedExecutionIdsDelegatesToTheRepository() {
        var id = UUID.randomUUID();
        when(queryRequestRepository.findStrandedExecutionIds()).thenReturn(java.util.List.of(id));

        assertThat(service.findStrandedExecutionIds()).containsExactly(id);
    }

    @Test
    void findStrandedAnalysisIdsDelegatesToTheRepository() {
        var id = UUID.randomUUID();
        var cutoff = java.time.Instant.parse("2026-12-24T09:00:00Z");
        when(queryRequestRepository.findStrandedAnalysisIds(cutoff)).thenReturn(java.util.List.of(id));

        assertThat(service.findStrandedAnalysisIds(cutoff)).containsExactly(id);
    }

    @Test
    void findByIdReturnsEmptyWhenMissing() {
        var id = UUID.randomUUID();
        when(queryRequestRepository.findById(id)).thenReturn(Optional.empty());

        assertThat(service.findById(id)).isEmpty();
    }

    @Test
    void findPendingReviewReturnsViewWithoutAiAnalysisWhenAnalysisIdIsNull() {
        var queryId = UUID.randomUUID();
        var entity = entityWith(queryId, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "alice@example.com", QueryStatus.PENDING_REVIEW);
        // No AI analysis attached
        when(queryRequestRepository.findById(queryId)).thenReturn(Optional.of(entity));

        var result = service.findPendingReview(queryId);

        assertThat(result).isPresent();
        var view = result.get();
        assertThat(view.queryRequestId()).isEqualTo(queryId);
        assertThat(view.status()).isEqualTo(QueryStatus.PENDING_REVIEW);
        assertThat(view.aiAnalysisId()).isNull();
        assertThat(view.aiRiskLevel()).isNull();
        assertThat(view.aiRiskScore()).isNull();
        assertThat(view.aiSummary()).isNull();
        verifyNoInteractions(aiAnalysisRepository);
    }

    @Test
    void findPendingReviewIncludesAiAnalysisFieldsWhenLinked() {
        var queryId = UUID.randomUUID();
        var datasourceId = UUID.randomUUID();
        var organizationId = UUID.randomUUID();
        var userId = UUID.randomUUID();
        var entity = entityWith(queryId, datasourceId, organizationId, userId,
                "alice@example.com", QueryStatus.PENDING_REVIEW);
        var aiAnalysisId = UUID.randomUUID();
        entity.setAiAnalysisId(aiAnalysisId);
        var ai = new AiAnalysisEntity();
        ai.setId(aiAnalysisId);
        ai.setRiskLevel(RiskLevel.HIGH);
        ai.setRiskScore(85);
        ai.setSummary("DELETE without WHERE");

        when(queryRequestRepository.findById(queryId)).thenReturn(Optional.of(entity));
        when(aiAnalysisRepository.findById(aiAnalysisId)).thenReturn(Optional.of(ai));

        var view = service.findPendingReview(queryId).orElseThrow();

        assertThat(view.queryRequestId()).isEqualTo(queryId);
        assertThat(view.datasourceId()).isEqualTo(datasourceId);
        assertThat(view.datasourceName()).isEqualTo("ds");
        assertThat(view.organizationId()).isEqualTo(organizationId);
        assertThat(view.submittedByUserId()).isEqualTo(userId);
        assertThat(view.submittedByEmail()).isEqualTo("alice@example.com");
        assertThat(view.sqlText()).isEqualTo("SELECT 1");
        assertThat(view.queryType()).isEqualTo(QueryType.SELECT);
        assertThat(view.justification()).isEqualTo("ticket-42");
        assertThat(view.aiAnalysisId()).isEqualTo(aiAnalysisId);
        assertThat(view.aiRiskLevel()).isEqualTo(RiskLevel.HIGH);
        assertThat(view.aiRiskScore()).isEqualTo(85);
        assertThat(view.aiSummary()).isEqualTo("DELETE without WHERE");
    }

    @Test
    void findPendingReviewLeavesAiFieldsNullWhenLookupReturnsEmpty() {
        // The query points to an analysis id that doesn't resolve (orphaned link). The view
        // should still come back with null AI fields rather than throwing.
        var queryId = UUID.randomUUID();
        var entity = entityWith(queryId, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "alice@example.com", QueryStatus.PENDING_REVIEW);
        var orphanedAnalysisId = UUID.randomUUID();
        entity.setAiAnalysisId(orphanedAnalysisId);
        when(queryRequestRepository.findById(queryId)).thenReturn(Optional.of(entity));
        when(aiAnalysisRepository.findById(orphanedAnalysisId)).thenReturn(Optional.empty());

        var view = service.findPendingReview(queryId).orElseThrow();

        assertThat(view.aiAnalysisId()).isNull();
        assertThat(view.aiRiskLevel()).isNull();
        assertThat(view.aiRiskScore()).isNull();
        assertThat(view.aiSummary()).isNull();
    }

    @Test
    void findPendingReviewReturnsEmptyWhenQueryMissing() {
        var id = UUID.randomUUID();
        when(queryRequestRepository.findById(id)).thenReturn(Optional.empty());

        assertThat(service.findPendingReview(id)).isEmpty();
        verifyNoInteractions(aiAnalysisRepository);
    }

    @Test
    void findTimedOutPendingReviewIdsDelegatesToRepository() {
        var now = Instant.now();
        var id1 = UUID.randomUUID();
        var id2 = UUID.randomUUID();
        when(queryRequestRepository.findTimedOutPendingReviewIds(now, 86_400L))
                .thenReturn(List.of(id1, id2));

        assertThat(service.findTimedOutPendingReviewIds(now, java.time.Duration.ofHours(24)))
                .containsExactly(id1, id2);
    }

    @Test
    void findLastApprovalInstantDelegatesWithApprovedStatuses() {
        var orgId = UUID.randomUUID();
        var userId = UUID.randomUUID();
        var datasourceId = UUID.randomUUID();
        var excludeId = UUID.randomUUID();
        var approvedAt = Instant.parse("2025-01-15T10:00:00Z");
        when(queryRequestRepository.findLastApprovalInstant(eq(orgId), eq(userId), eq(datasourceId),
                eq(List.of(QueryStatus.APPROVED, QueryStatus.EXECUTED)), eq(excludeId)))
                .thenReturn(Optional.of(approvedAt));

        assertThat(service.findLastApprovalInstant(orgId, userId, datasourceId, excludeId))
                .contains(approvedAt);
    }

    @Test
    void findForOrganizationMapsListItemsWithoutAiAnalysis() {
        var orgId = UUID.randomUUID();
        var entity = entityWith(UUID.randomUUID(), UUID.randomUUID(), orgId, UUID.randomUUID(),
                "alice@example.com", QueryStatus.PENDING_AI);
        entity.setApplicationName("reporting");
        entity.setApplicationNameSource(com.bablsoft.accessflow.core.api.ApplicationNameSource.API_KEY);
        var pageable = PageRequest.of(0, 20, NEWEST_FIRST_THEN_ID);
        when(queryRequestRepository.findAll(any(org.springframework.data.jpa.domain.Specification.class),
                eq(pageable)))
                .thenReturn(new PageImpl<>(List.of(entity), pageable, 1));

        var page = service.findForOrganization(
                new QueryListFilter(orgId, null, null, null, null, null, null),
                com.bablsoft.accessflow.core.api.PageRequest.of(0, 20));

        assertThat(page.totalElements()).isEqualTo(1);
        var item = page.content().get(0);
        assertThat(item.id()).isEqualTo(entity.getId());
        assertThat(item.datasourceName()).isEqualTo("ds");
        assertThat(item.submittedByEmail()).isEqualTo("alice@example.com");
        assertThat(item.submittedByDisplayName()).isEqualTo("Alice");
        assertThat(item.aiRiskLevel()).isNull();
        assertThat(item.aiRiskScore()).isNull();
        assertThat(item.queryType()).isEqualTo(QueryType.SELECT);
        assertThat(item.status()).isEqualTo(QueryStatus.PENDING_AI);
        assertThat(item.applicationName()).isEqualTo("reporting");
        assertThat(item.applicationNameSource())
                .isEqualTo(com.bablsoft.accessflow.core.api.ApplicationNameSource.API_KEY);
    }

    @Test
    void findForOrganizationIncludesRiskFieldsWhenAiAnalysisLinked() {
        var orgId = UUID.randomUUID();
        var entity = entityWith(UUID.randomUUID(), UUID.randomUUID(), orgId, UUID.randomUUID(),
                "alice@example.com", QueryStatus.PENDING_REVIEW);
        var aiId = UUID.randomUUID();
        entity.setAiAnalysisId(aiId);
        var ai = new AiAnalysisEntity();
        ai.setId(aiId);
        ai.setRiskLevel(RiskLevel.MEDIUM);
        ai.setRiskScore(42);
        ai.setSummary("ok");

        var pageable = PageRequest.of(0, 20, NEWEST_FIRST_THEN_ID);
        when(queryRequestRepository.findAll(any(org.springframework.data.jpa.domain.Specification.class),
                eq(pageable)))
                .thenReturn(new PageImpl<>(List.of(entity), pageable, 1));
        when(aiAnalysisRepository.findById(aiId)).thenReturn(Optional.of(ai));

        var item = service.findForOrganization(
                new QueryListFilter(orgId, null, null, null, null, null, null),
                com.bablsoft.accessflow.core.api.PageRequest.of(0, 20))
                .content().get(0);

        assertThat(item.aiRiskLevel()).isEqualTo(RiskLevel.MEDIUM);
        assertThat(item.aiRiskScore()).isEqualTo(42);
    }

    @Test
    void findDetailByIdReturnsViewForOwningOrg() {
        var orgId = UUID.randomUUID();
        var queryId = UUID.randomUUID();
        var entity = entityWith(queryId, UUID.randomUUID(), orgId, UUID.randomUUID(),
                "alice@example.com", QueryStatus.EXECUTED);
        entity.setRowsAffected(5L);
        entity.setExecutionDurationMs(99);
        entity.setApplicationName("etl");
        entity.setApplicationNameSource(com.bablsoft.accessflow.core.api.ApplicationNameSource.HEADER);
        entity.setUpdatedAt(Instant.parse("2025-01-15T11:00:00Z"));
        var aiId = UUID.randomUUID();
        entity.setAiAnalysisId(aiId);
        var ai = new AiAnalysisEntity();
        ai.setId(aiId);
        ai.setRiskLevel(RiskLevel.LOW);
        ai.setRiskScore(10);
        ai.setSummary("looks fine");
        ai.setIssues("[]");
        ai.setMissingIndexesDetected(false);
        ai.setAffectsRowEstimate(1L);
        ai.setAiProvider(AiProviderType.ANTHROPIC);
        ai.setAiModel("claude-sonnet-4");
        ai.setPromptTokens(120);
        ai.setCompletionTokens(80);

        when(queryRequestRepository.findById(queryId)).thenReturn(Optional.of(entity));
        when(aiAnalysisRepository.findById(aiId)).thenReturn(Optional.of(ai));
        when(reviewDecisionRepository.findAllByQueryRequest_IdOrderByDecidedAtAsc(queryId))
                .thenReturn(List.of());

        var detail = service.findDetailById(queryId, orgId).orElseThrow();

        assertThat(detail.id()).isEqualTo(queryId);
        assertThat(detail.dbType()).isEqualTo(DbType.POSTGRESQL);
        assertThat(detail.organizationId()).isEqualTo(orgId);
        assertThat(detail.status()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(detail.rowsAffected()).isEqualTo(5L);
        assertThat(detail.durationMs()).isEqualTo(99);
        assertThat(detail.aiAnalysis()).isNotNull();
        assertThat(detail.aiAnalysis().riskLevel()).isEqualTo(RiskLevel.LOW);
        assertThat(detail.aiAnalysis().aiProvider()).isEqualTo(AiProviderType.ANTHROPIC);
        assertThat(detail.aiAnalysis().promptTokens()).isEqualTo(120);
        assertThat(detail.aiAnalysis().failed()).isFalse();
        assertThat(detail.aiAnalysis().errorMessage()).isNull();
        assertThat(detail.reviewDecisions()).isEmpty();
        assertThat(detail.applicationName()).isEqualTo("etl");
        assertThat(detail.applicationNameSource())
                .isEqualTo(com.bablsoft.accessflow.core.api.ApplicationNameSource.HEADER);
    }

    @Test
    void findDetailByIdLinksAResubmissionBothWays() {
        var orgId = UUID.randomUUID();
        var queryId = UUID.randomUUID();
        var originalId = UUID.randomUUID();
        var newerId = UUID.randomUUID();
        var entity = entityWith(queryId, UUID.randomUUID(), orgId, UUID.randomUUID(),
                "alice@example.com", QueryStatus.REJECTED);
        entity.setResubmissionOfId(originalId);
        var original = new com.bablsoft.accessflow.core.api.ResubmissionSource(originalId,
                QueryStatus.TIMED_OUT);
        when(queryRequestRepository.findById(queryId)).thenReturn(Optional.of(entity));
        when(queryRequestRepository.findResubmissionSource(originalId)).thenReturn(Optional.of(original));
        when(queryRequestRepository.findNewestResubmissionId(queryId)).thenReturn(Optional.of(newerId));

        var detail = service.findDetailById(queryId, orgId).orElseThrow();

        assertThat(detail.resubmissionOf()).isEqualTo(original);
        assertThat(detail.resubmittedAsId()).isEqualTo(newerId);
    }

    @Test
    void findDetailByIdLeavesTheLinksNullOnAnOrdinaryQuery() {
        var orgId = UUID.randomUUID();
        var queryId = UUID.randomUUID();
        when(queryRequestRepository.findById(queryId)).thenReturn(Optional.of(entityWith(queryId,
                UUID.randomUUID(), orgId, UUID.randomUUID(), "alice@example.com", QueryStatus.EXECUTED)));

        var detail = service.findDetailById(queryId, orgId).orElseThrow();

        assertThat(detail.resubmissionOf()).isNull();
        assertThat(detail.resubmittedAsId()).isNull();
        verify(queryRequestRepository, never()).findResubmissionSource(any());
    }

    @Test
    void findForOrganizationCarriesTheLinkWithoutAQueryPerRow() {
        var orgId = UUID.randomUUID();
        var originalId = UUID.randomUUID();
        var entity = entityWith(UUID.randomUUID(), UUID.randomUUID(), orgId, UUID.randomUUID(),
                "alice@example.com", QueryStatus.PENDING_AI);
        entity.setResubmissionOfId(originalId);
        var pageable = PageRequest.of(0, 20, NEWEST_FIRST_THEN_ID);
        when(queryRequestRepository.findAll(any(org.springframework.data.jpa.domain.Specification.class),
                eq(pageable))).thenReturn(new PageImpl<>(List.of(entity), pageable, 1));

        var page = service.findForOrganization(
                new QueryListFilter(orgId, null, null, null, null, null, null),
                com.bablsoft.accessflow.core.api.PageRequest.of(0, 20));

        assertThat(page.content().getFirst().resubmissionOfId()).isEqualTo(originalId);
        verify(queryRequestRepository, never()).findResubmissionSource(any());
        verify(queryRequestRepository, never()).findNewestResubmissionId(any());
    }

    @Test
    void findDetailByIdCopiesFailureFlagAndReason() {
        var orgId = UUID.randomUUID();
        var queryId = UUID.randomUUID();
        var entity = entityWith(queryId, UUID.randomUUID(), orgId, UUID.randomUUID(),
                "alice@example.com", QueryStatus.PENDING_REVIEW);
        var aiId = UUID.randomUUID();
        entity.setAiAnalysisId(aiId);
        var ai = new AiAnalysisEntity();
        ai.setId(aiId);
        ai.setRiskLevel(RiskLevel.CRITICAL);
        ai.setRiskScore(100);
        ai.setSummary("AI analysis failed: provider unavailable");
        ai.setIssues("[]");
        ai.setAiProvider(AiProviderType.ANTHROPIC);
        ai.setAiModel("unknown");
        ai.setFailed(true);
        ai.setErrorMessage("provider unavailable");

        when(queryRequestRepository.findById(queryId)).thenReturn(Optional.of(entity));
        when(aiAnalysisRepository.findById(aiId)).thenReturn(Optional.of(ai));
        when(reviewDecisionRepository.findAllByQueryRequest_IdOrderByDecidedAtAsc(queryId))
                .thenReturn(List.of());

        var detail = service.findDetailById(queryId, orgId).orElseThrow();

        assertThat(detail.aiAnalysis().failed()).isTrue();
        assertThat(detail.aiAnalysis().errorMessage()).isEqualTo("provider unavailable");
    }

    @Test
    void findDetailByIdCarriesTheBytesScannedCapAndTheBytesEstimate() {
        var orgId = UUID.randomUUID();
        var queryId = UUID.randomUUID();
        var entity = entityWith(queryId, UUID.randomUUID(), orgId, UUID.randomUUID(),
                "alice@example.com", QueryStatus.REJECTED);
        entity.setBytesScannedCap(1_000L);
        entity.setBytesScannedCapSource(com.bablsoft.accessflow.core.api.BytesScannedCapSource.DATASOURCE);
        entity.setBytesScannedCapOutcome(com.bablsoft.accessflow.core.api.BytesScannedCapOutcome.EXCEEDED);
        var estimateId = UUID.randomUUID();
        entity.setQueryEstimateId(estimateId);
        var estimate = new com.bablsoft.accessflow.core.internal.persistence.entity.QueryEstimateEntity();
        estimate.setId(estimateId);
        estimate.setQueryRequest(entity);
        estimate.setSupported(true);
        estimate.setEstimatedBytesScanned(9_000L);
        when(queryEstimateRepository.findById(estimateId)).thenReturn(Optional.of(estimate));
        when(queryRequestRepository.findById(queryId)).thenReturn(Optional.of(entity));
        when(reviewDecisionRepository.findAllByQueryRequest_IdOrderByDecidedAtAsc(queryId))
                .thenReturn(List.of());

        var detail = service.findDetailById(queryId, orgId).orElseThrow();

        assertThat(detail.costEstimate().estimatedBytesScanned()).isEqualTo(9_000L);
        assertThat(detail.bytesScannedCap().limit()).isEqualTo(1_000L);
        assertThat(detail.bytesScannedCap().source())
                .isEqualTo(com.bablsoft.accessflow.core.api.BytesScannedCapSource.DATASOURCE);
        assertThat(detail.bytesScannedCap().outcome())
                .isEqualTo(com.bablsoft.accessflow.core.api.BytesScannedCapOutcome.EXCEEDED);
    }

    @Test
    void findDetailByIdLeavesTheBytesScannedCapNullWhenNoneApplied() {
        var orgId = UUID.randomUUID();
        var queryId = UUID.randomUUID();
        var entity = entityWith(queryId, UUID.randomUUID(), orgId, UUID.randomUUID(),
                "alice@example.com", QueryStatus.PENDING_AI);
        entity.setBytesScannedCap(1_000L);
        when(queryRequestRepository.findById(queryId)).thenReturn(Optional.of(entity));
        when(reviewDecisionRepository.findAllByQueryRequest_IdOrderByDecidedAtAsc(queryId))
                .thenReturn(List.of());

        assertThat(service.findDetailById(queryId, orgId).orElseThrow().bytesScannedCap()).isNull();
    }

    @Test
    void findDetailByIdLeavesAiAnalysisNullWhenNoAnalysisLinked() {
        var orgId = UUID.randomUUID();
        var queryId = UUID.randomUUID();
        var entity = entityWith(queryId, UUID.randomUUID(), orgId, UUID.randomUUID(),
                "alice@example.com", QueryStatus.PENDING_AI);
        when(queryRequestRepository.findById(queryId)).thenReturn(Optional.of(entity));
        when(reviewDecisionRepository.findAllByQueryRequest_IdOrderByDecidedAtAsc(queryId))
                .thenReturn(List.of());

        var detail = service.findDetailById(queryId, orgId).orElseThrow();

        assertThat(detail.aiAnalysis()).isNull();
        assertThat(detail.approvalPrediction()).isNull();
        verifyNoInteractions(aiAnalysisRepository);
    }

    @Test
    void findDetailByIdMapsScoredApprovalPrediction() {
        var orgId = UUID.randomUUID();
        var queryId = UUID.randomUUID();
        var predictionId = UUID.randomUUID();
        var createdAt = Instant.parse("2026-08-01T09:00:00Z");
        givenDetailLookup(queryId, orgId,
                prediction(predictionId, 0.78, false, null, false, createdAt));

        var detail = service.findDetailById(queryId, orgId).orElseThrow();

        assertThat(detail.approvalPrediction()).isNotNull();
        assertThat(detail.approvalPrediction().id()).isEqualTo(predictionId);
        assertThat(detail.approvalPrediction().probability()).isEqualTo(0.78);
        assertThat(detail.approvalPrediction().skipped()).isFalse();
        assertThat(detail.approvalPrediction().skippedReason()).isNull();
        assertThat(detail.approvalPrediction().failed()).isFalse();
        assertThat(detail.approvalPrediction().createdAt()).isEqualTo(createdAt);
    }

    @Test
    void findDetailByIdMapsSkippedApprovalPredictionWithItsMachineToken() {
        var orgId = UUID.randomUUID();
        var queryId = UUID.randomUUID();
        givenDetailLookup(queryId, orgId, prediction(UUID.randomUUID(), null, true,
                "MODEL_NOT_SERVING", false, Instant.parse("2026-08-01T09:00:00Z")));

        var detail = service.findDetailById(queryId, orgId).orElseThrow();

        assertThat(detail.approvalPrediction().probability()).isNull();
        assertThat(detail.approvalPrediction().skipped()).isTrue();
        assertThat(detail.approvalPrediction().skippedReason()).isEqualTo("MODEL_NOT_SERVING");
        assertThat(detail.approvalPrediction().failed()).isFalse();
    }

    @Test
    void findDetailByIdMapsFailedApprovalPredictionSentinel() {
        var orgId = UUID.randomUUID();
        var queryId = UUID.randomUUID();
        givenDetailLookup(queryId, orgId, prediction(UUID.randomUUID(), null, false, null, true,
                Instant.parse("2026-08-01T09:00:00Z")));

        var detail = service.findDetailById(queryId, orgId).orElseThrow();

        assertThat(detail.approvalPrediction().probability()).isNull();
        assertThat(detail.approvalPrediction().skipped()).isFalse();
        assertThat(detail.approvalPrediction().failed()).isTrue();
    }

    private void givenDetailLookup(UUID queryId, UUID orgId, ApprovalPredictionEntity prediction) {
        var entity = entityWith(queryId, UUID.randomUUID(), orgId, UUID.randomUUID(),
                "alice@example.com", QueryStatus.PENDING_REVIEW);
        when(queryRequestRepository.findById(queryId)).thenReturn(Optional.of(entity));
        when(reviewDecisionRepository.findAllByQueryRequest_IdOrderByDecidedAtAsc(queryId))
                .thenReturn(List.of());
        when(approvalPredictionRepository.findByQueryRequestId(queryId))
                .thenReturn(Optional.of(prediction));
    }

    private static ApprovalPredictionEntity prediction(UUID id, Double probability, boolean skipped,
                                                       String skippedReason, boolean failed,
                                                       Instant createdAt) {
        var prediction = new ApprovalPredictionEntity();
        prediction.setId(id);
        prediction.setProbability(probability);
        prediction.setSkipped(skipped);
        prediction.setSkippedReason(skippedReason);
        prediction.setFailed(failed);
        prediction.setCreatedAt(createdAt);
        return prediction;
    }

    @Test
    void findDetailByIdMapsReviewDecisionsWithReviewerRefInDecidedAtOrder() {
        var orgId = UUID.randomUUID();
        var queryId = UUID.randomUUID();
        var entity = entityWith(queryId, UUID.randomUUID(), orgId, UUID.randomUUID(),
                "alice@example.com", QueryStatus.REJECTED);
        when(queryRequestRepository.findById(queryId)).thenReturn(Optional.of(entity));

        var reviewer1 = newReviewer("first@example.com", "First Reviewer");
        var reviewer2 = newReviewer("second@example.com", "");
        var customRole = new com.bablsoft.accessflow.core.internal.persistence.entity.RoleEntity();
        customRole.setName("dba-team");
        reviewer2.setRoleRef(customRole);
        var decision1 = newDecision(entity, reviewer1, DecisionType.REQUESTED_CHANGES,
                "needs LIMIT", 1, Instant.parse("2025-01-15T10:30:00Z"));
        var decision2 = newDecision(entity, reviewer2, DecisionType.REJECTED,
                "still unsafe", 2, Instant.parse("2025-01-15T11:15:00Z"));
        when(reviewDecisionRepository.findAllByQueryRequest_IdOrderByDecidedAtAsc(queryId))
                .thenReturn(List.of(decision1, decision2));

        var detail = service.findDetailById(queryId, orgId).orElseThrow();

        assertThat(detail.reviewDecisions()).hasSize(2);
        var first = detail.reviewDecisions().get(0);
        assertThat(first.id()).isEqualTo(decision1.getId());
        assertThat(first.reviewer().id()).isEqualTo(reviewer1.getId());
        assertThat(first.reviewer().email()).isEqualTo("first@example.com");
        assertThat(first.reviewer().displayName()).isEqualTo("First Reviewer");
        assertThat(first.reviewer().roleName()).isEqualTo("REVIEWER");
        assertThat(first.decision()).isEqualTo(DecisionType.REQUESTED_CHANGES);
        assertThat(first.comment()).isEqualTo("needs LIMIT");
        assertThat(first.stage()).isEqualTo(1);
        assertThat(first.decidedAt()).isEqualTo(Instant.parse("2025-01-15T10:30:00Z"));

        var second = detail.reviewDecisions().get(1);
        assertThat(second.reviewer().email()).isEqualTo("second@example.com");
        assertThat(second.reviewer().displayName()).isEmpty();
        // A custom role's name wins over the legacy system-role enum.
        assertThat(second.reviewer().roleName()).isEqualTo("dba-team");
        assertThat(second.decision()).isEqualTo(DecisionType.REJECTED);
        assertThat(second.stage()).isEqualTo(2);
    }

    /** #1368: the role stored with the decision wins over the role the reviewer holds today. */
    @Test
    void findDetailByIdPrefersTheRoleStoredOnTheDecision() {
        var orgId = UUID.randomUUID();
        var queryId = UUID.randomUUID();
        var entity = entityWith(queryId, UUID.randomUUID(), orgId, UUID.randomUUID(),
                "alice@example.com", QueryStatus.APPROVED);
        when(queryRequestRepository.findById(queryId)).thenReturn(Optional.of(entity));
        var reviewer = newReviewer("demoted@example.com", "Demoted");
        var decision = newDecision(entity, reviewer, DecisionType.APPROVED, "ok", 1,
                Instant.parse("2025-01-15T10:30:00Z"));
        decision.setReviewerRoleName("ADMIN");
        when(reviewDecisionRepository.findAllByQueryRequest_IdOrderByDecidedAtAsc(queryId))
                .thenReturn(List.of(decision));

        var detail = service.findDetailById(queryId, orgId).orElseThrow();

        assertThat(reviewer.roleName()).isEqualTo("REVIEWER");
        assertThat(detail.reviewDecisions().get(0).reviewer().roleName()).isEqualTo("ADMIN");
    }

    private static UserEntity newReviewer(String email, String displayName) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail(email);
        user.setDisplayName(displayName);
        user.setRole(UserRoleType.REVIEWER);
        return user;
    }

    private static ReviewDecisionEntity newDecision(QueryRequestEntity query, UserEntity reviewer,
                                                    DecisionType decision, String comment,
                                                    int stage, Instant decidedAt) {
        var entity = new ReviewDecisionEntity();
        entity.setId(UUID.randomUUID());
        entity.setQueryRequest(query);
        entity.setReviewer(reviewer);
        entity.setDecision(decision);
        entity.setComment(comment);
        entity.setStage(stage);
        entity.setDecidedAt(decidedAt);
        return entity;
    }

    @Test
    void findDetailByIdReturnsEmptyWhenOrgDoesNotMatch() {
        var queryId = UUID.randomUUID();
        var entity = entityWith(queryId, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "alice@example.com", QueryStatus.PENDING_AI);
        when(queryRequestRepository.findById(queryId)).thenReturn(Optional.of(entity));

        assertThat(service.findDetailById(queryId, UUID.randomUUID())).isEmpty();
    }

    @Test
    void findDetailByIdReturnsEmptyWhenQueryMissing() {
        var queryId = UUID.randomUUID();
        when(queryRequestRepository.findById(queryId)).thenReturn(Optional.empty());

        assertThat(service.findDetailById(queryId, UUID.randomUUID())).isEmpty();
    }

    @Test
    void countForOrganizationDelegatesToRepositorySpecCount() {
        var orgId = UUID.randomUUID();
        var filter = new QueryListFilter(orgId, null, null, null, null, null, null);
        when(queryRequestRepository.count(any(org.springframework.data.jpa.domain.Specification.class)))
                .thenReturn(42L);

        assertThat(service.countForOrganization(filter)).isEqualTo(42L);
        verify(queryRequestRepository)
                .count(any(org.springframework.data.jpa.domain.Specification.class));
    }

    @Test
    void streamForOrganizationEmitsAllRowsWhenUnderCap() {
        var orgId = UUID.randomUUID();
        var filter = new QueryListFilter(orgId, null, null, null, null, null, null);
        var e1 = entityWith(UUID.randomUUID(), UUID.randomUUID(), orgId, UUID.randomUUID(),
                "a@example.com", QueryStatus.EXECUTED);
        var e2 = entityWith(UUID.randomUUID(), UUID.randomUUID(), orgId, UUID.randomUUID(),
                "b@example.com", QueryStatus.PENDING_AI);

        // Single page returned by the repository — no further pages.
        when(queryRequestRepository.findAll(any(org.springframework.data.jpa.domain.Specification.class),
                any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(e1, e2), PageRequest.of(0, 500), 2));

        var collected = new ArrayList<UUID>();
        service.streamForOrganization(filter, 100, view -> collected.add(view.id()));

        assertThat(collected).containsExactly(e1.getId(), e2.getId());
    }

    @Test
    void streamForOrganizationStopsAtMaxRows() {
        var orgId = UUID.randomUUID();
        var filter = new QueryListFilter(orgId, null, null, null, null, null, null);
        var e1 = entityWith(UUID.randomUUID(), UUID.randomUUID(), orgId, UUID.randomUUID(),
                "a@example.com", QueryStatus.EXECUTED);
        var e2 = entityWith(UUID.randomUUID(), UUID.randomUUID(), orgId, UUID.randomUUID(),
                "b@example.com", QueryStatus.PENDING_AI);
        var e3 = entityWith(UUID.randomUUID(), UUID.randomUUID(), orgId, UUID.randomUUID(),
                "c@example.com", QueryStatus.PENDING_REVIEW);

        // Repository returns three rows on a single page, but the service should only emit two.
        when(queryRequestRepository.findAll(any(org.springframework.data.jpa.domain.Specification.class),
                any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(e1, e2, e3), PageRequest.of(0, 2), 3));

        var collected = new ArrayList<UUID>();
        service.streamForOrganization(filter, 2, view -> collected.add(view.id()));

        assertThat(collected).containsExactly(e1.getId(), e2.getId());
        // Only one repository call: the in-loop check on `emitted >= maxRows` short-circuits
        // before pagination would advance.
        verify(queryRequestRepository, times(1)).findAll(
                any(org.springframework.data.jpa.domain.Specification.class),
                any(org.springframework.data.domain.Pageable.class));
    }

    @Test
    void streamForOrganizationEmitsNothingWhenMaxRowsZero() {
        var orgId = UUID.randomUUID();
        var filter = new QueryListFilter(orgId, null, null, null, null, null, null);

        var collected = new ArrayList<UUID>();
        service.streamForOrganization(filter, 0, view -> collected.add(view.id()));

        assertThat(collected).isEmpty();
        verifyNoInteractions(queryRequestRepository);
    }

    @Test
    void streamForOrganizationAdvancesAcrossPagesUntilExhausted() {
        var orgId = UUID.randomUUID();
        var filter = new QueryListFilter(orgId, null, null, null, null, null, null);
        var e1 = entityWith(UUID.randomUUID(), UUID.randomUUID(), orgId, UUID.randomUUID(),
                "a@example.com", QueryStatus.EXECUTED);
        var e2 = entityWith(UUID.randomUUID(), UUID.randomUUID(), orgId, UUID.randomUUID(),
                "b@example.com", QueryStatus.PENDING_AI);

        // First page reports hasNext=true (totalElements=2 on a page of 1); second page returns
        // the remaining row and reports hasNext=false. Use a generous totalElements so PageImpl
        // computes hasNext correctly.
        when(queryRequestRepository.findAll(any(org.springframework.data.jpa.domain.Specification.class),
                any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(e1), PageRequest.of(0, 1), 2))
                .thenReturn(new PageImpl<>(List.of(e2), PageRequest.of(1, 1), 2));

        var collected = new ArrayList<UUID>();
        service.streamForOrganization(filter, 100, view -> collected.add(view.id()));

        assertThat(collected).containsExactly(e1.getId(), e2.getId());
        verify(queryRequestRepository, times(2)).findAll(
                any(org.springframework.data.jpa.domain.Specification.class),
                any(org.springframework.data.domain.Pageable.class));
    }

    @Test
    void findPreviousRunIdReturnsEmptyWhenCanonicalSqlIsNull() {
        var result = service.findPreviousRunId(UUID.randomUUID(), UUID.randomUUID(),
                null, UUID.randomUUID());

        assertThat(result).isEmpty();
        verifyNoInteractions(queryRequestRepository);
    }

    @Test
    void findPreviousRunIdReturnsMostRecentMatch() {
        var submitterId = UUID.randomUUID();
        var datasourceId = UUID.randomUUID();
        var excludeId = UUID.randomUUID();
        var match = UUID.randomUUID();
        when(queryRequestRepository.findPreviousExecutedRunIds(eq(QueryStatus.EXECUTED),
                eq(submitterId), eq(datasourceId),
                eq("e004ebd5b5532a4b85984a62f8ad48a81aa3460c1ca07701f386135d72cdecf5"),
                eq("SELECT 1"), eq(excludeId), any()))
                .thenReturn(List.of(match));

        var result = service.findPreviousRunId(submitterId, datasourceId, "SELECT 1", excludeId);

        assertThat(result).contains(match);
    }

    @Test
    void findPreviousRunIdReturnsEmptyWhenRepositoryFindsNothing() {
        when(queryRequestRepository.findPreviousExecutedRunIds(any(), any(), any(), any(), any(), any(),
                any()))
                .thenReturn(List.of());

        assertThat(service.findPreviousRunId(UUID.randomUUID(), UUID.randomUUID(), "SELECT 1",
                UUID.randomUUID())).isEmpty();
    }

    @Test
    void findPendingForReviewerMapsRepositoryPageToViews() {
        var orgId = UUID.randomUUID();
        var reviewerId = UUID.randomUUID();
        var entity = entityWith(UUID.randomUUID(), UUID.randomUUID(), orgId, UUID.randomUUID(),
                "alice@example.com", QueryStatus.PENDING_REVIEW);
        var pageable = PageRequest.of(0, 20, NEWEST_FIRST_THEN_ID);
        when(queryRequestRepository.findPendingForReviewer(eq(orgId), eq(reviewerId),
                eq(List.of(reviewerId)), eq(List.of("reviewer")), eq(true),
                eq(QueryStatus.PENDING_REVIEW), any()))
                .thenReturn(new PageImpl<>(List.of(entity), pageable, 1));

        var page = service.findPendingForReviewer(orgId, reviewerId, List.of(reviewerId),
                List.of("reviewer"), true, com.bablsoft.accessflow.core.api.PageRequest.of(0, 20));

        assertThat(page.totalElements()).isEqualTo(1);
        assertThat(page.content()).hasSize(1);
        assertThat(page.content().get(0).queryRequestId()).isEqualTo(entity.getId());
        verify(queryRequestRepository).findPendingForReviewer(orgId, reviewerId,
                List.of(reviewerId), List.of("reviewer"), true, QueryStatus.PENDING_REVIEW,
                PageRequest.of(0, 20, NEWEST_FIRST_THEN_ID));
    }

    @Test
    void findPendingForReviewerRestrictedToDatasourcesUsesTheScopedQuery() {
        var orgId = UUID.randomUUID();
        var reviewerId = UUID.randomUUID();
        var datasourceId = UUID.randomUUID();
        var entity = entityWith(UUID.randomUUID(), datasourceId, orgId, UUID.randomUUID(),
                "alice@example.com", QueryStatus.PENDING_REVIEW);
        var pageable = PageRequest.of(0, 20, NEWEST_FIRST_THEN_ID);
        when(queryRequestRepository.findPendingForReviewerScoped(eq(orgId), eq(reviewerId),
                eq(List.of(reviewerId)), eq(List.of("")), eq(false), eq(true), eq(java.util.Set.of(datasourceId)),
                eq(QueryStatus.PENDING_REVIEW), any()))
                .thenReturn(new PageImpl<>(List.of(entity), pageable, 1));

        var page = service.findPendingForReviewer(orgId, reviewerId, List.of(reviewerId), List.of(),
                false, java.util.Set.of(datasourceId), com.bablsoft.accessflow.core.api.PageRequest.of(0, 20));

        assertThat(page.content()).hasSize(1);
        verify(queryRequestRepository).findPendingForReviewerScoped(orgId, reviewerId, List.of(reviewerId),
                List.of(""), false, true, java.util.Set.of(datasourceId), QueryStatus.PENDING_REVIEW,
                PageRequest.of(0, 20, NEWEST_FIRST_THEN_ID));
    }

    @Test
    void findPendingForReviewerKeepsARequestedSort() {
        when(queryRequestRepository.findPendingForReviewer(any(), any(), any(), any(),
                org.mockito.ArgumentMatchers.anyBoolean(), any(), any())).thenReturn(Page.empty(PageRequest.of(0, 20)));

        service.findPendingForReviewer(UUID.randomUUID(), UUID.randomUUID(), List.of(), List.of(), false,
                com.bablsoft.accessflow.core.api.PageRequest.of(0, 20, SortOrder.asc("createdAt")));

        verify(queryRequestRepository).findPendingForReviewer(any(), any(), any(), any(),
                org.mockito.ArgumentMatchers.anyBoolean(), any(),
                eq(PageRequest.of(0, 20, Sort.by("createdAt", "id"))));
    }

    @Test
    void theQueryListAndTheReviewQueueIgnoreASortByAnythingButTheCreationTimeAndTheId() {
        when(queryRequestRepository.findPendingForReviewer(any(), any(), any(), any(),
                org.mockito.ArgumentMatchers.anyBoolean(), any(), any())).thenReturn(Page.empty(PageRequest.of(0, 20)));
        when(queryRequestRepository.findAll(any(org.springframework.data.jpa.domain.Specification.class),
                any(org.springframework.data.domain.Pageable.class))).thenReturn(Page.empty(PageRequest.of(0, 20)));

        for (var property : List.of("sqlText", "submittedBy.passwordHash")) {
            var request = com.bablsoft.accessflow.core.api.PageRequest.of(0, 20, SortOrder.asc(property));
            service.findForOrganization(
                    new QueryListFilter(UUID.randomUUID(), null, null, null, null, null, null), request);
            service.findPendingForReviewer(UUID.randomUUID(), UUID.randomUUID(), List.of(), List.of(), false, request);
        }

        var newestFirst = PageRequest.of(0, 20, NEWEST_FIRST_THEN_ID);
        verify(queryRequestRepository, times(2)).findAll(
                any(org.springframework.data.jpa.domain.Specification.class), eq(newestFirst));
        verify(queryRequestRepository, times(2)).findPendingForReviewer(any(), any(), any(), any(),
                org.mockito.ArgumentMatchers.anyBoolean(), any(), eq(newestFirst));
    }

    @Test
    void findPendingForReviewerRestrictedToNoDatasourceIsEmptyWithoutAQuery() {
        var page = service.findPendingForReviewer(UUID.randomUUID(), UUID.randomUUID(), List.of(), List.of(),
                false, java.util.Set.of(), com.bablsoft.accessflow.core.api.PageRequest.of(2, 20));

        assertThat(page.content()).isEmpty();
        assertThat(page.totalElements()).isZero();
        assertThat(page.page()).isEqualTo(2);
        org.mockito.Mockito.verifyNoInteractions(queryRequestRepository);
    }

    @Test
    void findOccurrencesMapsChildRowsAndForcesNewestFirstSort() {
        var parentId = UUID.randomUUID();
        var orgId = UUID.randomUUID();
        var child = entityWith(UUID.randomUUID(), UUID.randomUUID(), orgId, UUID.randomUUID(),
                "sub@example.com", QueryStatus.EXECUTED);
        child.setRecurringParentId(parentId);
        child.setRowsAffected(12L);
        child.setExecutionDurationMs(240);
        child.setExecutionCompletedAt(Instant.parse("2026-08-11T08:00:03Z"));
        when(queryRequestRepository.findOccurrences(eq(parentId), eq(orgId), any()))
                .thenReturn(new PageImpl<>(List.of(child), PageRequest.of(0, 20), 1));

        var page = service.findOccurrences(parentId, orgId,
                com.bablsoft.accessflow.core.api.PageRequest.of(0, 20));

        assertThat(page.totalElements()).isEqualTo(1);
        var view = page.content().get(0);
        assertThat(view.id()).isEqualTo(child.getId());
        assertThat(view.status()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(view.rowsAffected()).isEqualTo(12L);
        assertThat(view.executionDurationMs()).isEqualTo(240);
        assertThat(view.executionCompletedAt())
                .isEqualTo(Instant.parse("2026-08-11T08:00:03Z"));
        assertThat(view.errorMessage()).isNull();

        var pageableCaptor = org.mockito.ArgumentCaptor
                .forClass(org.springframework.data.domain.Pageable.class);
        verify(queryRequestRepository).findOccurrences(eq(parentId), eq(orgId),
                pageableCaptor.capture());
        assertThat(pageableCaptor.getValue().getSort()).isEqualTo(NEWEST_FIRST_THEN_ID);
    }

    private static QueryRequestEntity entityWith(UUID queryId, UUID datasourceId,
                                                 UUID organizationId, UUID userId, String email,
                                                 QueryStatus status) {
        var organization = new OrganizationEntity();
        organization.setId(organizationId);

        var datasource = new DatasourceEntity();
        datasource.setId(datasourceId);
        datasource.setName("ds");
        datasource.setDbType(DbType.POSTGRESQL);
        datasource.setOrganization(organization);

        var submitter = new UserEntity();
        submitter.setId(userId);
        submitter.setEmail(email);
        submitter.setDisplayName("Alice");

        var entity = new QueryRequestEntity();
        entity.setId(queryId);
        entity.setDatasource(datasource);
        entity.setSubmittedBy(submitter);
        entity.setSqlText("SELECT 1");
        entity.setQueryType(QueryType.SELECT);
        entity.setStatus(status);
        entity.setJustification("ticket-42");
        entity.setCreatedAt(Instant.parse("2025-01-15T10:00:00Z"));
        return entity;
    }

    // ---- policy-simulator corpus reader (AF-630) ------------------------------------------------

    @Test
    void streamCorpusEmitsEveryRowAndReturnsTheCountWhenUnderCap() {
        var orgId = UUID.randomUUID();
        var filter = new QueryListFilter(orgId, null, null, null, null, null, null);
        var e1 = entityWith(UUID.randomUUID(), UUID.randomUUID(), orgId, UUID.randomUUID(),
                "a@example.com", QueryStatus.EXECUTED);
        var e2 = entityWith(UUID.randomUUID(), UUID.randomUUID(), orgId, UUID.randomUUID(),
                "b@example.com", QueryStatus.REJECTED);
        when(queryRequestRepository.findAll(any(org.springframework.data.jpa.domain.Specification.class),
                any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(e1, e2), PageRequest.of(0, 500), 2));

        var collected = new ArrayList<UUID>();
        int emitted = service.streamCorpusForOrganization(filter, 100, row -> collected.add(row.id()));

        assertThat(emitted).isEqualTo(2);
        assertThat(collected).containsExactly(e1.getId(), e2.getId());
    }

    @Test
    void streamCorpusStopsAtMaxRowsSoTheCallerCanDetectTruncation() {
        var orgId = UUID.randomUUID();
        var filter = new QueryListFilter(orgId, null, null, null, null, null, null);
        var e1 = entityWith(UUID.randomUUID(), UUID.randomUUID(), orgId, UUID.randomUUID(),
                "a@example.com", QueryStatus.EXECUTED);
        var e2 = entityWith(UUID.randomUUID(), UUID.randomUUID(), orgId, UUID.randomUUID(),
                "b@example.com", QueryStatus.PENDING_AI);
        var e3 = entityWith(UUID.randomUUID(), UUID.randomUUID(), orgId, UUID.randomUUID(),
                "c@example.com", QueryStatus.PENDING_REVIEW);
        when(queryRequestRepository.findAll(any(org.springframework.data.jpa.domain.Specification.class),
                any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(e1, e2, e3), PageRequest.of(0, 2), 3));

        var collected = new ArrayList<UUID>();
        int emitted = service.streamCorpusForOrganization(filter, 2, row -> collected.add(row.id()));

        assertThat(emitted).isEqualTo(2);
        assertThat(collected).containsExactly(e1.getId(), e2.getId());
        verify(queryRequestRepository, times(1)).findAll(
                any(org.springframework.data.jpa.domain.Specification.class),
                any(org.springframework.data.domain.Pageable.class));
    }

    @Test
    void streamCorpusEmitsNothingForANonPositiveCap() {
        var filter = new QueryListFilter(UUID.randomUUID(), null, null, null, null, null, null);
        var collected = new ArrayList<UUID>();

        assertThat(service.streamCorpusForOrganization(filter, 0, row -> collected.add(row.id())))
                .isZero();

        assertThat(collected).isEmpty();
        verifyNoInteractions(queryRequestRepository);
    }

    @Test
    void streamCorpusCarriesTheSignalsASimulationNeeds() {
        var orgId = UUID.randomUUID();
        var datasourceId = UUID.randomUUID();
        var userId = UUID.randomUUID();
        var filter = new QueryListFilter(orgId, null, null, null, null, null, null);
        var entity = entityWith(UUID.randomUUID(), datasourceId, orgId, userId,
                "a@example.com", QueryStatus.EXECUTED);
        entity.setSubmittedIp("10.0.0.7");
        entity.setSubmittedUserAgent("psql/16");
        entity.setCiCdOrigin(true);
        entity.setTransactional(true);
        when(queryRequestRepository.findAll(any(org.springframework.data.jpa.domain.Specification.class),
                any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(entity), PageRequest.of(0, 500), 1));

        var rows = new ArrayList<com.bablsoft.accessflow.core.api.QueryCorpusRow>();
        service.streamCorpusForOrganization(filter, 100, rows::add);

        assertThat(rows).hasSize(1);
        var row = rows.get(0);
        assertThat(row.organizationId()).isEqualTo(orgId);
        assertThat(row.datasourceId()).isEqualTo(datasourceId);
        assertThat(row.dbType()).isEqualTo(DbType.POSTGRESQL);
        assertThat(row.submittedByUserId()).isEqualTo(userId);
        assertThat(row.sqlText()).isEqualTo("SELECT 1");
        assertThat(row.submittedIp()).isEqualTo("10.0.0.7");
        assertThat(row.submittedUserAgent()).isEqualTo("psql/16");
        assertThat(row.ciCdOrigin()).isTrue();
        assertThat(row.transactional()).isTrue();
        assertThat(row.createdAt()).isEqualTo(Instant.parse("2025-01-15T10:00:00Z"));
        // No ai_analysis_id on the row, so the risk operands see no signal and fail closed.
        assertThat(row.aiRiskLevel()).isNull();
        assertThat(row.aiRiskScore()).isNull();
        assertThat(row.aiFailed()).isFalse();
    }
}
