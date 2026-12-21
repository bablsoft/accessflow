package com.bablsoft.accessflow.netzone.internal;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class NetworkZoneConfigurationTest {

    @Test
    @SuppressWarnings("unchecked")
    void registeringThePostProcessorNeverResolvesTheGuard() {
        ObjectProvider<NetworkZoneGuard> guard = mock(ObjectProvider.class);

        var postProcessor = NetworkZoneConfiguration.networkZoneAdvisingPostProcessor(guard);

        assertThat(postProcessor).isNotNull();
        verifyNoInteractions(guard);
    }
}
