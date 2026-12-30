package com.bablsoft.accessflow.scim.internal;

import com.bablsoft.accessflow.core.api.ConfigurationArea;
import com.bablsoft.accessflow.core.api.ConfigurationAreaState;
import com.bablsoft.accessflow.core.api.ConfigurationCheck;
import com.bablsoft.accessflow.core.api.ConfigurationFinding;
import com.bablsoft.accessflow.core.api.ConfigurationHealthContributor;
import com.bablsoft.accessflow.scim.internal.persistence.repo.ScimConfigRepository;
import com.bablsoft.accessflow.scim.internal.persistence.repo.ScimTokenRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Reports SCIM provisioning that is switched on but that no IdP can authenticate to (#1464). */
@Component
@RequiredArgsConstructor
class ScimHealthContributor implements ConfigurationHealthContributor {

    private final ScimConfigRepository scimConfigRepository;
    private final ScimTokenRepository scimTokenRepository;

    @Override
    public Set<ConfigurationCheck> checks() {
        return Set.of(ConfigurationCheck.SCIM_ENABLED_WITHOUT_TOKEN);
    }

    @Override
    public List<ConfigurationAreaState> areas(UUID organizationId) {
        return List.of(new ConfigurationAreaState(ConfigurationArea.SCIM,
                scimConfigRepository.findByOrganizationId(organizationId).isPresent()));
    }

    @Override
    public List<ConfigurationFinding> findings(UUID organizationId) {
        if (!scimConfigRepository.existsByOrganizationIdAndEnabledTrue(organizationId)
                || scimTokenRepository.existsByOrganizationIdAndRevokedAtIsNull(organizationId)) {
            return List.of();
        }
        return List.of(new ConfigurationFinding(
                ConfigurationCheck.SCIM_ENABLED_WITHOUT_TOKEN, null, null, null));
    }
}
