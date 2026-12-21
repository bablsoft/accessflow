package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.core.api.DatasourceEnvironment;
import com.bablsoft.accessflow.netzone.api.NetworkZoneRule;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettings;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsConcurrentUpdateException;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsInvalidException;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsWarning;
import com.bablsoft.accessflow.netzone.internal.persistence.entity.NetworkZoneSettingsEntity;
import com.bablsoft.accessflow.netzone.internal.persistence.repo.NetworkZoneSettingsRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DefaultNetworkZoneSettingsServiceTest {

    private static final UUID ORG = UUID.randomUUID();
    private static final UUID ACTOR = UUID.randomUUID();

    private final NetworkZoneSettingsRepository repository = mock(NetworkZoneSettingsRepository.class);
    private static final RequestAuditContext CTX = new RequestAuditContext("172.20.0.7", "test-agent");

    private final ObjectMapper objectMapper = JsonMapper.builder().build();
    private final AuditLogService auditLogService = mock(AuditLogService.class);
    private MutableClock clock;
    private DefaultNetworkZoneSettingsService service;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-12-15T00:00:00Z"));
        service = new DefaultNetworkZoneSettingsService(repository, objectMapper, auditLogService, clock);
        when(repository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void getReturnsDefaultsWhenNothingWasSaved() {
        when(repository.findByOrganizationId(ORG)).thenReturn(Optional.empty());

        var settings = service.get(ORG);

        assertThat(settings.enabled()).isFalse();
        assertThat(settings.restrictAdmins()).isTrue();
        assertThat(settings.zones()).isEmpty();
        assertThat(settings.updatedAt()).isNull();
    }

    @Test
    void updateNormalizesValidatesSavesAndEvictsTheCache() {
        when(repository.findByOrganizationId(ORG)).thenReturn(Optional.empty());
        assertThat(service.compiled(ORG).enabled()).isFalse();

        var change = service.update(ORG, new NetworkZoneSettings(true, false, List.of(" 10.0.0.5 ", "", " "),
                List.of(new NetworkZoneRule(" dev ", List.of("172.20.0.0/16", "172.20.0.0/16"),
                        List.of("development", "DEVELOPMENT"))), List.of("unset"), null, null), ACTOR, CTX);
        var saved = change.current();

        assertThat(change.previous()).isEqualTo(NetworkZoneSettings.defaults());
        assertThat(saved.version()).isZero();

        assertThat(saved.updatedAt()).isEqualTo(clock.instant());
        assertThat(saved.trustedProxies()).containsExactly("10.0.0.5");
        assertThat(saved.zones().getFirst().name()).isEqualTo("dev");
        assertThat(saved.zones().getFirst().cidrs()).containsExactly("172.20.0.0/16");
        assertThat(saved.zones().getFirst().environments()).containsExactly("DEVELOPMENT");
        assertThat(saved.unmatchedEnvironments()).containsExactly("UNSET");

        var captor = ArgumentCaptor.forClass(NetworkZoneSettingsEntity.class);
        verify(repository).saveAndFlush(captor.capture());
        var entity = captor.getValue();
        assertThat(entity.getId()).isNotNull();
        assertThat(entity.getOrganizationId()).isEqualTo(ORG);
        assertThat(entity.getUpdatedBy()).isEqualTo(ACTOR);
        assertThat(entity.isEnabled()).isTrue();
        assertThat(entity.isRestrictAdmins()).isFalse();
        assertThat(entity.getCreatedAt()).isEqualTo(clock.instant());

        when(repository.findByOrganizationId(ORG)).thenReturn(Optional.of(entity));
        assertThat(service.compiled(ORG).enabled()).isTrue();
        assertThat(service.get(ORG)).isEqualTo(saved);
    }

    @Test
    void updateReusesTheExistingRowAndReportsWhatItReplaced() {
        var existing = storedRow(3);
        var id = existing.getId();
        when(repository.findByOrganizationId(ORG)).thenReturn(Optional.of(existing));

        var change = service.update(ORG, new NetworkZoneSettings(false, true, List.of(), List.of(), List.of(),
                null, 3L), ACTOR, CTX);

        var captor = ArgumentCaptor.forClass(NetworkZoneSettingsEntity.class);
        verify(repository).saveAndFlush(captor.capture());
        assertThat(captor.getValue()).isSameAs(existing);
        assertThat(captor.getValue().getId()).isEqualTo(id);
        assertThat(change.previous().enabled()).isTrue();
        assertThat(change.previous().trustedProxies()).containsExactly("10.0.0.5");
        assertThat(change.current().enabled()).isFalse();
        assertThat(change.current().trustedProxies()).isEmpty();
    }

    @Test
    void aStaleVersionIsAConflict() {
        when(repository.findByOrganizationId(ORG)).thenReturn(Optional.of(storedRow(4)));

        assertThatThrownBy(() -> service.update(ORG, settingsWithVersion(3L), ACTOR, CTX))
                .isInstanceOf(NetworkZoneSettingsConcurrentUpdateException.class);
        assertThatThrownBy(() -> service.update(ORG, settingsWithVersion(null), ACTOR, CTX))
                .as("a client that read the defaults must not overwrite a row saved since")
                .isInstanceOf(NetworkZoneSettingsConcurrentUpdateException.class);
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void aVersionWithNoStoredRowIsAConflict() {
        when(repository.findByOrganizationId(ORG)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.update(ORG, settingsWithVersion(0L), ACTOR, CTX))
                .isInstanceOf(NetworkZoneSettingsConcurrentUpdateException.class);
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void losingARaceOnSaveIsAConflict() {
        when(repository.findByOrganizationId(ORG)).thenReturn(Optional.empty(), Optional.of(storedRow(0)));
        when(repository.saveAndFlush(any()))
                .thenThrow(new DataIntegrityViolationException(
                        DefaultNetworkZoneSettingsService.ORGANIZATION_UNIQUE_CONSTRAINT))
                .thenThrow(new ObjectOptimisticLockingFailureException(NetworkZoneSettingsEntity.class, ORG));

        assertThatThrownBy(() -> service.update(ORG, settingsWithVersion(null), ACTOR, CTX))
                .isInstanceOf(NetworkZoneSettingsConcurrentUpdateException.class);
        assertThatThrownBy(() -> service.update(ORG, settingsWithVersion(0L), ACTOR, CTX))
                .isInstanceOf(NetworkZoneSettingsConcurrentUpdateException.class);
    }

    @Test
    void anyOtherIntegrityViolationKeepsItsOwnIdentity() {
        when(repository.findByOrganizationId(ORG)).thenReturn(Optional.empty());
        var other = new DataIntegrityViolationException("null value in column \"zones\"");
        when(repository.saveAndFlush(any())).thenThrow(other);

        assertThatThrownBy(() -> service.update(ORG, settingsWithVersion(null), ACTOR, CTX)).isSameAs(other);
    }

    @Test
    void updateAuditsTheWholeConfigurationBeforeAndAfter() {
        when(repository.findByOrganizationId(ORG)).thenReturn(Optional.of(storedRow(2)));

        service.update(ORG, new NetworkZoneSettings(true, true, List.of("10.0.0.5", "10.0.0.6"),
                List.of(new NetworkZoneRule("dev", List.of("172.20.0.0/16"), List.of("DEVELOPMENT"))),
                List.of(), null, 2L), ACTOR, CTX);

        var captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(captor.capture());
        var entry = captor.getValue();
        assertThat(entry.action()).isEqualTo(AuditAction.NETWORK_ZONE_SETTINGS_UPDATED);
        assertThat(entry.resourceType()).isEqualTo(AuditResourceType.NETWORK_ZONE_SETTINGS);
        assertThat(entry.resourceId()).isEqualTo(ORG);
        assertThat(entry.actorId()).isEqualTo(ACTOR);
        assertThat(entry.ipAddress()).isEqualTo("172.20.0.7");
        assertThat(entry.userAgent()).isEqualTo("test-agent");
        @SuppressWarnings("unchecked")
        var before = (Map<String, Object>) entry.metadata().get("before");
        @SuppressWarnings("unchecked")
        var after = (Map<String, Object>) entry.metadata().get("after");
        assertThat(before.get("trusted_proxies")).isEqualTo(List.of("10.0.0.5"));
        assertThat(after.get("trusted_proxies")).isEqualTo(List.of("10.0.0.5", "10.0.0.6"));
        assertThat(after.get("zones")).isEqualTo(List.of(
                Map.of("name", "dev", "cidrs", List.of("172.20.0.0/16"), "environments", List.of("DEVELOPMENT"))));
    }

    @Test
    void aFailedAuditWriteFailsTheSaveAndLeavesTheCacheAlone() {
        when(repository.findByOrganizationId(ORG)).thenReturn(Optional.empty());
        service.compiled(ORG);
        var failure = new IllegalStateException("audit database down");
        when(auditLogService.record(any())).thenThrow(failure);

        assertThatThrownBy(() -> service.update(ORG, settingsWithVersion(null), ACTOR, CTX)).isSameAs(failure);
        service.compiled(ORG);
        verify(repository, times(2)).findByOrganizationId(ORG);
    }

    @Test
    void aSaveThatRollsBackAfterItsAuditRowIsRecordedAsReverted() {
        when(repository.findByOrganizationId(ORG)).thenReturn(Optional.empty());
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.update(ORG, settingsWithVersion(null), ACTOR, CTX);
            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        var captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService, times(2)).record(captor.capture());
        var reverted = captor.getAllValues().get(1);
        assertThat(reverted.action()).isEqualTo(AuditAction.NETWORK_ZONE_SETTINGS_UPDATE_REVERTED);
        assertThat(reverted.resourceId()).isEqualTo(ORG);
        assertThat(reverted.actorId()).isEqualTo(ACTOR);
        assertThat(reverted.ipAddress()).isEqualTo("172.20.0.7");
        assertThat(reverted.metadata()).containsKey("attempted");
    }

    @Test
    void aCommittedSaveIsNotRecordedAsReverted() {
        when(repository.findByOrganizationId(ORG)).thenReturn(Optional.empty());
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.update(ORG, settingsWithVersion(null), ACTOR, null);
            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        verify(auditLogService, times(1)).record(any());
    }

    @Test
    void aCommitOfUnknownOutcomeWritesNoRevertedRow() {
        when(repository.findByOrganizationId(ORG)).thenReturn(Optional.empty());
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.update(ORG, settingsWithVersion(null), ACTOR, null);
            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_UNKNOWN));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        verify(auditLogService, times(1)).record(any());
    }

    @Test
    void aRevertThatCannotBeAuditedIsLoggedNotThrown() {
        when(repository.findByOrganizationId(ORG)).thenReturn(Optional.empty());
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.update(ORG, settingsWithVersion(null), ACTOR, null);
            when(auditLogService.record(any())).thenThrow(new IllegalStateException("audit database down"));
            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        verify(auditLogService, times(2)).record(any());
    }

    @Test
    void aMissingAuditContextIsRecordedWithoutAddress() {
        when(repository.findByOrganizationId(ORG)).thenReturn(Optional.empty());

        service.update(ORG, settingsWithVersion(null), ACTOR, null);

        var captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(captor.capture());
        assertThat(captor.getValue().ipAddress()).isNull();
        assertThat(captor.getValue().userAgent()).isNull();
    }

    @Test
    void aBroadTrustedProxyIsSavedButAZeroLengthPrefixIsRefused() {
        when(repository.findByOrganizationId(ORG)).thenReturn(Optional.empty());

        var saved = service.update(ORG, new NetworkZoneSettings(false, true, List.of("10.0.0.0/7"), List.of(),
                List.of(), null, null), ACTOR, CTX);
        assertThat(saved.current().trustedProxies()).containsExactly("10.0.0.0/7");
        assertThat(saved.warnings()).containsExactly(
                new NetworkZoneSettingsWarning("TRUSTED_PROXY_BROAD", "10.0.0.0/7"));

        assertThatThrownBy(() -> service.update(ORG, new NetworkZoneSettings(false, true, List.of("0.0.0.0/0"),
                List.of(), List.of(), null, null), ACTOR, CTX))
                .isInstanceOf(NetworkZoneSettingsInvalidException.class)
                .hasFieldOrPropertyWithValue("code", "TRUSTED_PROXY_TOO_BROAD");
        assertThatThrownBy(() -> service.update(ORG, new NetworkZoneSettings(false, true,
                List.of("0.0.0.0/1", " 128.0.0.0/1 "), List.of(), List.of(), null, null), ACTOR, CTX))
                .isInstanceOf(NetworkZoneSettingsInvalidException.class)
                .hasFieldOrPropertyWithValue("code", "TRUSTED_PROXY_TOO_BROAD")
                .hasFieldOrPropertyWithValue("value", "0.0.0.0/1, 128.0.0.0/1");
    }

    @Test
    void warningsAreListedForAcceptedSettingsAndEmptyForInvalidOnes() {
        assertThat(service.warnings(new NetworkZoneSettings(false, true, List.of(" fd00::/31 ", "10.0.0.5"),
                List.of(), List.of(), null, null)))
                .containsExactly(new NetworkZoneSettingsWarning("TRUSTED_PROXY_BROAD", "fd00::/31"));
        assertThat(service.warnings(new NetworkZoneSettings(false, true, List.of("not-an-address"),
                List.of(), List.of(), null, null))).isEmpty();
    }

    @Test
    void aLoadThatRacedACommitIsNotCached() {
        when(repository.findByOrganizationId(ORG)).thenReturn(Optional.empty());
        var commits = new ArrayList<TransactionSynchronization>();
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.update(ORG, settingsWithVersion(null), ACTOR, CTX);
            commits.addAll(TransactionSynchronizationManager.getSynchronizations());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        // The read sees the old row; the write commits while the read is still compiling it.
        when(repository.findByOrganizationId(ORG)).thenAnswer(inv -> {
            commits.forEach(TransactionSynchronization::afterCommit);
            return Optional.empty();
        });
        service.compiled(ORG);

        when(repository.findByOrganizationId(ORG)).thenReturn(Optional.of(storedRow(0)));
        assertThat(service.compiled(ORG).enabled())
                .as("the stale load must not have been cached over the eviction")
                .isTrue();
    }

    @Test
    void theCacheIsEvictedOnlyAfterTheTransactionCommits() {
        when(repository.findByOrganizationId(ORG)).thenReturn(Optional.empty());
        service.compiled(ORG);
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.update(ORG, settingsWithVersion(null), ACTOR, CTX);
            service.compiled(ORG);
            verify(repository, times(2)).findByOrganizationId(ORG);

            TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        service.compiled(ORG);
        verify(repository, times(3)).findByOrganizationId(ORG);
    }

    @Test
    void updateRejectsInvalidSettingsWithoutSaving() {
        var bad = new NetworkZoneSettings(true, true, List.of("not-an-ip"), List.of(), List.of(), null, null);

        assertThatThrownBy(() -> service.update(ORG, bad, ACTOR, CTX))
                .isInstanceOf(NetworkZoneSettingsInvalidException.class);
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void compiledIsCachedUntilTheTtlRunsOut() {
        when(repository.findByOrganizationId(ORG)).thenReturn(Optional.empty());

        service.compiled(ORG);
        service.compiled(ORG);
        verify(repository, times(1)).findByOrganizationId(ORG);

        clock.advance(DefaultNetworkZoneSettingsService.CACHE_TTL.plusSeconds(1));
        service.compiled(ORG);
        verify(repository, times(2)).findByOrganizationId(ORG);
    }

    @Test
    void anInvalidStoredRowFailsClosed() {
        var stored = new NetworkZoneSettingsEntity();
        stored.setOrganizationId(ORG);
        stored.setTrustedProxies(new String[] {"garbage"});
        stored.setUnmatchedEnvironments(new String[] {"DEVELOPMENT"});
        when(repository.findByOrganizationId(ORG)).thenReturn(Optional.of(stored));

        var compiled = service.compiled(ORG);

        assertThat(compiled.enabled()).isTrue();
        assertThat(compiled.restrictAdmins()).isTrue();
        assertThat(compiled.resolve("172.20.0.1", List.of()).allows(DatasourceEnvironment.DEVELOPMENT)).isFalse();
    }

    @Test
    void unreadableStoredZonesAlsoFailClosed() {
        var stored = new NetworkZoneSettingsEntity();
        stored.setOrganizationId(ORG);
        stored.setZones("{not json");
        when(repository.findByOrganizationId(ORG)).thenReturn(Optional.of(stored));

        var compiled = service.compiled(ORG);

        assertThat(compiled.enabled()).isTrue();
    }

    private static NetworkZoneSettings settingsWithVersion(Long version) {
        return new NetworkZoneSettings(false, true, List.of(), List.of(), List.of(), null, version);
    }

    private static NetworkZoneSettingsEntity storedRow(long version) {
        var row = new NetworkZoneSettingsEntity();
        row.setId(UUID.randomUUID());
        row.setOrganizationId(ORG);
        row.setEnabled(true);
        row.setTrustedProxies(new String[] {"10.0.0.5"});
        row.setVersion(version);
        return row;
    }

    static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
