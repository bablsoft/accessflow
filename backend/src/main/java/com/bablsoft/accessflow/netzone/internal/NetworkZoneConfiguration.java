package com.bablsoft.accessflow.netzone.internal;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class NetworkZoneConfiguration {

    /**
     * Static and handed only an {@link ObjectProvider}, so registering it never instantiates the
     * guard (and through it the core services) before they are proxied for transactions.
     */
    @Bean
    static NetworkZoneAdvisingPostProcessor networkZoneAdvisingPostProcessor(
            ObjectProvider<NetworkZoneGuard> guard) {
        return new NetworkZoneAdvisingPostProcessor(guard);
    }
}
