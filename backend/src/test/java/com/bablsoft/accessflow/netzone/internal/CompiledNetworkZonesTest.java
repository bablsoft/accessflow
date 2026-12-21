package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.core.api.DatasourceEnvironment;
import com.bablsoft.accessflow.netzone.api.NetworkZoneRule;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettings;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsInvalidException;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsWarning;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CompiledNetworkZonesTest {

    private static final String PROXY = "10.0.0.5";

    private static CompiledNetworkZones zones(List<String> proxies, List<NetworkZoneRule> rules,
                                              List<String> unmatched) {
        return CompiledNetworkZones.compile(new NetworkZoneSettings(true, true, proxies, rules, unmatched, null, null));
    }

    private static final List<NetworkZoneRule> DEV_AND_PROD = List.of(
            new NetworkZoneRule("dev", List.of("172.20.0.0/16"), List.of("DEVELOPMENT", "TEST")),
            new NetworkZoneRule("prod", List.of("172.30.0.0/16"), List.of("PRODUCTION")));

    @Test
    void directPeerIsJudgedByItsOwnAddressAndForwardedForIsIgnored() {
        var compiled = zones(List.of(PROXY + "/32"), DEV_AND_PROD, List.of());

        var decision = compiled.resolve("172.20.0.7", List.of("172.30.0.9"));

        assertThat(decision.clientIp()).isEqualTo("172.20.0.7");
        assertThat(decision.zone()).isEqualTo("dev");
        assertThat(decision.allows(DatasourceEnvironment.DEVELOPMENT)).isTrue();
        assertThat(decision.allows(DatasourceEnvironment.PRODUCTION)).isFalse();
    }

    @Test
    void behindATrustedProxyTheRightMostUntrustedHopWins() {
        var compiled = zones(List.of(PROXY), DEV_AND_PROD, List.of());

        // The client forged "172.30.0.9"; the proxy appended the real peer after it.
        var decision = compiled.resolve(PROXY, List.of("172.30.0.9, 172.20.0.7"));

        assertThat(decision.clientIp()).isEqualTo("172.20.0.7");
        assertThat(decision.zone()).isEqualTo("dev");
    }

    @Test
    void chainedTrustedProxiesAreSkipped() {
        var compiled = zones(List.of("10.0.0.0/8"), DEV_AND_PROD, List.of());

        assertThat(compiled.resolve("10.0.0.1", List.of("172.30.0.4", "10.0.0.2")).clientIp())
                .isEqualTo("172.30.0.4");
    }

    @Test
    void aTrustedProxyThatNamesNoClientReachesNothing() {
        // The proxy itself sits inside the prod zone, and unmatched addresses reach development:
        // neither may apply to a request whose client the proxy did not name.
        var compiled = zones(List.of("172.30.0.1"), DEV_AND_PROD, List.of("DEVELOPMENT"));

        for (var forwardedFor : java.util.Arrays.<List<String>>asList(null, List.of(), List.of(" ", ""))) {
            var decision = compiled.resolve("172.30.0.1", forwardedFor);
            assertThat(decision.clientIp()).isEqualTo("172.30.0.1");
            assertThat(decision.zone()).isNull();
            assertThat(decision.allowedEnvironments()).isEmpty();
        }
    }

    @Test
    void whenEveryHopIsATrustedProxyTheClientWrittenHopIsNotUsed() {
        var compiled = zones(List.of("172.30.0.0/24"), DEV_AND_PROD, List.of("DEVELOPMENT"));

        // Left-most is whatever the client put in the header; it must not pick the prod zone.
        var decision = compiled.resolve("172.30.0.1", List.of("172.30.0.9, 172.30.0.2"));

        assertThat(decision.zone()).isNull();
        assertThat(decision.allowedEnvironments()).isEmpty();
    }

    @Test
    void aForwardedHopThatIsNotAnAddressReachesNothing() {
        var compiled = zones(List.of(PROXY), DEV_AND_PROD, List.of("DEVELOPMENT"));

        var decision = compiled.resolve(PROXY, List.of("172.30.0.9, unknown"));

        assertThat(decision.clientIp()).isEqualTo("unknown");
        assertThat(decision.zone()).isNull();
        assertThat(decision.allowedEnvironments()).isEmpty();
    }

    @Test
    void unmatchedAddressGetsTheUnmatchedEnvironments() {
        var compiled = zones(List.of(), DEV_AND_PROD, List.of("unset"));

        var decision = compiled.resolve("198.51.100.5", List.of());

        assertThat(decision.zone()).isNull();
        assertThat(decision.allows(null)).isTrue();
        assertThat(decision.allows(DatasourceEnvironment.DEVELOPMENT)).isFalse();
    }

    @Test
    void mostSpecificBlockWinsAcrossZones() {
        var compiled = zones(List.of(), List.of(
                new NetworkZoneRule("wide", List.of("172.16.0.0/12"), List.of("DEVELOPMENT")),
                new NetworkZoneRule("narrow", List.of("172.30.0.0/16"), List.of("PRODUCTION"))), List.of());

        assertThat(compiled.resolve("172.30.0.10", List.of()).zone()).isEqualTo("narrow");
        assertThat(compiled.resolve("172.17.0.10", List.of()).zone()).isEqualTo("wide");
    }

    @Test
    void rejectsTheSameBlockInTwoZones() {
        var rules = List.of(
                new NetworkZoneRule("dev", List.of("172.20.0.0/16"), List.of("DEVELOPMENT")),
                new NetworkZoneRule("prod", List.of("172.20.0.0/16"), List.of("PRODUCTION")));

        assertThatThrownBy(() -> zones(List.of(), rules, List.of()))
                .isInstanceOfSatisfying(NetworkZoneSettingsInvalidException.class, ex -> {
                    assertThat(ex.code()).isEqualTo(CompiledNetworkZones.DUPLICATE_CIDR);
                    assertThat(ex.value()).isEqualTo("172.20.0.0/16");
                });
        assertThatThrownBy(() -> zones(List.of(), List.of(
                new NetworkZoneRule("a", List.of("FD00::/8"), List.of("DEVELOPMENT")),
                new NetworkZoneRule("b", List.of("fd00::/8"), List.of("PRODUCTION"))), List.of()))
                .isInstanceOf(NetworkZoneSettingsInvalidException.class);
    }

    @Test
    void repeatingABlockInsideOneZoneIsHarmless() {
        var compiled = zones(List.of(), List.of(
                new NetworkZoneRule("dev", List.of("FD00::/8", "fd00::/8"), List.of("DEVELOPMENT"))), List.of());

        assertThat(compiled.resolve("fd00::1", List.of()).zone()).isEqualTo("dev");
    }

    @Test
    void exposesTheSettingsFlags() {
        var settings = new NetworkZoneSettings(true, false, List.of(), List.of(), List.of(), null, null);
        var compiled = CompiledNetworkZones.compile(settings);
        assertThat(compiled.enabled()).isTrue();
        assertThat(compiled.restrictAdmins()).isFalse();
        assertThat(compiled.settings()).isSameAs(settings);
    }

    @Test
    void rejectsInvalidSettingsWithAStableReason() {
        assertReason(zonesCall(List.of("nope"), List.of(), List.of()), CompiledNetworkZones.INVALID_CIDR);
        assertReason(zonesCall(List.of(), List.of(new NetworkZoneRule("a", List.of("10.0.0.0/8"),
                List.of("PROD")))), CompiledNetworkZones.UNKNOWN_ENVIRONMENT);
        assertReason(zonesCall(List.of(), List.of(new NetworkZoneRule(" ", List.of(), List.of()))),
                CompiledNetworkZones.INVALID_ZONE_NAME);
        assertReason(zonesCall(List.of(), List.of(new NetworkZoneRule(null, List.of(), List.of()))),
                CompiledNetworkZones.INVALID_ZONE_NAME);
        assertReason(zonesCall(List.of(), List.of(new NetworkZoneRule("x".repeat(65), List.of(), List.of()))),
                CompiledNetworkZones.INVALID_ZONE_NAME);
        assertReason(zonesCall(List.of(), List.of(new NetworkZoneRule("Dev", List.of(), List.of()),
                new NetworkZoneRule("dev", List.of(), List.of()))), CompiledNetworkZones.DUPLICATE_ZONE_NAME);
    }

    @Test
    void refusesATrustedProxyThatCoversEveryAddress() {
        assertReason(zonesCall(List.of("0.0.0.0/0"), List.of()), CompiledNetworkZones.TRUSTED_PROXY_TOO_BROAD);
        assertReason(zonesCall(List.of("::/0"), List.of()), CompiledNetworkZones.TRUSTED_PROXY_TOO_BROAD);
    }

    @Test
    void refusesTrustedProxiesThatTogetherCoverEveryAddress() {
        assertTooBroad(List.of("0.0.0.0/1", "128.0.0.0/1"), "0.0.0.0/1, 128.0.0.0/1");
        assertTooBroad(List.of("::/1", "8000::/1"), "::/1, 8000::/1");
        assertTooBroad(List.of("0.0.0.0/1", "128.0.0.0/2", "192.0.0.0/2"), "0.0.0.0/1, 128.0.0.0/2, 192.0.0.0/2");
        // Blocks inside another one (and the same block written twice) are counted once.
        assertTooBroad(List.of("10.0.0.0/8", "0.0.0.0/1", "10.0.0.5", "128.0.0.0/1", "128.0.0.0/1"),
                "0.0.0.0/1, 128.0.0.0/1");
        assertTooBroad(List.of(PROXY, "0.0.0.0/0"), "0.0.0.0/0");
        // An IPv4-mapped IPv6 block is an IPv4 block, and an equal spelling is counted once.
        assertTooBroad(List.of("::ffff:0.0.0.0/1", "128.0.0.0/1"), "::ffff:0.0.0.0/1, 128.0.0.0/1");
        assertTooBroad(List.of("0.0.0.0/1", "::ffff:0.0.0.0/1", "128.0.0.0/1"), "0.0.0.0/1, 128.0.0.0/1");
    }

    @Test
    void acceptsTrustedProxiesThatLeaveAddressesUncovered() {
        var zones = zones(List.of("0.0.0.0/1", "128.0.0.0/2", "192.0.0.0/3", "0.0.0.0/2"), List.of(), List.of());
        assertThat(zones.warnings()).hasSize(4);

        // Each family on its own: half of IPv4 plus half of IPv6 covers neither.
        zones(List.of("0.0.0.0/1", "8000::/1"), List.of(), List.of());
    }

    @Test
    void listsVeryBroadTrustedProxiesForAWarning() {
        var zones = zones(List.of("10.0.0.0/8", "10.0.0.0/7", "fd00::/32", "fd00::/31", PROXY), List.of(),
                List.of());

        assertThat(zones.warnings()).containsExactly(
                new NetworkZoneSettingsWarning(CompiledNetworkZones.TRUSTED_PROXY_BROAD, "10.0.0.0/7"),
                new NetworkZoneSettingsWarning(CompiledNetworkZones.TRUSTED_PROXY_BROAD, "fd00::/31"));
        assertThat(zones(List.of(PROXY), List.of(), List.of()).warnings()).isEmpty();
    }

    private static void assertTooBroad(List<String> proxies, String value) {
        assertThatThrownBy(() -> zones(proxies, List.of(), List.of()))
                .isInstanceOfSatisfying(NetworkZoneSettingsInvalidException.class, ex -> {
                    assertThat(ex.code()).isEqualTo(CompiledNetworkZones.TRUSTED_PROXY_TOO_BROAD);
                    assertThat(ex.value()).isEqualTo(value);
                });
    }

    @Test
    void forwardedHopsWithAPortOrAZoneIdAreReadAsTheBareAddress() {
        var zones = zones(List.of(PROXY, "fd00::5"), DEV_AND_PROD, List.of());

        assertThat(zones.resolve(PROXY, List.of("172.20.0.7:5678")).zone()).isEqualTo("dev");
        assertThat(zones.resolve(PROXY, List.of("[172.30.0.7]:443")).zone()).isEqualTo("prod");
        assertThat(zones.resolve(PROXY, List.of("[fd00::5]:8443, 172.20.0.9")).clientIp()).isEqualTo("172.20.0.9");
        assertThat(zones.resolve(PROXY, List.of("fe80::1%eth0")).clientIp()).isEqualTo("fe80::1");
        assertThat(zones.resolve("fd00::5%2", List.of("172.30.0.1")).zone())
                .as("the peer's zone id is dropped before the trusted-proxy check").isEqualTo("prod");
        assertThat(zones.resolve(PROXY, List.of("172.20.0.7:port")).zone())
                .as("a malformed port is not stripped and matches nothing").isNull();
        assertThat(CompiledNetworkZones.normalizeAddress("[fd00::1]x")).isEqualTo("[fd00::1]x");
        assertThat(CompiledNetworkZones.normalizeAddress("172.20.0.7:1234567")).isEqualTo("172.20.0.7:1234567");
        assertThat(CompiledNetworkZones.normalizeAddress(" [fd00::1] ")).isEqualTo("fd00::1");
    }

    @Test
    void anUnknownPeerReachesNothingNotEvenTheUnmatchedEnvironments() {
        var zones = zones(List.of(PROXY), DEV_AND_PROD, List.of("DEVELOPMENT"));

        var decision = zones.resolve(null, List.of("172.20.0.7"));

        assertThat(decision.clientIp()).isNull();
        assertThat(decision.allowedEnvironments()).isEmpty();
        assertThat(zones.ignoresForwardedFor(null, List.of("172.20.0.7"))).isFalse();
    }

    private static Runnable zonesCall(List<String> proxies, List<NetworkZoneRule> rules) {
        return zonesCall(proxies, rules, List.of());
    }

    private static Runnable zonesCall(List<String> proxies, List<NetworkZoneRule> rules, List<String> unmatched) {
        return () -> zones(proxies, rules, unmatched);
    }

    private static void assertReason(Runnable call, String reason) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(NetworkZoneSettingsInvalidException.class,
                ex -> assertThat(ex.code()).isEqualTo(reason));
    }

    @Test
    void reportsAForwardedHeaderFromAnUntrustedPeer() {
        var zones = TestZones.compiled(true, true);

        assertThat(zones.ignoresForwardedFor("192.0.2.10", List.of("172.20.0.7"))).isTrue();
        assertThat(zones.ignoresForwardedFor(TestZones.PROXY, List.of("172.20.0.7"))).isFalse();
        assertThat(zones.ignoresForwardedFor("192.0.2.10", List.of())).isFalse();
        assertThat(zones.ignoresForwardedFor("192.0.2.10", null)).isFalse();
        assertThat(zones.ignoresForwardedFor("192.0.2.10", java.util.Arrays.asList(null, ""))).isFalse();
    }
}
