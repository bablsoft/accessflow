package com.bablsoft.accessflow.scim.internal;

import com.bablsoft.accessflow.core.api.ConfigurationArea;
import com.bablsoft.accessflow.core.api.ConfigurationAreaState;
import com.bablsoft.accessflow.core.api.ConfigurationCheck;
import com.bablsoft.accessflow.core.api.ConfigurationFinding;
import com.bablsoft.accessflow.scim.internal.persistence.entity.ScimConfigEntity;
import com.bablsoft.accessflow.scim.internal.persistence.repo.ScimConfigRepository;
import com.bablsoft.accessflow.scim.internal.persistence.repo.ScimTokenRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ScimHealthContributorTest {

    @Mock ScimConfigRepository scimConfigRepository;
    @Mock ScimTokenRepository scimTokenRepository;
    @InjectMocks ScimHealthContributor contributor;

    private final UUID orgId = UUID.randomUUID();

    @Test
    void declaresItsCheck() {
        assertThat(contributor.checks()).containsExactly(ConfigurationCheck.SCIM_ENABLED_WITHOUT_TOKEN);
    }

    @Test
    void reportsScimEnabledWithoutAnActiveToken() {
        when(scimConfigRepository.existsByOrganizationIdAndEnabledTrue(orgId)).thenReturn(true);
        when(scimTokenRepository.existsByOrganizationIdAndRevokedAtIsNull(orgId)).thenReturn(false);

        assertThat(contributor.findings(orgId)).containsExactly(new ConfigurationFinding(
                ConfigurationCheck.SCIM_ENABLED_WITHOUT_TOKEN, null, null, null));
    }

    @Test
    void acceptsScimWithAnActiveToken() {
        when(scimConfigRepository.existsByOrganizationIdAndEnabledTrue(orgId)).thenReturn(true);
        when(scimTokenRepository.existsByOrganizationIdAndRevokedAtIsNull(orgId)).thenReturn(true);

        assertThat(contributor.findings(orgId)).isEmpty();
    }

    @Test
    void reportsNothingWhileScimIsOff() {
        when(scimConfigRepository.existsByOrganizationIdAndEnabledTrue(orgId)).thenReturn(false);

        assertThat(contributor.findings(orgId)).isEmpty();
    }

    @Test
    void isConfiguredOnceSettingsWereSaved() {
        when(scimConfigRepository.findByOrganizationId(orgId))
                .thenReturn(Optional.empty(), Optional.of(new ScimConfigEntity()));

        assertThat(contributor.areas(orgId))
                .containsExactly(new ConfigurationAreaState(ConfigurationArea.SCIM, false));
        assertThat(contributor.areas(orgId))
                .containsExactly(new ConfigurationAreaState(ConfigurationArea.SCIM, true));
    }
}
