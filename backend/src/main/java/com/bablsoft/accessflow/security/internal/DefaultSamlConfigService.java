package com.bablsoft.accessflow.security.internal;

import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.security.api.SamlConfigInvalidException;
import com.bablsoft.accessflow.security.api.SamlConfigService;
import com.bablsoft.accessflow.security.api.SamlConfigView;
import com.bablsoft.accessflow.security.api.UpdateSamlConfigCommand;
import com.bablsoft.accessflow.security.internal.persistence.entity.SamlConfigEntity;
import com.bablsoft.accessflow.security.internal.persistence.repo.SamlConfigRepository;
import com.bablsoft.accessflow.security.internal.saml.SamlMetadataLocation;
import com.bablsoft.accessflow.security.internal.saml.events.SamlConfigUpdatedEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

@Service
@RequiredArgsConstructor
class DefaultSamlConfigService implements SamlConfigService {

    private final SamlConfigRepository repository;
    private final CredentialEncryptionService encryptionService;
    private final ApplicationEventPublisher eventPublisher;
    private final MessageSource messageSource;

    @Override
    @Transactional(readOnly = true)
    public SamlConfigView getOrDefault(UUID organizationId) {
        return repository.findByOrganizationId(organizationId)
                .map(this::toView)
                .orElseGet(() -> defaultView(organizationId));
    }

    @Override
    @Transactional
    public SamlConfigView update(UUID organizationId, UpdateSamlConfigCommand command) {
        var entity = repository.findByOrganizationId(organizationId)
                .orElseGet(() -> seed(organizationId));
        if (command.idpMetadataUrl() != null) {
            requireHttpMetadataUrl(command.idpMetadataUrl());
            entity.setIdpMetadataUrl(blankToNull(command.idpMetadataUrl()));
        }
        if (command.idpEntityId() != null) {
            entity.setIdpEntityId(blankToNull(command.idpEntityId()));
        }
        if (command.spEntityId() != null) {
            entity.setSpEntityId(blankToNull(command.spEntityId()));
        }
        if (command.acsUrl() != null) {
            entity.setAcsUrl(blankToNull(command.acsUrl()));
        }
        if (command.sloUrl() != null) {
            entity.setSloUrl(blankToNull(command.sloUrl()));
        }
        applySigningCert(entity, command.signingCertPem());
        if (command.attrEmail() != null && !command.attrEmail().isBlank()) {
            entity.setAttrEmail(command.attrEmail().trim());
        }
        if (command.attrDisplayName() != null && !command.attrDisplayName().isBlank()) {
            entity.setAttrDisplayName(command.attrDisplayName().trim());
        }
        if (command.attrRole() != null) {
            entity.setAttrRole(blankToNull(command.attrRole()));
        }
        if (command.attrGroups() != null) {
            entity.setAttrGroups(blankToNull(command.attrGroups()));
        }
        if (command.groupMappings() != null) {
            entity.setGroupMappings(new java.util.HashMap<>(command.groupMappings()));
        }
        if (command.defaultRole() != null) {
            entity.setDefaultRole(command.defaultRole());
        }
        if (command.active() != null) {
            entity.setActive(command.active());
        }
        entity.setUpdatedAt(Instant.now());
        var saved = repository.save(entity);
        eventPublisher.publishEvent(new SamlConfigUpdatedEvent(organizationId));
        return toView(saved);
    }

    private void requireHttpMetadataUrl(String submitted) {
        if (!submitted.isBlank() && !SamlMetadataLocation.isHttpUrl(submitted)) {
            throw new SamlConfigInvalidException(messageSource.getMessage(
                    "error.saml.metadata_url_invalid", null, LocaleContextHolder.getLocale()));
        }
    }

    private void applySigningCert(SamlConfigEntity entity, String submitted) {
        if (submitted == null || UpdateSamlConfigCommand.MASKED_CERT.equals(submitted)) {
            return;
        }
        if (submitted.isBlank()) {
            entity.setSigningCertPem(null);
            return;
        }
        entity.setSigningCertPem(encryptionService.encrypt(submitted));
    }

    private SamlConfigEntity seed(UUID organizationId) {
        var entity = new SamlConfigEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(organizationId);
        return entity;
    }

    private SamlConfigView defaultView(UUID organizationId) {
        var defaults = new SamlConfigEntity();
        var now = Instant.now();
        return new SamlConfigView(
                null,
                organizationId,
                null,
                null,
                null,
                null,
                null,
                false,
                defaults.getAttrEmail(),
                defaults.getAttrDisplayName(),
                null,
                null,
                java.util.Map.of(),
                defaults.getDefaultRole(),
                false,
                now,
                now);
    }

    private SamlConfigView toView(SamlConfigEntity entity) {
        return new SamlConfigView(
                entity.getId(),
                entity.getOrganizationId(),
                entity.getIdpMetadataUrl(),
                entity.getIdpEntityId(),
                entity.getSpEntityId(),
                entity.getAcsUrl(),
                entity.getSloUrl(),
                entity.getSigningCertPem() != null && !entity.getSigningCertPem().isBlank(),
                entity.getAttrEmail(),
                entity.getAttrDisplayName(),
                entity.getAttrRole(),
                entity.getAttrGroups(),
                entity.getGroupMappings() == null ? java.util.Map.of()
                        : java.util.Map.copyOf(entity.getGroupMappings()),
                entity.getDefaultRole(),
                entity.isActive(),
                entity.getCreatedAt(),
                entity.getUpdatedAt());
    }

    private static String blankToNull(String s) {
        return s.isBlank() ? null : s.trim();
    }
}
