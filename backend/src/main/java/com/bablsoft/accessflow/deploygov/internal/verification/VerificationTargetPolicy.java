package com.bablsoft.accessflow.deploygov.internal.verification;

import com.bablsoft.accessflow.core.api.OutboundAddressCategory;
import com.bablsoft.accessflow.core.api.OutboundAddressClassifier;
import com.bablsoft.accessflow.deploygov.internal.config.DeploygovProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * The outbound URL policy for post-deployment verification checks (#1024). The address
 * classification is the shared {@link OutboundAddressClassifier} (#1332); the policy on top of it
 * stays here. It runs at write time and again before every sample, so an allow-list change applies
 * on the next sample.
 *
 * <p>Private (RFC 1918) ranges are allowed: Prometheus is almost always internal. Loopback,
 * unspecified, link-local and the cloud metadata endpoints are always denied, also when embedded in
 * an IPv6 address. A non-empty {@code accessflow.deploygov.verification-allowed-hosts} pins the
 * reachable hosts (exact or subdomain match). A host that does not resolve is refused — fail
 * closed. The residual gap is DNS rebinding between this lookup and the HTTP client's own.
 */
@Component
public class VerificationTargetPolicy {

    static final String SCHEME_NOT_ALLOWED = "scheme_not_allowed";
    static final String USERINFO_PRESENT = "userinfo_present";
    static final String HOST_MISSING = "host_missing";
    static final String HOST_NOT_ALLOWED = "host_not_allowed";
    static final String HOST_UNRESOLVABLE = "host_unresolvable";
    static final String RESTRICTED_ADDRESS = "restricted_address";
    static final String METADATA_ENDPOINT = "metadata_endpoint";

    private final List<String> allowedHosts;
    private final HostResolver resolver;

    @Autowired
    public VerificationTargetPolicy(DeploygovProperties properties) {
        this(properties, InetAddress::getAllByName);
    }

    VerificationTargetPolicy(DeploygovProperties properties, HostResolver resolver) {
        this.allowedHosts = properties.verificationAllowedHosts().stream()
                .map(h -> h.trim().toLowerCase(Locale.ROOT))
                .map(h -> h.startsWith(".") ? h.substring(1) : h)
                .filter(h -> !h.isEmpty())
                .toList();
        this.resolver = resolver;
    }

    /** The rejection reason code, or empty when {@code uri} may be fetched. */
    public Optional<String> check(URI uri) {
        var scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            return Optional.of(SCHEME_NOT_ALLOWED);
        }
        if (uri.getRawUserInfo() != null) {
            return Optional.of(USERINFO_PRESENT);
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            return Optional.of(HOST_MISSING);
        }
        var host = OutboundAddressClassifier.normalizeHost(uri.getHost());
        var byName = verdict(OutboundAddressClassifier.classifyHostName(host));
        if (byName.isPresent()) {
            return byName;
        }
        if (!allowedHosts.isEmpty() && !isAllowListed(host)) {
            return Optional.of(HOST_NOT_ALLOWED);
        }
        InetAddress[] addresses;
        try {
            addresses = resolver.resolve(host);
        } catch (UnknownHostException ex) {
            return Optional.of(HOST_UNRESOLVABLE);
        }
        if (addresses == null || addresses.length == 0) {
            return Optional.of(HOST_UNRESOLVABLE);
        }
        for (var address : addresses) {
            var verdict = classify(address);
            if (verdict.isPresent()) {
                return verdict;
            }
        }
        return Optional.empty();
    }

    private boolean isAllowListed(String host) {
        return allowedHosts.stream().anyMatch(entry -> host.equals(entry) || host.endsWith("." + entry));
    }

    static Optional<String> classify(InetAddress address) {
        return verdict(OutboundAddressClassifier.classify(address));
    }

    private static Optional<String> verdict(Set<OutboundAddressCategory> categories) {
        if (categories.contains(OutboundAddressCategory.METADATA)) {
            return Optional.of(METADATA_ENDPOINT);
        }
        if (categories.contains(OutboundAddressCategory.LOOPBACK)
                || categories.contains(OutboundAddressCategory.UNSPECIFIED)
                || categories.contains(OutboundAddressCategory.LINK_LOCAL)) {
            return Optional.of(RESTRICTED_ADDRESS);
        }
        return Optional.empty();
    }
}
