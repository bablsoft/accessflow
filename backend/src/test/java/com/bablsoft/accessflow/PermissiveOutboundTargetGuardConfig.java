package com.bablsoft.accessflow;

import com.bablsoft.accessflow.core.api.OutboundTargetGuard;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.util.Optional;

/**
 * Replaces the baseline outbound guard with one that admits every host, for integration tests whose
 * upstream is a server on {@code 127.0.0.1} — an address production always refuses (#1332).
 */
@TestConfiguration(proxyBeanMethods = false)
public class PermissiveOutboundTargetGuardConfig {

    /** The same guard for unit tests that build a component by hand. */
    public static final OutboundTargetGuard GUARD = host -> Optional.empty();

    @Bean
    @Primary
    OutboundTargetGuard permissiveOutboundTargetGuard() {
        return GUARD;
    }
}
