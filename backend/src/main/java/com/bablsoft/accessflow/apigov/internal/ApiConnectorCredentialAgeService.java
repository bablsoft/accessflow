package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiAuthMethod;
import com.bablsoft.accessflow.apigov.events.ApiConnectorSecretStaleEvent;
import com.bablsoft.accessflow.apigov.internal.config.ApigovCredentialProperties;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.SecretResolutionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Credential age (#1019): the one "is this connector's secret stale" predicate, shared by the read
 * view's {@code credentials_stale} flag and {@code ApiConnectorSecretAgeJob}, plus the job's
 * once-per-episode notify step.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ApiConnectorCredentialAgeService {

    private static final TypeReference<Map<String, String>> MAP_TYPE = new TypeReference<>() {
    };

    private final ApiConnectorRepository connectorRepository;
    private final CredentialEncryptionService encryptionService;
    private final SecretResolutionService secretResolutionService;
    private final ApigovCredentialProperties properties;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;

    /**
     * Stale = an auth method, secrets last set before {@code now - secretMaxAge}, and at least one
     * secret AccessFlow itself stores. A connector whose secrets are all references is never stale —
     * the store owns their rotation. The reference check runs only once the age check has passed,
     * because it decrypts the credentials blob — so a read decrypts only for an over-age connector.
     */
    public boolean isStale(ApiConnectorEntity connector, Instant now) {
        var rotatedAt = connector.getCredentialsRotatedAt();
        if (connector.getAuthMethod() == null || connector.getAuthMethod() == ApiAuthMethod.NONE
                || rotatedAt == null || !rotatedAt.isBefore(now.minus(properties.secretMaxAge()))) {
            return false;
        }
        return holdsLocalSecret(connector);
    }

    /**
     * Notifies once for a stale connector: re-checks the predicate, then wins the
     * {@code secret_stale_notified_at} guard before publishing. Returns whether the event was published.
     */
    @Transactional
    public boolean notifyIfStale(UUID connectorId, Instant now) {
        var connector = connectorRepository.findById(connectorId).orElse(null);
        if (connector == null || !connector.isActive() || connector.getSecretStaleNotifiedAt() != null
                || !isStale(connector, now)) {
            return false;
        }
        if (connectorRepository.markSecretStaleNotified(connectorId, connector.getCredentialsRotatedAt(), now) != 1) {
            return false;
        }
        eventPublisher.publishEvent(new ApiConnectorSecretStaleEvent(connector.getId(),
                connector.getOrganizationId(), connector.getCredentialsRotatedAt()));
        return true;
    }

    private boolean holdsLocalSecret(ApiConnectorEntity connector) {
        var scalarLocal = Stream.of(connector.getOauth2ClientSecretEncrypted(),
                        connector.getOauth2RefreshTokenEncrypted(), connector.getOauth2PasswordEncrypted(),
                        connector.getMtlsClientKeyEncrypted())
                .anyMatch(this::isLocal);
        return scalarLocal || credentialsHoldLocalValue(connector);
    }

    private boolean credentialsHoldLocalValue(ApiConnectorEntity connector) {
        var stored = connector.getAuthCredentialsEncrypted();
        if (stored == null || stored.isBlank()) {
            return false;
        }
        try {
            var values = objectMapper.readValue(encryptionService.decrypt(stored), MAP_TYPE).values();
            return values.stream().anyMatch(this::isLocal);
        } catch (IllegalStateException | JacksonException ex) {
            // An unreadable blob is still a stored secret: warn rather than stay silent.
            log.warn("Could not read stored credentials of API connector {} for the age check",
                    connector.getId());
            return true;
        }
    }

    private boolean isLocal(String value) {
        return value != null && !value.isBlank() && !secretResolutionService.isReference(value);
    }
}
