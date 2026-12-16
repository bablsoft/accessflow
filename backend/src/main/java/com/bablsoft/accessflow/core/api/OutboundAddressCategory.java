package com.bablsoft.accessflow.core.api;

/**
 * What kind of network an address belongs to, as {@link OutboundAddressClassifier} reports it. An
 * address may fall into several categories, and into none when it is publicly routable.
 */
public enum OutboundAddressCategory {
    /** {@code 127.0.0.0/8}, {@code ::1}, {@code localhost} and {@code *.localhost}. */
    LOOPBACK,
    /** {@code 0.0.0.0/8} and {@code ::}. */
    UNSPECIFIED,
    /** {@code 169.254.0.0/16} and {@code fe80::/10}. */
    LINK_LOCAL,
    /** A cloud instance-metadata endpoint. */
    METADATA,
    /** RFC 1918, unique-local {@code fc00::/7} and site-local {@code fec0::/10}. */
    PRIVATE,
    /** Carrier-grade NAT, {@code 100.64.0.0/10}. */
    CGNAT,
    /** Protocol assignments, documentation and benchmarking ranges, {@code 240.0.0.0/4}. */
    RESERVED,
    /** {@code 224.0.0.0/4} and {@code ff00::/8}. */
    MULTICAST
}
