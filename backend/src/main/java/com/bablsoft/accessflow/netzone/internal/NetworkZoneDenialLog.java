package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.netzone.internal.NetworkZoneRequestContext.ActiveZone;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Logs zone denials so probing from the wrong network is visible to operators, at most one line
 * per {@link #INTERVAL}; the next line reports how many were left out in between.
 */
@Component
@Slf4j
class NetworkZoneDenialLog {

    static final Duration INTERVAL = Duration.ofSeconds(10);

    private final Clock clock;
    private final AtomicReference<Instant> lastLogged = new AtomicReference<>(Instant.MIN);
    private final AtomicLong suppressed = new AtomicLong();

    NetworkZoneDenialLog() {
        this(Clock.systemUTC());
    }

    NetworkZoneDenialLog(Clock clock) {
        this.clock = clock;
    }

    /** {@code denial} is null for a refused report or export. */
    void record(ActiveZone zone, Method method, NetworkZoneAccess.Denial denial) {
        var now = clock.instant();
        var previous = lastLogged.get();
        if (previous.plus(INTERVAL).isAfter(now) || !lastLogged.compareAndSet(previous, now)) {
            suppressed.incrementAndGet();
            return;
        }
        var target = denial == null ? "incomplete scope"
                : denial.kind() == null ? "environment " + denial.environment()
                : denial.kind() + " " + denial.id();
        log.warn("Network zone denied {} for user {} of organization {} from {} (zone {}): {}; {} earlier denials "
                        + "not logged",
                method == null ? "a result" : method.getDeclaringClass().getSimpleName() + "." + method.getName(),
                zone.userId(), zone.organizationId(), zone.decision().clientIp(), zone.decision().zone(), target,
                suppressed.getAndSet(0));
    }
}
