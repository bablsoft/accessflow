package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestSnapshot;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultQueryReadAccessServiceTest {

    @Mock QueryRequestLookupService queryRequestLookupService;
    @InjectMocks DefaultQueryReadAccessService service;

    private final UUID queryId = UUID.randomUUID();
    private final UUID organizationId = UUID.randomUUID();
    private final UUID submitterId = UUID.randomUUID();
    private final UUID otherUser = UUID.randomUUID();

    @Test
    void theSubmitterReadsTheirOwnQueryWithNoPermission() {
        stubQuery(organizationId);

        assertThat(service.canRead(queryId, submitterId, organizationId, Set.of())).isTrue();
    }

    @Test
    void aViewAllHolderReadsSomeoneElsesQuery() {
        stubQuery(organizationId);

        assertThat(service.canRead(queryId, otherUser, organizationId,
                Set.of(Permission.QUERY_VIEW_ALL))).isTrue();
    }

    @Test
    void reviewPermissionAloneDoesNotGrantRead() {
        stubQuery(organizationId);

        assertThat(service.canRead(queryId, otherUser, organizationId,
                Set.of(Permission.QUERY_REVIEW))).isFalse();
    }

    @Test
    void aQueryInAnotherOrganizationIsUnreadableEvenWithViewAll() {
        stubQuery(UUID.randomUUID());

        assertThat(service.canRead(queryId, otherUser, organizationId,
                Set.of(Permission.QUERY_VIEW_ALL))).isFalse();
    }

    @Test
    void anUnknownQueryIsUnreadable() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.empty());

        assertThat(service.canRead(queryId, submitterId, organizationId,
                Set.of(Permission.QUERY_VIEW_ALL))).isFalse();
    }

    @Test
    void missingIdentifiersAnswerFalseWithoutALookup() {
        assertThat(service.canRead(null, submitterId, organizationId, Set.of())).isFalse();
        assertThat(service.canRead(queryId, null, organizationId, Set.of())).isFalse();
        assertThat(service.canRead(queryId, submitterId, null, Set.of())).isFalse();

        verifyNoInteractions(queryRequestLookupService);
    }

    @Test
    void isReadableByToleratesNullPermissionsAndNullSubmitter() {
        assertThat(service.isReadableBy(submitterId, submitterId, null)).isTrue();
        assertThat(service.isReadableBy(submitterId, otherUser, null)).isFalse();
        assertThat(service.isReadableBy(null, otherUser, Set.of())).isFalse();
        assertThat(service.isReadableBy(null, otherUser, Set.of(Permission.QUERY_VIEW_ALL)))
                .isTrue();
    }

    private void stubQuery(UUID queryOrganizationId) {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                new QueryRequestSnapshot(queryId, UUID.randomUUID(), queryOrganizationId,
                        submitterId, "SELECT 1", QueryType.SELECT, false,
                        QueryStatus.PENDING_REVIEW, null, null, null, false)));
    }
}
