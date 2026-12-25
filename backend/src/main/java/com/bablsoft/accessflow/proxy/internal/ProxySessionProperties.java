package com.bablsoft.accessflow.proxy.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code resetOnBorrow} (default on) clears a pooled customer-database session before each governed
 * statement, see {@link PooledSessionReset}. Turn it off only for a server that speaks the
 * PostgreSQL protocol but has no {@code DISCARD ALL}.
 */
@ConfigurationProperties("accessflow.proxy.session")
record ProxySessionProperties(Boolean resetOnBorrow) {

    ProxySessionProperties {
        if (resetOnBorrow == null) {
            resetOnBorrow = Boolean.TRUE;
        }
    }
}
