package com.bablsoft.accessflow.bootstrap.internal.reconcile;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.bablsoft.accessflow.audit.events.BootstrapResourceType;
import com.bablsoft.accessflow.audit.events.BootstrapResourceUpsertedEvent;
import com.bablsoft.accessflow.bootstrap.internal.BootstrapStateTracker;
import com.bablsoft.accessflow.bootstrap.internal.SpecFingerprinter;
import com.bablsoft.accessflow.bootstrap.internal.spec.DatasourceSpec;
import com.bablsoft.accessflow.core.api.CreateDatasourceCommand;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.DatasourceView;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UpdateDatasourceCommand;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DatasourceReconcilerTest {

    @Mock DatasourceAdminService datasourceAdminService;
    @Mock BootstrapStateTracker stateTracker;
    @Spy SpecFingerprinter fingerprinter = new SpecFingerprinter();
    @InjectMocks DatasourceReconciler reconciler;

    private static final UUID ORG_ID = UUID.randomUUID();

    private final Logger reconcilerLogger =
            (Logger) LoggerFactory.getLogger(DatasourceReconciler.class);
    private final ListAppender<ILoggingEvent> logAppender = new ListAppender<>();

    @BeforeEach
    void captureLog() {
        logAppender.start();
        reconcilerLogger.addAppender(logAppender);
    }

    @AfterEach
    void releaseLog() {
        reconcilerLogger.detachAppender(logAppender);
    }

    @Test
    void rejectsCustomDbType() {
        var spec = ds("ds", DbType.CUSTOM, null, null);
        assertThatThrownBy(() -> reconciler.reconcile(ORG_ID, List.of(spec), Map.of(), Map.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CUSTOM");
    }

    @Test
    void throwsWhenNameMissing() {
        var spec = new DatasourceSpec(null, DbType.POSTGRESQL, "h", 5432, "db", "u", "p",
                SslMode.DISABLE, 10, 100, false, true, null, false, null, null, null, null);
        assertThatThrownBy(() -> reconciler.reconcile(ORG_ID, List.of(spec), Map.of(), Map.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("name");
    }

    @Test
    void throwsWhenDbTypeMissing() {
        var spec = new DatasourceSpec("ds", null, "h", 5432, "db", "u", "p",
                SslMode.DISABLE, 10, 100, false, true, null, false, null, null, null, null);
        assertThatThrownBy(() -> reconciler.reconcile(ORG_ID, List.of(spec), Map.of(), Map.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("dbType");
    }

    @Test
    void createsWhenNotFoundResolvingReviewPlanAndAiConfig() {
        var newId = UUID.randomUUID();
        var planId = UUID.randomUUID();
        var aiId = UUID.randomUUID();
        when(datasourceAdminService.listForAdmin(eq(ORG_ID), isNull(), any(PageRequest.class)))
                .thenReturn(new PageResponse<>(List.of(), 0, 500, 0, 0));
        when(datasourceAdminService.create(any(CreateDatasourceCommand.class)))
                .thenAnswer(inv -> view(newId, "prod-pg"));

        var spec = ds("prod-pg", DbType.POSTGRESQL, "standard", "claude");

        reconciler.reconcile(ORG_ID, List.of(spec),
                Map.of("standard", planId),
                Map.of("claude", aiId));

        var captor = ArgumentCaptor.forClass(CreateDatasourceCommand.class);
        verify(datasourceAdminService).create(captor.capture());
        assertThat(captor.getValue().reviewPlanId()).isEqualTo(planId);
        assertThat(captor.getValue().aiConfigId()).isEqualTo(aiId);
        assertThat(captor.getValue().dbType()).isEqualTo(DbType.POSTGRESQL);
    }

    @Test
    void updatesWhenNameMatches() {
        var existingId = UUID.randomUUID();
        when(datasourceAdminService.listForAdmin(eq(ORG_ID), isNull(), any(PageRequest.class)))
                .thenReturn(new PageResponse<>(List.of(view(existingId, "prod-pg")), 0, 500, 0, 1));
        when(datasourceAdminService.update(eq(existingId), eq(ORG_ID),
                any(UpdateDatasourceCommand.class)))
                .thenReturn(view(existingId, "prod-pg"));

        reconciler.reconcile(ORG_ID, List.of(ds("prod-pg", DbType.POSTGRESQL, null, null)),
                Map.of(), Map.of());

        verify(datasourceAdminService, never()).create(any());
    }

    @Test
    void skipsUpdateAndEventWhenFingerprintMatches() {
        var existingId = UUID.randomUUID();
        when(datasourceAdminService.listForAdmin(eq(ORG_ID), isNull(), any(PageRequest.class)))
                .thenReturn(new PageResponse<>(List.of(view(existingId, "prod-pg")), 0, 500, 0, 1));
        when(fingerprinter.fingerprint(any())).thenReturn("matching-fp");
        when(stateTracker.findFingerprint(ORG_ID, BootstrapResourceType.DATASOURCE, existingId))
                .thenReturn(Optional.of("matching-fp"));

        reconciler.reconcile(ORG_ID, List.of(ds("prod-pg", DbType.POSTGRESQL, null, null)),
                Map.of(), Map.of());

        verify(datasourceAdminService, never()).update(any(), any(), any());
        verify(stateTracker, never()).recordFingerprintAndPublish(any(), any(), any(), any(), any());
    }

    @Test
    void publishesEventOnCreate() {
        var newId = UUID.randomUUID();
        when(datasourceAdminService.listForAdmin(eq(ORG_ID), isNull(), any(PageRequest.class)))
                .thenReturn(new PageResponse<>(List.of(), 0, 500, 0, 0));
        when(datasourceAdminService.create(any(CreateDatasourceCommand.class)))
                .thenAnswer(inv -> view(newId, "prod-pg"));

        reconciler.reconcile(ORG_ID, List.of(ds("prod-pg", DbType.POSTGRESQL, null, null)),
                Map.of(), Map.of());

        var captor = ArgumentCaptor.forClass(BootstrapResourceUpsertedEvent.class);
        verify(stateTracker).recordFingerprintAndPublish(eq(ORG_ID),
                eq(BootstrapResourceType.DATASOURCE), eq(newId),
                org.mockito.ArgumentMatchers.anyString(), captor.capture());
        assertThat(captor.getValue().resourceType()).isEqualTo(BootstrapResourceType.DATASOURCE);
        assertThat(captor.getValue().resourceId()).isEqualTo(newId);
        assertThat(captor.getValue().summaryMetadata()).containsEntry("db_type", "POSTGRESQL");
    }

    @Test
    void throwsWhenReviewPlanNameUnresolved() {
        var spec = ds("prod-pg", DbType.POSTGRESQL, "missing", null);
        assertThatThrownBy(() -> reconciler.reconcile(ORG_ID, List.of(spec), Map.of(), Map.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("missing");
    }

    @Test
    void throwsWhenAiConfigNameUnresolved() {
        var spec = ds("prod-pg", DbType.POSTGRESQL, null, "missing-ai");
        assertThatThrownBy(() -> reconciler.reconcile(ORG_ID, List.of(spec), Map.of(), Map.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("missing-ai");
    }

    @Test
    void warnsAboutADeprecatedReviewFlagAndStillPassesItOn() {
        var command = createWithReviewFlags(true, null);

        assertThat(command.requireReviewReads()).isTrue();
        assertThat(command.requireReviewWrites()).isNull();
        assertThat(warnings()).singleElement().asString()
                .contains("prod-pg", "requireReviewReads", "deprecated", "no effect");
    }

    @Test
    void warnsWhenOnlyTheWritesFlagIsSetEvenToFalse() {
        createWithReviewFlags(null, false);

        assertThat(warnings()).hasSize(1);
    }

    @Test
    void doesNotWarnWhenTheDeprecatedReviewFlagsAreLeftOut() {
        createWithReviewFlags(null, null);

        assertThat(warnings()).isEmpty();
    }

    private CreateDatasourceCommand createWithReviewFlags(Boolean reads, Boolean writes) {
        when(datasourceAdminService.listForAdmin(eq(ORG_ID), isNull(), any(PageRequest.class)))
                .thenReturn(new PageResponse<>(List.of(), 0, 500, 0, 0));
        when(datasourceAdminService.create(any(CreateDatasourceCommand.class)))
                .thenAnswer(inv -> view(UUID.randomUUID(), "prod-pg"));
        var spec = new DatasourceSpec("prod-pg", DbType.POSTGRESQL, "host", 5432, "db", "user", "pw",
                SslMode.DISABLE, 10, 100, reads, writes, null, false, null, null, null, null);

        reconciler.reconcile(ORG_ID, List.of(spec), Map.of(), Map.of());

        var captor = ArgumentCaptor.forClass(CreateDatasourceCommand.class);
        verify(datasourceAdminService).create(captor.capture());
        return captor.getValue();
    }

    private List<String> warnings() {
        return logAppender.list.stream()
                .filter(event -> event.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
    }

    private DatasourceSpec ds(String name, DbType dbType, String reviewPlan, String aiConfig) {
        return new DatasourceSpec(name, dbType, "host", 5432, "db", "user", "pw",
                SslMode.DISABLE, 10, 100, false, true, reviewPlan, false, aiConfig, null, null, null);
    }

    private DatasourceView view(UUID id, String name) {
        return new DatasourceView(id, ORG_ID, name, DbType.POSTGRESQL, "host", 5432, "db", "user",
                SslMode.DISABLE, 10, 100, false, true, null, false, null, false, null, null,
                null, null, null, true, Instant.now());
    }
}
