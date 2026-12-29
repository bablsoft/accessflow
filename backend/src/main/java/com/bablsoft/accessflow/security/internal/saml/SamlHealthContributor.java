package com.bablsoft.accessflow.security.internal.saml;

import com.bablsoft.accessflow.core.api.ConfigurationArea;
import com.bablsoft.accessflow.core.api.ConfigurationAreaState;
import com.bablsoft.accessflow.core.api.ConfigurationCheck;
import com.bablsoft.accessflow.core.api.ConfigurationFinding;
import com.bablsoft.accessflow.core.api.ConfigurationHealthContributor;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.security.internal.persistence.entity.SamlConfigEntity;
import com.bablsoft.accessflow.security.internal.persistence.repo.SamlConfigRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Reports a missing, expired or soon expiring certificate of an active SAML configuration (#1464).
 *
 * <p>Reads what is stored and never asks {@link SamlSpKeyProvider} for the SP key pair: that call
 * generates and saves one when there is none.
 */
@Component
@RequiredArgsConstructor
class SamlHealthContributor implements ConfigurationHealthContributor {

    private static final Logger log = LoggerFactory.getLogger(SamlHealthContributor.class);

    private static final Duration EXPIRY_WARNING = Duration.ofDays(30);

    private final SamlConfigRepository samlConfigRepository;
    private final CredentialEncryptionService encryptionService;
    private final SamlSpKeyMaterialProperties spKeyMaterial;
    private final Clock clock;

    @Override
    public Set<ConfigurationCheck> checks() {
        return EnumSet.of(
                ConfigurationCheck.SAML_ACTIVE_WITHOUT_CERTIFICATE,
                ConfigurationCheck.SAML_IDP_CERTIFICATE_EXPIRED,
                ConfigurationCheck.SAML_SP_CERTIFICATE_EXPIRED,
                ConfigurationCheck.SAML_IDP_CERTIFICATE_EXPIRING,
                ConfigurationCheck.SAML_SP_CERTIFICATE_EXPIRING);
    }

    @Override
    public List<ConfigurationAreaState> areas(UUID organizationId) {
        return List.of(new ConfigurationAreaState(ConfigurationArea.SAML,
                samlConfigRepository.findByOrganizationId(organizationId).isPresent()));
    }

    @Override
    public List<ConfigurationFinding> findings(UUID organizationId) {
        var config = samlConfigRepository.findByOrganizationId(organizationId)
                .filter(SamlConfigEntity::isActive)
                .orElse(null);
        if (config == null) {
            return List.of();
        }
        var findings = new ArrayList<ConfigurationFinding>();
        if (isBlank(config.getSigningCertPem())) {
            findings.add(new ConfigurationFinding(
                    ConfigurationCheck.SAML_ACTIVE_WITHOUT_CERTIFICATE, null, null, null));
        } else {
            expiryFinding(organizationId, () -> encryptionService.decrypt(config.getSigningCertPem()),
                    ConfigurationCheck.SAML_IDP_CERTIFICATE_EXPIRED,
                    ConfigurationCheck.SAML_IDP_CERTIFICATE_EXPIRING).ifPresent(findings::add);
        }
        spCertificatePem(config)
                .flatMap(pem -> expiryFinding(organizationId, () -> pem,
                        ConfigurationCheck.SAML_SP_CERTIFICATE_EXPIRED,
                        ConfigurationCheck.SAML_SP_CERTIFICATE_EXPIRING))
                .ifPresent(findings::add);
        return findings;
    }

    /** The certificate {@link SamlSpKeyProvider} would use, or empty when it would generate one. */
    private Optional<String> spCertificatePem(SamlConfigEntity config) {
        if (spKeyMaterial.isConfigured()) {
            return Optional.of(spKeyMaterial.signingCertPem());
        }
        return config.getSpPrivateKeyPem() == null
                ? Optional.empty()
                : Optional.ofNullable(config.getSpCertificatePem());
    }

    private Optional<ConfigurationFinding> expiryFinding(UUID organizationId, Supplier<String> pem,
                                                         ConfigurationCheck expired, ConfigurationCheck expiring) {
        Instant expiresAt;
        try {
            expiresAt = SamlSpKeyProvider.parseCertificate(pem.get()).getNotAfter().toInstant();
        } catch (IllegalStateException ex) {
            // Unusable, whatever its date: undecryptable after a key change, or not a certificate.
            log.warn("A SAML certificate of organization {} could not be read; reporting {}: {}",
                    organizationId, expired, ex.getMessage());
            return Optional.of(new ConfigurationFinding(expired, null, null, null));
        }
        var now = clock.instant();
        if (expiresAt.isAfter(now.plus(EXPIRY_WARNING))) {
            return Optional.empty();
        }
        return Optional.of(new ConfigurationFinding(expiresAt.isAfter(now) ? expiring : expired,
                null, null, Map.of("expires_at", expiresAt.toString())));
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
