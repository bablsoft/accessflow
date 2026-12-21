package com.bablsoft.accessflow.netzone.internal;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.bablsoft.accessflow.netzone.api.NetworkZoneDecision;
import com.bablsoft.accessflow.netzone.internal.NetworkZoneRequestContext.ActiveZone;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class NetworkZoneDenialLogTest {

    private static final UUID USER = UUID.randomUUID();
    private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");

    private final Logger logger = (Logger) LoggerFactory.getLogger(NetworkZoneDenialLog.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private final ActiveZone zone = new ActiveZone(new NetworkZoneDecision("172.20.0.1", "dev", Set.of("DEVELOPMENT")),
            UUID.randomUUID(), UUID.randomUUID(), new HashMap<>());

    @BeforeEach
    void attach() {
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void detach() {
        logger.detachAppender(appender);
    }

    @Test
    void logsAtMostOneLinePerIntervalAndCountsTheRest() throws NoSuchMethodException {
        var method = Object.class.getMethod("toString");
        var id = UUID.randomUUID();
        var denial = new NetworkZoneAccess.Denial(ReferenceKind.DATASOURCE, id, null);

        new NetworkZoneDenialLog(Clock.fixed(START, ZoneOffset.UTC)).record(zone, method, denial);
        var log = new NetworkZoneDenialLog(Clock.fixed(START, ZoneOffset.UTC));
        log.record(zone, method, denial);
        log.record(zone, method, denial);
        log.record(zone, method, denial);

        assertThat(appender.list).hasSize(2);
        assertThat(appender.list.getFirst().getFormattedMessage())
                .contains("Object.toString", "DATASOURCE " + id, "172.20.0.1", "zone dev", "0 earlier");
    }

    @Test
    void reportsHowManyWereLeftOutOnceTheIntervalHasPassed() {
        var clock = new MutableClock();
        var log = new NetworkZoneDenialLog(clock);

        log.record(zone, null, null);
        log.record(zone, null, new NetworkZoneAccess.Denial(null, null, "PRODUCTION"));
        log.record(zone, null, null);
        clock.now = START.plus(NetworkZoneDenialLog.INTERVAL);
        log.record(zone, null, new NetworkZoneAccess.Denial(null, null, "PRODUCTION"));

        assertThat(appender.list).hasSize(2);
        assertThat(appender.list.getFirst().getFormattedMessage()).contains("a result", "incomplete scope");
        assertThat(appender.list.get(1).getFormattedMessage())
                .contains("environment PRODUCTION", "2 earlier denials");
    }

    @Test
    void oneOrganizationsDenialsNeverHideAnothers() {
        var log = new NetworkZoneDenialLog(Clock.fixed(START, ZoneOffset.UTC));
        var other = new ActiveZone(zone.decision(), UUID.randomUUID(), UUID.randomUUID(), new HashMap<>());

        log.record(zone, null, null);
        log.record(zone, null, null);
        log.record(other, null, null);

        assertThat(appender.list).hasSize(2);
        assertThat(appender.list.get(1).getFormattedMessage())
                .contains("organization " + other.organizationId(), "0 earlier");
    }

    @Test
    void theAdminSuppliedZoneNameCannotForgeLogLines() {
        var forged = new ActiveZone(new NetworkZoneDecision("172.20.0.1", "dev\nWARN fake line\r\u2028x",
                Set.of("DEVELOPMENT")), UUID.randomUUID(), UUID.randomUUID(), new HashMap<>());

        new NetworkZoneDenialLog(Clock.fixed(START, ZoneOffset.UTC)).record(forged, null, null);

        assertThat(appender.list.getFirst().getFormattedMessage())
                .contains("zone dev?WARN fake line??x")
                .doesNotContain("\n").doesNotContain("\r");
        assertThat(NetworkZoneDenialLog.sanitize(null)).isNull();
        assertThat(NetworkZoneDenialLog.sanitize("z".repeat(500)))
                .hasSize(NetworkZoneDenialLog.MAX_ZONE_NAME_LENGTH + 1).endsWith("…");
    }

    @Test
    void idleOrganizationsAreForgottenOnceTheTableIsFull() {
        var clock = new MutableClock();
        var log = new NetworkZoneDenialLog(clock);
        var level = logger.getLevel();
        logger.setLevel(ch.qos.logback.classic.Level.OFF);
        try {
            for (int i = 0; i < NetworkZoneDenialLog.MAX_TRACKED_ORGANIZATIONS; i++) {
                log.record(new ActiveZone(zone.decision(), UUID.randomUUID(), USER, new HashMap<>()), null, null);
            }
        } finally {
            logger.setLevel(level);
        }
        assertThat(log.trackedOrganizations()).isEqualTo(NetworkZoneDenialLog.MAX_TRACKED_ORGANIZATIONS);

        clock.now = START.plus(NetworkZoneDenialLog.INTERVAL);
        log.record(zone, null, null);

        assertThat(log.trackedOrganizations()).isEqualTo(1);
    }

    private static final class MutableClock extends Clock {

        private Instant now = START;

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
