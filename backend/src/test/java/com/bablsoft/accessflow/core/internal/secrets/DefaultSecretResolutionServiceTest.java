package com.bablsoft.accessflow.core.internal.secrets;

import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.InvalidSecretReferenceException;
import com.bablsoft.accessflow.core.api.SecretProviderDisabledException;
import com.bablsoft.accessflow.core.api.SecretResolutionException;
import com.bablsoft.accessflow.core.events.SecretReferenceResolutionFailedEvent;
import com.bablsoft.accessflow.core.events.SecretReferenceResolvedEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.MessageSource;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultSecretResolutionServiceTest {

    private static final UUID DS_ID = UUID.randomUUID();
    private static final UUID ORG_ID = UUID.randomUUID();

    @Mock
    private SecretStore vaultStore;
    @Mock
    private CredentialEncryptionService encryptionService;
    @Mock
    private ApplicationEventPublisher eventPublisher;
    @Mock
    private MessageSource messageSource;

    private DefaultSecretResolutionService service;

    @BeforeEach
    void setUp() {
        lenient().when(vaultStore.providerId()).thenReturn("vault");
        lenient().when(messageSource.getMessage(eq("error.secret_resolution_failed"), any(), any()))
                .thenAnswer(inv -> "resolution failed: " + ((Object[]) inv.getArgument(1))[0]);
        service = new DefaultSecretResolutionService(
                List.of(vaultStore), encryptionService, eventPublisher, messageSource);
    }

    @Test
    void nonReferenceFallsBackToAesDecryptionWithoutEvents() {
        when(encryptionService.decrypt("ciphertext")).thenReturn("plaintext");

        assertThat(service.resolve("ciphertext", DS_ID, ORG_ID)).isEqualTo("plaintext");

        verifyNoInteractions(eventPublisher);
        verify(vaultStore, never()).fetch(any());
    }

    @Test
    void referenceIsFetchedFromStoreAndSuccessEventPublished() {
        when(vaultStore.fetch(any())).thenReturn("s3cret");

        var value = service.resolve("vault:secret/prod/db#password", DS_ID, ORG_ID);

        assertThat(value).isEqualTo("s3cret");
        verifyNoInteractions(encryptionService);
        var captor = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue()).isEqualTo(new SecretReferenceResolvedEvent(
                "vault", "vault:secret/prod/db#password", DS_ID, ORG_ID));
    }

    @Test
    void contextlessResolvePublishesEventWithNullIds() {
        when(vaultStore.fetch(any())).thenReturn("s3cret");

        service.resolve("vault:secret/prod/db#password");

        verify(eventPublisher).publishEvent(new SecretReferenceResolvedEvent(
                "vault", "vault:secret/prod/db#password", null, null));
    }

    @Test
    void resolvedValuesAreNeverCached() {
        when(vaultStore.fetch(any())).thenReturn("s3cret");

        service.resolve("vault:secret/prod/db#password", DS_ID, ORG_ID);
        service.resolve("vault:secret/prod/db#password", DS_ID, ORG_ID);

        verify(vaultStore, times(2)).fetch(any());
    }

    @Test
    void disabledProviderAtResolveTimeFailsWithEvent() {
        assertThatThrownBy(() -> service.resolve("aws:my-secret", DS_ID, ORG_ID))
                .isInstanceOf(SecretResolutionException.class)
                .hasMessage("resolution failed: aws");

        verify(eventPublisher).publishEvent(new SecretReferenceResolutionFailedEvent(
                "aws", "aws:<redacted>", DS_ID, ORG_ID, "provider not enabled"));
    }

    @Test
    void storeFetchFailureWrapsIntoResolutionExceptionWithEvent() {
        when(vaultStore.fetch(any())).thenThrow(new SecretStoreFetchException("boom"));

        assertThatThrownBy(() -> service.resolve("vault:secret/prod/db#password", DS_ID, ORG_ID))
                .isInstanceOf(SecretResolutionException.class)
                .hasMessage("resolution failed: vault");

        verify(eventPublisher).publishEvent(new SecretReferenceResolutionFailedEvent(
                "vault", "vault:<redacted>", DS_ID, ORG_ID, "boom"));
    }

    // A real password that starts with a provider prefix is stored as a reference and fails here.
    @Test
    void failedResolutionNeverEchoesTheReferenceText() {
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory
                .getLogger(DefaultSecretResolutionService.class);
        var appender = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        when(vaultStore.fetch(any())).thenThrow(new SecretStoreFetchException("Vault read failed",
                new IllegalStateException("Status 403 Forbidden [Summer/data/2026]: denied")));
        try {
            assertThatThrownBy(() -> service.resolve("vault:Summer/2026#Pa55word", DS_ID, ORG_ID))
                    .isInstanceOf(SecretResolutionException.class)
                    .satisfies(ex -> {
                        var thrown = (SecretResolutionException) ex;
                        assertThat(thrown.reference()).isEqualTo("vault:<redacted>");
                        assertThat(ch.qos.logback.classic.spi.ThrowableProxyUtil.asString(
                                new ch.qos.logback.classic.spi.ThrowableProxy(ex)))
                                .doesNotContain("Summer").doesNotContain("Pa55word");
                    });
        } finally {
            logger.detachAppender(appender);
        }

        verify(eventPublisher).publishEvent(new SecretReferenceResolutionFailedEvent("vault",
                "vault:<redacted>", DS_ID, ORG_ID, "Vault read failed (IllegalStateException)"));
        assertThat(appender.list).hasSize(1);
        var line = appender.list.getFirst();
        assertThat(line.getFormattedMessage())
                .contains("provider=vault").contains(DS_ID.toString())
                .contains("Vault read failed (IllegalStateException)")
                .doesNotContain("Summer").doesNotContain("Pa55word");
        assertThat(line.getThrowableProxy()).isNull();
    }

    @Test
    void malformedReferenceAtResolveTimeFailsWithEvent() {
        assertThatThrownBy(() -> service.resolve("vault:no-field", DS_ID, ORG_ID))
                .isInstanceOf(SecretResolutionException.class);

        verify(eventPublisher).publishEvent(new SecretReferenceResolutionFailedEvent(
                "vault", "vault:<redacted>", DS_ID, ORG_ID, "malformed reference"));
    }

    @Test
    void connectorResolvePublishesEventWithConnectorIdAndNoDatasource() {
        var connectorId = UUID.randomUUID();
        when(vaultStore.fetch(any())).thenReturn("api-token");

        assertThat(service.resolveForApiConnector("vault:secret/api#token", connectorId, ORG_ID))
                .isEqualTo("api-token");

        verify(eventPublisher).publishEvent(new SecretReferenceResolvedEvent(
                "vault", "vault:secret/api#token", null, ORG_ID, connectorId));
    }

    @Test
    void connectorResolveFailurePublishesEventWithConnectorId() {
        var connectorId = UUID.randomUUID();
        when(vaultStore.fetch(any())).thenThrow(new SecretStoreFetchException("boom"));

        assertThatThrownBy(() -> service.resolveForApiConnector("vault:secret/api#token", connectorId, ORG_ID))
                .isInstanceOf(SecretResolutionException.class)
                .hasMessage("resolution failed: vault");

        verify(eventPublisher).publishEvent(new SecretReferenceResolutionFailedEvent(
                "vault", "vault:<redacted>", null, ORG_ID, "boom", connectorId));
    }

    @Test
    void connectorResolveOfCiphertextDecryptsWithoutEvents() {
        when(encryptionService.decrypt("ciphertext")).thenReturn("plaintext");

        assertThat(service.resolveForApiConnector("ciphertext", UUID.randomUUID(), ORG_ID))
                .isEqualTo("plaintext");

        verifyNoInteractions(eventPublisher);
    }

    @Test
    void legacyConstructorsLeaveTheConnectorIdNull() {
        assertThat(new SecretReferenceResolvedEvent("vault", "r", DS_ID, ORG_ID).apiConnectorId()).isNull();
        assertThat(new SecretReferenceResolutionFailedEvent("vault", "r", DS_ID, ORG_ID, "e").apiConnectorId())
                .isNull();
    }

    @Test
    void isReferenceDelegatesToPrefixDetection() {
        assertThat(service.isReference("vault:secret/db#password")).isTrue();
        assertThat(service.isReference("plain-password")).isFalse();
    }

    @Test
    void validateReferenceAcceptsEnabledProvider() {
        assertThatCode(() -> service.validateReference("vault:secret/prod/db#password"))
                .doesNotThrowAnyException();
    }

    @Test
    void validateReferenceRejectsMalformedReference() {
        assertThatThrownBy(() -> service.validateReference("vault:missing-field"))
                .isInstanceOf(InvalidSecretReferenceException.class);
    }

    @Test
    void validateReferenceRejectsDisabledProvider() {
        assertThatThrownBy(() -> service.validateReference("azure:db-password"))
                .isInstanceOf(SecretProviderDisabledException.class)
                .satisfies(ex -> assertThat(((SecretProviderDisabledException) ex).provider())
                        .isEqualTo("azure"));
    }

    @Test
    void enabledProvidersReportsStableOrder() {
        var aws = org.mockito.Mockito.mock(SecretStore.class);
        when(aws.providerId()).thenReturn("aws");
        var withTwo = new DefaultSecretResolutionService(
                List.of(aws, vaultStore), encryptionService, eventPublisher, messageSource);

        assertThat(withTwo.enabledProviders()).containsExactly("vault", "aws");
        assertThat(service.enabledProviders()).containsExactly("vault");
    }
}
