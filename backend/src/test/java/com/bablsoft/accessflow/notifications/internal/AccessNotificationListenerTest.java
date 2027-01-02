package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.access.api.AccessGrantStatus;
import com.bablsoft.accessflow.access.api.AccessRequestLookupService;
import com.bablsoft.accessflow.access.api.AccessRequestView;
import com.bablsoft.accessflow.access.api.AccessResourceKind;
import com.bablsoft.accessflow.access.events.AccessGrantExpiredEvent;
import com.bablsoft.accessflow.access.events.AccessGrantRevokedEvent;
import com.bablsoft.accessflow.access.events.AccessRequestApprovedEvent;
import com.bablsoft.accessflow.access.events.AccessRequestRejectedEvent;
import com.bablsoft.accessflow.access.events.AccessRequestSubmittedEvent;
import com.bablsoft.accessflow.notifications.api.NotificationCategory;
import com.bablsoft.accessflow.notifications.api.NotificationEmailMode;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AccessNotificationListenerTest {

    @Mock AccessRequestLookupService accessRequestLookupService;
    @Mock UserNotificationService userNotificationService;

    private AccessNotificationListener listener() {
        return new AccessNotificationListener(accessRequestLookupService, userNotificationService,
                new ObjectMapper(), NotificationPreferenceFixtures.planner(storedPreferences));
    }

    private final Map<UUID, EffectiveNotificationPreferences> storedPreferences = new HashMap<>();

    private final UUID requestId = UUID.randomUUID();
    private final UUID requesterId = UUID.randomUUID();
    private final UUID organizationId = UUID.randomUUID();

    private AccessRequestView view(AccessGrantStatus status) {
        return new AccessRequestView(requestId, organizationId, requesterId, "u@x.io",
                AccessResourceKind.DATASOURCE, UUID.randomUUID(), "db", null, null, true, false,
                false, List.of("public"), null, null, "PT4H", "need access", false, status,
                Instant.now().plusSeconds(3600), null, Instant.now(), Instant.now());
    }

    private AccessRequestView connectorView(AccessGrantStatus status) {
        return new AccessRequestView(requestId, organizationId, requesterId, "u@x.io",
                AccessResourceKind.API_CONNECTOR, null, null, UUID.randomUUID(), "billing-api",
                true, true, false, null, null, List.of("listCharges"), "PT4H", "need access",
                false, status, Instant.now().plusSeconds(3600), null, Instant.now(), Instant.now());
    }

    @Test
    void submittedNotifiesReviewers() {
        var reviewer = UUID.randomUUID();
        when(accessRequestLookupService.findById(requestId))
                .thenReturn(Optional.of(view(AccessGrantStatus.PENDING)));
        when(accessRequestLookupService.findReviewerRecipients(requestId))
                .thenReturn(Set.of(reviewer));

        listener().onAccessRequestSubmitted(new AccessRequestSubmittedEvent(requestId, requesterId));

        verify(userNotificationService).recordForUsers(
                eq(NotificationEventType.ACCESS_REQUEST_SUBMITTED), eq(Set.of(reviewer)),
                eq(organizationId), eq(null), eq(null), eq(null), any());
    }

    @Test
    void approvedNotifiesRequester() {
        when(accessRequestLookupService.findById(requestId))
                .thenReturn(Optional.of(view(AccessGrantStatus.APPROVED)));

        listener().onAccessRequestApproved(new AccessRequestApprovedEvent(requestId, UUID.randomUUID()));

        verify(userNotificationService).recordForUsers(
                eq(NotificationEventType.ACCESS_REQUEST_APPROVED), eq(Set.of(requesterId)),
                eq(organizationId), eq(null), eq(null), eq(null), any());
    }

    @Test
    void rejectedNotifiesRequester() {
        when(accessRequestLookupService.findById(requestId))
                .thenReturn(Optional.of(view(AccessGrantStatus.REJECTED)));

        listener().onAccessRequestRejected(new AccessRequestRejectedEvent(requestId, UUID.randomUUID()));

        verify(userNotificationService).recordForUsers(
                eq(NotificationEventType.ACCESS_REQUEST_REJECTED), eq(Set.of(requesterId)),
                eq(organizationId), eq(null), eq(null), eq(null), any());
    }

    @Test
    void revokedNotifiesRequester() {
        when(accessRequestLookupService.findById(requestId))
                .thenReturn(Optional.of(view(AccessGrantStatus.REVOKED)));

        listener().onAccessGrantRevoked(
                new AccessGrantRevokedEvent(requestId, requesterId, UUID.randomUUID(), UUID.randomUUID(),
                        true));

        verify(userNotificationService).recordForUsers(
                eq(NotificationEventType.ACCESS_GRANT_REVOKED), eq(Set.of(requesterId)),
                eq(organizationId), eq(null), eq(null), eq(null), any());
    }

    @Test
    void swallowsLookupFailure() {
        when(accessRequestLookupService.findById(requestId)).thenThrow(new RuntimeException("db down"));
        assertThatCode(() -> listener().onAccessRequestApproved(
                new AccessRequestApprovedEvent(requestId, UUID.randomUUID())))
                .doesNotThrowAnyException();
        verify(userNotificationService, never())
                .recordForUsers(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void expiredNotifiesRequester() {
        when(accessRequestLookupService.findById(requestId))
                .thenReturn(Optional.of(view(AccessGrantStatus.EXPIRED)));

        listener().onAccessGrantExpired(new AccessGrantExpiredEvent(requestId, requesterId,
                UUID.randomUUID(), false));

        verify(userNotificationService).recordForUsers(
                eq(NotificationEventType.ACCESS_GRANT_EXPIRED), eq(Set.of(requesterId)),
                eq(organizationId), eq(null), eq(null), eq(null), any());
    }

    @Test
    void unknownRequestIsSkipped() {
        when(accessRequestLookupService.findById(requestId)).thenReturn(Optional.empty());
        listener().onAccessRequestApproved(new AccessRequestApprovedEvent(requestId, UUID.randomUUID()));
        verify(userNotificationService, never())
                .recordForUsers(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void payloadCarriesResourceKindAndDatasourceName() {
        when(accessRequestLookupService.findById(requestId))
                .thenReturn(Optional.of(view(AccessGrantStatus.APPROVED)));

        listener().onAccessRequestApproved(new AccessRequestApprovedEvent(requestId, UUID.randomUUID()));

        var payload = capturePayload();
        org.assertj.core.api.Assertions.assertThat(payload.get("resource_kind").asString())
                .isEqualTo("DATASOURCE");
        org.assertj.core.api.Assertions.assertThat(payload.get("datasource").asString())
                .isEqualTo("db");
        org.assertj.core.api.Assertions.assertThat(payload.has("connector")).isFalse();
    }

    @Test
    void payloadCarriesConnectorNameForConnectorRequest() {
        when(accessRequestLookupService.findById(requestId))
                .thenReturn(Optional.of(connectorView(AccessGrantStatus.APPROVED)));

        listener().onAccessRequestApproved(new AccessRequestApprovedEvent(requestId, UUID.randomUUID()));

        var payload = capturePayload();
        org.assertj.core.api.Assertions.assertThat(payload.get("resource_kind").asString())
                .isEqualTo("API_CONNECTOR");
        org.assertj.core.api.Assertions.assertThat(payload.get("connector").asString())
                .isEqualTo("billing-api");
        org.assertj.core.api.Assertions.assertThat(payload.has("datasource")).isFalse();
    }

    @Test
    void payloadOfAnEndedGrantSaysWhenTheRequesterKeepsAccess() {
        when(accessRequestLookupService.findById(requestId))
                .thenReturn(Optional.of(view(AccessGrantStatus.EXPIRED)));

        listener().onAccessGrantExpired(new AccessGrantExpiredEvent(requestId, requesterId,
                UUID.randomUUID(), true));

        org.assertj.core.api.Assertions.assertThat(
                capturePayload().get("permission_retained").asBoolean()).isTrue();
    }

    @Test
    void payloadOfAnEndedGrantStaysSilentWhenTheAccessIsGone() {
        when(accessRequestLookupService.findById(requestId))
                .thenReturn(Optional.of(view(AccessGrantStatus.REVOKED)));

        listener().onAccessGrantRevoked(new AccessGrantRevokedEvent(requestId, requesterId,
                UUID.randomUUID(), UUID.randomUUID(), false));

        org.assertj.core.api.Assertions.assertThat(capturePayload().has("permission_retained"))
                .isFalse();
    }

    private tools.jackson.databind.JsonNode capturePayload() {
        var captor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(userNotificationService).recordForUsers(any(), any(), any(), any(), any(), any(),
                captor.capture());
        return new ObjectMapper().readTree(captor.getValue());
    }

    @Test
    void emptyRecipientsSkipsRecording() {
        when(accessRequestLookupService.findById(requestId))
                .thenReturn(Optional.of(view(AccessGrantStatus.PENDING)));
        when(accessRequestLookupService.findReviewerRecipients(requestId)).thenReturn(Set.of());

        listener().onAccessRequestSubmitted(new AccessRequestSubmittedEvent(requestId, requesterId));

        verify(userNotificationService, never())
                .recordForUsers(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void aReviewerWithTheBellOffIsLeftOut() {
        var muted = UUID.randomUUID();
        var other = UUID.randomUUID();
        bellOff(muted, NotificationCategory.REVIEW_REQUESTS);
        when(accessRequestLookupService.findById(requestId))
                .thenReturn(Optional.of(view(AccessGrantStatus.PENDING)));
        when(accessRequestLookupService.findReviewerRecipients(requestId))
                .thenReturn(Set.of(muted, other));

        listener().onAccessRequestSubmitted(new AccessRequestSubmittedEvent(requestId, requesterId));

        verify(userNotificationService).recordForUsers(
                eq(NotificationEventType.ACCESS_REQUEST_SUBMITTED), eq(Set.of(other)),
                eq(organizationId), eq(null), eq(null), eq(null), any());
    }

    @Test
    void nothingIsRecordedWhenTheOnlyRecipientTurnedTheBellOff() {
        bellOff(requesterId, NotificationCategory.ACCESS_AND_LIMITS);
        when(accessRequestLookupService.findById(requestId))
                .thenReturn(Optional.of(view(AccessGrantStatus.APPROVED)));

        listener().onAccessRequestApproved(new AccessRequestApprovedEvent(requestId, UUID.randomUUID()));

        verify(userNotificationService, never())
                .recordForUsers(any(), any(), any(), any(), any(), any(), any());
    }

    private void bellOff(UUID userId, NotificationCategory category) {
        storedPreferences.put(userId, NotificationPreferenceFixtures.with(NotificationPreferenceFixtures
                .choice(category, false, NotificationEmailMode.IMMEDIATE, true, false)));
    }
}
