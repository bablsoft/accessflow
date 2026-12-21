package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.netzone.internal.NetworkZoneRequestContext.ActiveZone;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Logs zone denials so probing from the wrong network is visible to operators, at most one line
 * per organization per {@link #INTERVAL}; the next line for that organization reports how many
 * were left out in between, so one organization's denials never hide another's.
 *
 * <p>Denials are deliberately not audited: anyone on an unlisted network could otherwise fill the
 * append-only audit log with one row per probe.
 */
@Component
@Slf4j
class NetworkZoneDenialLog {

    static final Duration INTERVAL = Duration.ofSeconds(10);
    static final int MAX_TRACKED_ORGANIZATIONS = 10_000;
    static final int MAX_ZONE_NAME_LENGTH = 100;

    private final Clock clock;
    private final Map<UUID, Window> windows = new ConcurrentHashMap<>();

    NetworkZoneDenialLog(Clock clock) {
        this.clock = clock;
    }

    /** {@code denial} is null for a refused report or export. */
    void record(ActiveZone zone, Method method, NetworkZoneAccess.Denial denial) {
        var now = clock.instant();
        if (windows.size() >= MAX_TRACKED_ORGANIZATIONS && !windows.containsKey(zone.organizationId())) {
            windows.values().removeIf(w -> !w.lastLogged().plus(INTERVAL).isAfter(now));
        }
        var suppressedBefore = new long[]{-1};
        windows.compute(zone.organizationId(), (id, current) -> {
            if (current != null && current.lastLogged().plus(INTERVAL).isAfter(now)) {
                return new Window(current.lastLogged(), current.suppressed() + 1);
            }
            suppressedBefore[0] = current == null ? 0 : current.suppressed();
            return new Window(now, 0);
        });
        if (suppressedBefore[0] < 0) {
            return;
        }
        var target = denial == null ? "incomplete scope"
                : denial.kind() == null ? "environment " + denial.environment()
                : denial.kind() + " " + denial.id();
        log.warn("Network zone denied {} for user {} of organization {} from {} (zone {}): {}; {} earlier denials "
                        + "not logged",
                method == null ? "a result" : method.getDeclaringClass().getSimpleName() + "." + method.getName(),
                zone.userId(), zone.organizationId(), zone.decision().clientIp(), sanitize(zone.decision().zone()),
                target, suppressedBefore[0]);
    }

    /** A zone name is admin-supplied: no control characters into a log line, and a bounded length. */
    static String sanitize(String value) {
        if (value == null) {
            return null;
        }
        var cut = value.length() > MAX_ZONE_NAME_LENGTH ? value.substring(0, MAX_ZONE_NAME_LENGTH) + "…" : value;
        var out = new StringBuilder(cut.length());
        cut.codePoints().forEach(cp -> out.appendCodePoint(
                Character.isISOControl(cp) || Character.getType(cp) == Character.LINE_SEPARATOR
                        || Character.getType(cp) == Character.PARAGRAPH_SEPARATOR ? '?' : cp));
        return out.toString();
    }

    int trackedOrganizations() {
        return windows.size();
    }

    private record Window(Instant lastLogged, long suppressed) {
    }
}
