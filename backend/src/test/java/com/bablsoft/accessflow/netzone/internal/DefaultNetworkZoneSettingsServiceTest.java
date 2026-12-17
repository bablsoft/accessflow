package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.core.api.DatasourceEnvironment;
import com.bablsoft.accessflow.netzone.api.NetworkZoneRule;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettings;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsConcurrentUpdateException;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsInvalidException;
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
import java.util.List;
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
    private final ObjectMapper objectMapper = JsonMapper.builder().build();
    private MutableClock clock;
    private DefaultNetworkZoneSettingsService service;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-12-15T00:00:00Z"));
        service = new DefaultNetworkZoneSettingsService(repository, objectMapper, clock);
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
                        List.of("development", "DEVELOPMENT"))), List.of("unset"), null, null), ACTOR);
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
                null, 3L), ACTOR);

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

        assertThatThrownBy(() -> service.update(ORG, settingsWithVersion(3L), ACTOR))
                .isInstanceOf(NetworkZoneSettingsConcurrentUpdateException.class);
        assertThatThrownBy(() -> service.update(ORG, settingsWithVersion(null), ACTOR))
                .as("a client that read the defaults must not overwrite a row saved since")
                .isInstanceOf(NetworkZoneSettingsConcurrentUpdateException.class);
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void aVersionWithNoStoredRowIsAConflict() {
        when(repository.findByOrganizationId(ORG)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.update(ORG, settingsWithVersion(0L), ACTOR))
                .isInstanceOf(NetworkZoneSettingsConcurrentUpdateException.class);
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void losingARaceOnSaveIsAConflict() {
        when(repository.findByOrganizationId(ORG)).thenReturn(Optional.empty(), Optional.of(storedRow(0)));
        when(repository.saveAndFlush(any()))
                .thenThrow(new DataIntegrityViolationException("uq organization_id"))
                .thenThrow(new ObjectOptimisticLockingFailureException(NetworkZoneSettingsEntity.class, ORG));

        assertThatThrownBy(() -> service.update(ORG, settingsWithVersion(null), ACTOR))
                .isInstanceOf(NetworkZoneSettingsConcurrentUpdateException.class);
        assertThatThrownBy(() -> service.update(ORG, settingsWithVersion(0L), ACTOR))
                .isInstanceOf(NetworkZoneSettingsConcurrentUpdateException.class);
    }

    @Test
    void theCacheIsEvictedOnlyAfterTheTransactionCommits() {
        when(repository.findByOrganizationId(ORG)).thenReturn(Optional.empty());
        service.compiled(ORG);
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.update(ORG, settingsWithVersion(null), ACTOR);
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

        assertThatThrownBy(() -> service.update(ORG, bad, ACTOR))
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
