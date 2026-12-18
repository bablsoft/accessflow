package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.core.api.DatasourceEnvironment;
import com.bablsoft.accessflow.netzone.api.NetworkZoneDecision;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettings;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsInvalidException;
import com.bablsoft.accessflow.security.api.JwtClaims;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Validated, parsed form of {@link NetworkZoneSettings}. Compiling is also the validation: any
 * malformed entry is rejected rather than silently widening or narrowing access.
 */
final class CompiledNetworkZones {

    static final String INVALID_CIDR = "INVALID_CIDR";
    static final String UNKNOWN_ENVIRONMENT = "UNKNOWN_ENVIRONMENT";
    static final String INVALID_ZONE_NAME = "INVALID_ZONE_NAME";
    static final String DUPLICATE_ZONE_NAME = "DUPLICATE_ZONE_NAME";
    static final String DUPLICATE_CIDR = "DUPLICATE_CIDR";
    static final String TRUSTED_PROXY_TOO_BROAD = "TRUSTED_PROXY_TOO_BROAD";
    /** Trusted-proxy blocks wider than this are accepted but logged: they trust a lot of hosts. */
    static final int BROAD_IPV4_PREFIX = 8;
    static final int BROAD_IPV6_PREFIX = 32;
    private static final int MAX_ZONE_NAME = 64;

    private final NetworkZoneSettings settings;
    private final List<CidrBlock> trustedProxies;
    private final List<ZoneRule> rules;
    private final Set<String> unmatchedEnvironments;

    private CompiledNetworkZones(NetworkZoneSettings settings, List<CidrBlock> trustedProxies,
                                 List<ZoneRule> rules, Set<String> unmatchedEnvironments) {
        this.settings = settings;
        this.trustedProxies = trustedProxies;
        this.rules = rules;
        this.unmatchedEnvironments = unmatchedEnvironments;
    }

    static CompiledNetworkZones compile(NetworkZoneSettings settings) {
        var proxies = settings.trustedProxies().stream().map(CompiledNetworkZones::parseTrustedProxy).toList();
        var rules = new ArrayList<ZoneRule>();
        var names = new HashSet<String>();
        var owners = new HashMap<CidrBlock, String>();
        for (var zone : settings.zones()) {
            var name = zone.name() == null ? "" : zone.name().trim();
            if (name.isEmpty() || name.length() > MAX_ZONE_NAME) {
                throw new NetworkZoneSettingsInvalidException(INVALID_ZONE_NAME, name);
            }
            if (!names.add(name.toLowerCase(Locale.ROOT))) {
                throw new NetworkZoneSettingsInvalidException(DUPLICATE_ZONE_NAME, name);
            }
            var environments = parseEnvironments(zone.environments());
            for (var cidr : zone.cidrs()) {
                var block = parseCidr(cidr);
                var owner = owners.putIfAbsent(block, name);
                if (owner == null) {
                    rules.add(new ZoneRule(name, block, environments));
                } else if (!owner.equals(name)) {
                    // Two zones claiming the same block would make the winner depend on list order.
                    throw new NetworkZoneSettingsInvalidException(DUPLICATE_CIDR, cidr);
                }
            }
        }
        return new CompiledNetworkZones(settings, proxies, List.copyOf(rules),
                parseEnvironments(settings.unmatchedEnvironments()));
    }

    NetworkZoneSettings settings() {
        return settings;
    }

    boolean enabled() {
        return settings.enabled();
    }

    boolean restrictAdmins() {
        return settings.restrictAdmins();
    }

    /** Whether the restriction binds this caller: zones are on, and the caller is not an exempt admin. */
    boolean appliesTo(JwtClaims caller) {
        return enabled() && (restrictAdmins() || !AdminCheck.isAdmin(caller));
    }

    /** The trusted-proxy entries wide enough to deserve a warning when they are saved. */
    List<String> broadTrustedProxies() {
        var broad = new ArrayList<String>();
        for (int i = 0; i < trustedProxies.size(); i++) {
            var block = trustedProxies.get(i);
            int limit = block.network().length == 4 ? BROAD_IPV4_PREFIX : BROAD_IPV6_PREFIX;
            if (block.prefixLength() < limit) {
                broad.add(settings.trustedProxies().get(i));
            }
        }
        return broad;
    }

    /**
     * Classifies a request. Nothing is reachable — not even the unmatched environments — when the
     * server cannot tell where the request came from: a {@code null} peer, a trusted proxy that
     * named no client behind it, or a client address that is not an IP address.
     */
    NetworkZoneDecision resolve(String remoteAddress, List<String> forwardedFor) {
        if (remoteAddress == null) {
            return new NetworkZoneDecision(null, null, Set.of());
        }
        var peer = normalizeAddress(remoteAddress);
        var clientIp = clientIp(peer, forwardedFor);
        if (clientIp == null) {
            return new NetworkZoneDecision(peer, null, Set.of());
        }
        var address = CidrBlock.toBytes(clientIp);
        if (address == null) {
            return new NetworkZoneDecision(clientIp, null, Set.of());
        }
        ZoneRule best = null;
        for (var rule : rules) {
            if (rule.block().contains(address)
                    && (best == null || rule.block().prefixLength() > best.block().prefixLength())) {
                best = rule;
            }
        }
        return best == null
                ? new NetworkZoneDecision(clientIp, null, unmatchedEnvironments)
                : new NetworkZoneDecision(clientIp, best.name(), best.environments());
    }

