package com.bablsoft.accessflow.apigov.internal.scheduled;

import com.bablsoft.accessflow.apigov.api.ApiAuthMethod;
import com.bablsoft.accessflow.apigov.events.ApiConnectorSecretStaleEvent;
import com.bablsoft.accessflow.apigov.internal.ApiConnectorCredentialAgeService;
import com.bablsoft.accessflow.apigov.internal.config.ApigovCredentialProperties;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.SecretResolutionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.ApplicationEventPublisher;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Drives the job over a real {@link ApiConnectorCredentialAgeService} and an in-memory stand-in for the
 * connector table, so the once-per-episode guard is exercised rather than asserted on a mock.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ApiConnectorSecretAgeJobTest {

    private static final Instant NOW = Instant.parse("2026-12-15T03:00:00Z");
    private static final Duration MAX_AGE = Duration.ofDays(90);
    private static final Instant OLD = NOW.minus(Duration.ofDays(200));

    @Mock private ApiConnectorRepository connectorRepository;
    @Mock private CredentialEncryptionService encryptionService;
    @Mock private SecretResolutionService secretResolutionService;
    @Mock private ApplicationEventPublisher eventPublisher;

    private final List<ApiConnectorEntity> table = new ArrayList<>();
    private ApigovCredentialProperties properties;
    private ApiConnectorSecretAgeJob job;

    @BeforeEach
    void setUp() {
        properties = new ApigovCredentialProperties(null, MAX_AGE);
        var ageService = new ApiConnectorCredentialAgeService(connectorRepository, encryptionService,
                secretResolutionService, properties, eventPublisher, JsonMapper.builder().build());
        job = new ApiConnectorSecretAgeJob(connectorRepository, ageService, properties,
                Clock.fixed(NOW, ZoneOffset.UTC));
        when(secretResolutionService.isReference(any()))
                .thenAnswer(i -> i.getArgument(0) instanceof String v && v.startsWith("vault:"));
        when(connectorRepository.findSecretAgeCandidateIds(any())).thenAnswer(i -> {
            Instant threshold = i.getArgument(0);
            return table.stream()
                    .filter(c -> c.isActive() && c.getAuthMethod() != ApiAuthMethod.NONE
                            && c.getCredentialsRotatedAt() != null
                            && c.getCredentialsRotatedAt().isBefore(threshold)
                            && c.getSecretStaleNotifiedAt() == null)
                    .map(ApiConnectorEntity::getId)
                    .toList();
        });
        when(connectorRepository.findById(any())).thenAnswer(i -> table.stream()
                .filter(c -> c.getId().equals(i.getArgument(0))).findFirst());
        when(connectorRepository.markSecretStaleNotified(any(), any(), any())).thenAnswer(i -> {
            var row = table.stream().filter(c -> c.getId().equals(i.getArgument(0))).findFirst().orElseThrow();
            if (row.getSecretStaleNotifiedAt() != null
                    || !row.getCredentialsRotatedAt().equals(i.getArgument(1))) {
                return 0;
            }
            row.setSecretStaleNotifiedAt(i.getArgument(2));
            return 1;
        });
    }

    private ApiConnectorEntity add(ApiAuthMethod method, String clientSecret) {
        var entity = new ApiConnectorEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(UUID.randomUUID());
        entity.setAuthMethod(method);
        entity.setOauth2ClientSecretEncrypted(clientSecret);
        entity.setCredentialsRotatedAt(OLD);
        entity.setActive(true);
        table.add(entity);
        return entity;
    }

    @Test
    void queriesWithTheMaxAgeThreshold() {
        job.run();

        verify(connectorRepository).findSecretAgeCandidateIds(NOW.minus(MAX_AGE));
    }

    @Test
    void staleNeverNotifiedConnectorFiresOnceAndIsStamped() {
        var stale = add(ApiAuthMethod.OAUTH2_CLIENT_CREDENTIALS, "ENC");

        job.run();
        job.run();

        assertThat(stale.getSecretStaleNotifiedAt()).isEqualTo(NOW);
        verify(eventPublisher, times(1)).publishEvent(
                new ApiConnectorSecretStaleEvent(stale.getId(), stale.getOrganizationId(), OLD));
    }

    @Test
    void alreadyNotifiedConnectorIsSilent() {
        var stale = add(ApiAuthMethod.OAUTH2_CLIENT_CREDENTIALS, "ENC");
        stale.setSecretStaleNotifiedAt(NOW.minus(Duration.ofDays(3)));

        job.run();

        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void allReferenceAndNoneConnectorsAreSkipped() {
        var referenced = add(ApiAuthMethod.OAUTH2_CLIENT_CREDENTIALS, "vault:secret/idp#secret");
        var none = add(ApiAuthMethod.NONE, "ENC");

        job.run();

        assertThat(referenced.getSecretStaleNotifiedAt()).isNull();
        assertThat(none.getSecretStaleNotifiedAt()).isNull();
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void rotationClearsTheMarkerSoTheNextEpisodeFiresAgain() {
        var stale = add(ApiAuthMethod.OAUTH2_CLIENT_CREDENTIALS, "ENC");
        job.run();

        // markCredentialsRotated: new stamp, marker cleared — then the new secret ages out too.
        stale.setCredentialsRotatedAt(OLD.plus(Duration.ofDays(1)));
        stale.setSecretStaleNotifiedAt(null);
        job.run();

        verify(eventPublisher, times(2)).publishEvent(any(ApiConnectorSecretStaleEvent.class));
    }

    @Test
    void oneFailingRowDoesNotStopTheSweep() {
        var ageService = mock(ApiConnectorCredentialAgeService.class);
        var failing = UUID.randomUUID();
        var healthy = UUID.randomUUID();
        when(connectorRepository.findSecretAgeCandidateIds(any())).thenReturn(List.of(failing, healthy));
        when(ageService.notifyIfStale(failing, NOW)).thenThrow(new IllegalStateException("boom"));
        when(ageService.notifyIfStale(healthy, NOW)).thenReturn(true);
        var isolated = new ApiConnectorSecretAgeJob(connectorRepository, ageService, properties,
                Clock.fixed(NOW, ZoneOffset.UTC));

        isolated.run();

        verify(ageService).notifyIfStale(healthy, NOW);
    }
}
