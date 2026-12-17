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
        var proxies = settings.trustedProxies().stream().map(CompiledNetworkZones::parseCidr).toList();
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

    NetworkZoneDecision resolve(String remoteAddress, List<String> forwardedFor) {
        var clientIp = clientIp(remoteAddress, forwardedFor);
        var address = CidrBlock.toBytes(clientIp);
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
     * the real peer after it.
     */
    private String clientIp(String remoteAddress, List<String> forwardedFor) {
        if (!isTrustedProxy(remoteAddress) || forwardedFor == null) {
            return remoteAddress;
        }
        var hops = forwardedFor.stream()
                .filter(v -> v != null && !v.isBlank())
                .flatMap(v -> Arrays.stream(v.split(",")))
                .map(String::trim)
                .filter(v -> !v.isEmpty())
                .toList();
        for (int i = hops.size() - 1; i >= 0; i--) {
            if (!isTrustedProxy(hops.get(i))) {
                return hops.get(i);
            }
        }
        return hops.isEmpty() ? remoteAddress : hops.getFirst();
    }

    /**
     * Whether the request carried {@code X-Forwarded-For} that was not used because its peer is
     * not a trusted proxy — the sign of a reverse proxy that still needs to be trusted.
     */
    boolean ignoresForwardedFor(String remoteAddress, List<String> forwardedFor) {
        return forwardedFor != null && forwardedFor.stream().anyMatch(v -> v != null && !v.isBlank())
                && !isTrustedProxy(remoteAddress);
    }

    private boolean isTrustedProxy(String ip) {
        var address = CidrBlock.toBytes(ip);
        return address != null && trustedProxies.stream().anyMatch(b -> b.contains(address));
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
