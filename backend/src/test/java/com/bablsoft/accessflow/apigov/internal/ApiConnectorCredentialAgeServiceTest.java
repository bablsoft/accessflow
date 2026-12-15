package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiAuthMethod;
import com.bablsoft.accessflow.apigov.events.ApiConnectorSecretStaleEvent;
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
import org.springframework.context.ApplicationEventPublisher;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ApiConnectorCredentialAgeServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-15T10:00:00Z");
    private static final Instant OLD = NOW.minus(Duration.ofDays(120));

    @Mock private ApiConnectorRepository connectorRepository;
    @Mock private CredentialEncryptionService encryptionService;
    @Mock private SecretResolutionService secretResolutionService;
    @Mock private ApplicationEventPublisher eventPublisher;

    private ApiConnectorCredentialAgeService service;

    @BeforeEach
    void setUp() {
        service = new ApiConnectorCredentialAgeService(connectorRepository, encryptionService,
                secretResolutionService, new ApigovCredentialProperties(null, Duration.ofDays(90)),
                eventPublisher, JsonMapper.builder().build());
        lenient().when(secretResolutionService.isReference(any()))
                .thenAnswer(i -> i.getArgument(0) instanceof String v && v.startsWith("vault:"));
    }

    private static ApiConnectorEntity connector(ApiAuthMethod method, Instant rotatedAt) {
        var entity = new ApiConnectorEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(UUID.randomUUID());
        entity.setAuthMethod(method);
        entity.setCredentialsRotatedAt(rotatedAt);
        entity.setActive(true);
        return entity;
    }

    @Test
    void oldLocallyStoredScalarSecretIsStale() {
        var entity = connector(ApiAuthMethod.OAUTH2_CLIENT_CREDENTIALS, OLD);
        entity.setOauth2ClientSecretEncrypted("ENC");

        assertThat(service.isStale(entity, NOW)).isTrue();
        verify(encryptionService, never()).decrypt(any());
    }

    @Test
    void youngSecretNoneAuthAndMissingStampAreNotStale() {
        var young = connector(ApiAuthMethod.BEARER_TOKEN, NOW.minus(Duration.ofDays(10)));
        young.setAuthCredentialsEncrypted("ENC");
        var none = connector(ApiAuthMethod.NONE, OLD);
        none.setAuthCredentialsEncrypted("ENC");
        var unstamped = connector(ApiAuthMethod.BEARER_TOKEN, null);
        unstamped.setAuthCredentialsEncrypted("ENC");
        var nullMethod = connector(null, OLD);

        assertThat(service.isStale(young, NOW)).isFalse();
        assertThat(service.isStale(none, NOW)).isFalse();
        assertThat(service.isStale(unstamped, NOW)).isFalse();
        assertThat(service.isStale(nullMethod, NOW)).isFalse();
        verify(encryptionService, never()).decrypt(any());
    }

    @Test
    void credentialsMapWithALocalValueIsStale() {
        var entity = connector(ApiAuthMethod.BASIC, OLD);
        entity.setAuthCredentialsEncrypted("ENC");
        when(encryptionService.decrypt("ENC"))
                .thenReturn("{\"username\":\"vault:secret/a#u\",\"password\":\"plain\"}");

        assertThat(service.isStale(entity, NOW)).isTrue();
    }

    @Test
    void allReferenceSecretsAreNeverStale() {
        var entity = connector(ApiAuthMethod.OAUTH2_CLIENT_CREDENTIALS, OLD);
        entity.setAuthCredentialsEncrypted("ENC");
        entity.setOauth2ClientSecretEncrypted("vault:secret/idp#secret");
        entity.setOauth2RefreshTokenEncrypted("vault:secret/idp#refresh");
        entity.setOauth2PasswordEncrypted("vault:secret/idp#password");
        entity.setMtlsClientKeyEncrypted("vault:secret/idp#key");
        when(encryptionService.decrypt("ENC")).thenReturn("{\"token\":\"vault:secret/a#t\"}");

        assertThat(service.isStale(entity, NOW)).isFalse();
    }

    @Test
    void connectorWithoutAnyStoredSecretIsNotStale() {
        var entity = connector(ApiAuthMethod.BEARER_TOKEN, OLD);
        entity.setAuthCredentialsEncrypted(" ");

        assertThat(service.isStale(entity, NOW)).isFalse();
    }

    @Test
    void unreadableCredentialsBlobCountsAsLocal() {
        var entity = connector(ApiAuthMethod.BEARER_TOKEN, OLD);
        entity.setAuthCredentialsEncrypted("ENC");
        when(encryptionService.decrypt("ENC")).thenThrow(new IllegalStateException("bad key"));

        assertThat(service.isStale(entity, NOW)).isTrue();
    }

    @Test
    void malformedCredentialsJsonCountsAsLocal() {
        var entity = connector(ApiAuthMethod.BEARER_TOKEN, OLD);
        entity.setAuthCredentialsEncrypted("ENC");
        when(encryptionService.decrypt("ENC")).thenReturn("not json");

        assertThat(service.isStale(entity, NOW)).isTrue();
    }

    @Test
    void notifyIfStaleStampsAndPublishesOnce() {
        var entity = connector(ApiAuthMethod.BEARER_TOKEN, OLD);
        entity.setMtlsClientKeyEncrypted("ENC-KEY");
        when(connectorRepository.findById(entity.getId())).thenReturn(Optional.of(entity));
        when(connectorRepository.markSecretStaleNotified(entity.getId(), OLD, NOW)).thenReturn(1);

        assertThat(service.notifyIfStale(entity.getId(), NOW)).isTrue();

        verify(eventPublisher).publishEvent(
                new ApiConnectorSecretStaleEvent(entity.getId(), entity.getOrganizationId(), OLD));
    }

    @Test
    void notifyIfStaleIsSilentWhenAnotherReplicaWonTheGuard() {
        var entity = connector(ApiAuthMethod.BEARER_TOKEN, OLD);
        entity.setOauth2PasswordEncrypted("ENC");
        when(connectorRepository.findById(entity.getId())).thenReturn(Optional.of(entity));
        when(connectorRepository.markSecretStaleNotified(entity.getId(), OLD, NOW)).thenReturn(0);

        assertThat(service.notifyIfStale(entity.getId(), NOW)).isFalse();
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void notifyIfStaleSkipsMissingInactiveAlreadyNotifiedAndFreshConnectors() {
        var missing = UUID.randomUUID();
        when(connectorRepository.findById(missing)).thenReturn(Optional.empty());
        var inactive = connector(ApiAuthMethod.BEARER_TOKEN, OLD);
        inactive.setOauth2PasswordEncrypted("ENC");
        inactive.setActive(false);
        when(connectorRepository.findById(inactive.getId())).thenReturn(Optional.of(inactive));
        var notified = connector(ApiAuthMethod.BEARER_TOKEN, OLD);
        notified.setOauth2PasswordEncrypted("ENC");
        notified.setSecretStaleNotifiedAt(NOW.minusSeconds(5));
        when(connectorRepository.findById(notified.getId())).thenReturn(Optional.of(notified));
        var fresh = connector(ApiAuthMethod.BEARER_TOKEN, NOW);
        when(connectorRepository.findById(fresh.getId())).thenReturn(Optional.of(fresh));

        assertThat(service.notifyIfStale(missing, NOW)).isFalse();
        assertThat(service.notifyIfStale(inactive.getId(), NOW)).isFalse();
        assertThat(service.notifyIfStale(notified.getId(), NOW)).isFalse();
        assertThat(service.notifyIfStale(fresh.getId(), NOW)).isFalse();
        verify(connectorRepository, never()).markSecretStaleNotified(any(), any(), any());
        verify(eventPublisher, never()).publishEvent(any());
    }
}
