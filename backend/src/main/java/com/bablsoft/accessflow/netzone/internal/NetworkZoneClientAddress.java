package com.bablsoft.accessflow.netzone.internal;

import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.cloud.CloudPlatform;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Reads where a request came from in a way no forwarded-header processing in front of the
 * application can change. On Tomcat the {@code NetworkZonePeerValve} runs first in the engine
 * pipeline and records the socket peer and the {@code X-Forwarded-For} values exactly as received,
 * before {@code RemoteIpValve} or {@code ForwardedHeaderFilter} rewrite them. Without that record,
 * {@code getRemoteAddr()} is used only when nothing rewrites it (forward-headers strategy
 * {@code none}, or unset with no cloud platform that switches it on); otherwise the address is
 * unknown and classification fails closed.
 */
@Component
@Slf4j
public class NetworkZoneClientAddress {

    public static final String FORWARDED_FOR = "X-Forwarded-For";
    public static final String PEER_ATTRIBUTE = NetworkZoneClientAddress.class.getName() + ".peer";
    public static final String FORWARDED_FOR_ATTRIBUTE = NetworkZoneClientAddress.class.getName() + ".forwardedFor";

    /** At most one "cannot read the client address" line per interval; it fires on every request. */
    static final Duration WARN_INTERVAL = Duration.ofMinutes(1);

    private final boolean remoteAddrIsPeer;
    private final Clock clock;
    private final AtomicReference<Instant> lastWarned = new AtomicReference<>(Instant.MIN);
    private final AtomicLong suppressedWarnings = new AtomicLong();

    public NetworkZoneClientAddress(Environment environment, Clock clock) {
        this.remoteAddrIsPeer = remoteAddrIsPeer(environment);
        this.clock = clock;
    }

    /** What the request carried, or empty when the socket peer cannot be known for certain. */
    public Optional<Observed> read(HttpServletRequest request) {
        if (request.getAttribute(PEER_ATTRIBUTE) instanceof String peer) {
            return Optional.of(new Observed(peer, recordedForwardedFor(request)));
        }
        if (remoteAddrIsPeer) {
            return Optional.of(new Observed(request.getRemoteAddr(),
                    Collections.list(request.getHeaders(FORWARDED_FOR))));
        }
        warnUnreadable();
        return Optional.empty();
    }

    private void warnUnreadable() {
        var now = clock.instant();
        var previous = lastWarned.get();
        if (previous.plus(WARN_INTERVAL).isAfter(now) || !lastWarned.compareAndSet(previous, now)) {
            suppressedWarnings.incrementAndGet();
            return;
        }
        log.warn("Network zones cannot read the client address: forwarded headers are applied in front "
                + "of the application and the Tomcat peer valve did not run; denying by zone ({} earlier "
                + "occurrences not logged)", suppressedWarnings.getAndSet(0));
    }

    /** Whether {@code getRemoteAddr()} is the socket peer under this configuration. */
    static boolean remoteAddrIsPeer(Environment environment) {
        var strategy = Binder.get(environment).bind("server.forward-headers-strategy", String.class);
        if (strategy.isBound() && !strategy.get().isBlank()) {
            return "none".equals(strategy.get().trim().toLowerCase(Locale.ROOT));
        }
        var platform = CloudPlatform.getActive(environment);
        return platform == null || !platform.isUsingForwardHeaders();
    }

    @SuppressWarnings("unchecked")
    private static List<String> recordedForwardedFor(HttpServletRequest request) {
        return request.getAttribute(FORWARDED_FOR_ATTRIBUTE) instanceof List<?> values
                ? List.copyOf((List<String>) values)
                : List.of();
    }

    /**
     * @param peer         the socket peer of the request
     * @param forwardedFor every {@code X-Forwarded-For} header value as received, in arrival order
     */
    public record Observed(String peer, List<String> forwardedFor) {

        public Observed {
            forwardedFor = forwardedFor == null ? List.of() : List.copyOf(forwardedFor);
        }
    }
}