    /**
     * The peer address unless the peer is a trusted proxy; then the right-most
     * {@code X-Forwarded-For} hop that is not itself a trusted proxy. Reading from the right means
     * a value the client wrote into the header is never reached while a trusted proxy appended
     * the real peer after it. A trusted proxy is never the client: when it sent no header, or every
     * hop is itself a trusted proxy (so the only candidate left is one the client could have
     * written), the client is unknown and this returns {@code null}.
     */
    private String clientIp(String peer, List<String> forwardedFor) {
        if (!isTrustedProxy(peer)) {
            return peer;
        }
        if (forwardedFor == null) {
            return null;
        }
        var hops = forwardedFor.stream()
                .filter(v -> v != null && !v.isBlank())
                .flatMap(v -> Arrays.stream(v.split(",")))
                .map(CompiledNetworkZones::normalizeAddress)
                .filter(v -> !v.isEmpty())
                .toList();
        for (int i = hops.size() - 1; i >= 0; i--) {
            if (!isTrustedProxy(hops.get(i))) {
                return hops.get(i);
            }
        }
        return null;
    }

    /**
     * Whether the request carried {@code X-Forwarded-For} that was not used because its peer is
     * not a trusted proxy — the sign of a reverse proxy that still needs to be trusted.
     */
    boolean ignoresForwardedFor(String remoteAddress, List<String> forwardedFor) {
        return remoteAddress != null && forwardedFor != null
                && forwardedFor.stream().anyMatch(v -> v != null && !v.isBlank())
                && !isTrustedProxy(normalizeAddress(remoteAddress));
    }

    /**
     * One forwarded hop or peer address reduced to the bare IP: a port ({@code 1.2.3.4:5678},
     * {@code [2001:db8::1]:443}, as some load balancers send it) and an IPv6 zone id
     * ({@code fe80::1%eth0}) are dropped. Anything else is left for the parser to reject.
     */
    static String normalizeAddress(String value) {
        var text = value.trim();
        if (text.startsWith("[")) {
            int close = text.indexOf(']');
            if (close > 0 && (close == text.length() - 1 || isPort(text.substring(close + 1)))) {
                text = text.substring(1, close);
            }
        } else if (text.indexOf(':') == text.lastIndexOf(':') && text.indexOf(':') > 0 && text.indexOf('.') > 0
                && isPort(text.substring(text.indexOf(':')))) {
            text = text.substring(0, text.indexOf(':'));
        }
        int zone = text.indexOf('%');
        return zone > 0 && text.indexOf(':') >= 0 ? text.substring(0, zone) : text;
    }

    private static boolean isPort(String suffix) {
        return suffix.length() > 1 && suffix.length() <= 6 && suffix.charAt(0) == ':'
                && suffix.substring(1).chars().allMatch(c -> c >= '0' && c <= '9');
    }

    private boolean isTrustedProxy(String ip) {
        var address = CidrBlock.toBytes(ip);
        return address != null && trustedProxies.stream().anyMatch(b -> b.contains(address));
    }

    /** A trusted proxy that covers every address would let any client choose its own zone. */
    private static CidrBlock parseTrustedProxy(String cidr) {
        var block = parseCidr(cidr);
        if (block.prefixLength() == 0) {
            throw new NetworkZoneSettingsInvalidException(TRUSTED_PROXY_TOO_BROAD, cidr);
        }
        return block;
    }

    private static CidrBlock parseCidr(String cidr) {
        return CidrBlock.parse(cidr).orElseThrow(
                () -> new NetworkZoneSettingsInvalidException(INVALID_CIDR, String.valueOf(cidr)));
    }

    private static Set<String> parseEnvironments(List<String> values) {
        var valid = new LinkedHashSet<String>();
        Arrays.stream(DatasourceEnvironment.values()).map(Enum::name).forEach(valid::add);
        valid.add(NetworkZoneDecision.UNSET);
        var result = new LinkedHashSet<String>();
        for (var value : values) {
            var name = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
            if (!valid.contains(name)) {
                throw new NetworkZoneSettingsInvalidException(UNKNOWN_ENVIRONMENT, String.valueOf(value));
            }
            result.add(name);
        }
        return Set.copyOf(result);
    }

    private record ZoneRule(String name, CidrBlock block, Set<String> environments) {
    }
}
