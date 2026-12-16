package com.bablsoft.accessflow.workflow.internal.hook;

import com.bablsoft.accessflow.core.api.OutboundAddressCategory;
import com.bablsoft.accessflow.core.api.OutboundAddressClassifier;
import com.bablsoft.accessflow.workflow.api.IllegalDecisionHookException;
import com.bablsoft.accessflow.workflow.internal.config.DecisionHookProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;

/**
 * The SSRF guard for decision hook endpoints (#945), a policy over the shared
 * {@link OutboundAddressClassifier} (#1332). The URL is admin-supplied and called from inside the
 * network, so by default it must be {@code https://} and must not be, or resolve to, an address in
 * any classified range: loopback, unspecified, private, link-local, cloud metadata, CGNAT, reserved
 * or multicast — also when embedded in an IPv4-mapped, IPv4-compatible, NAT64 or 6to4 IPv6 address.
 *
 * <p>{@code accessflow.workflow.decision-hook.allow-private-network} admits plain {@code http://}
 * and loopback, private and CGNAT targets — an in-cluster policy service or a sidecar. Link-local
 * addresses and the cloud metadata endpoints stay refused with it on.
 *
 * <p>The check runs at save time, for feedback, and again after DNS resolution on every call, so a
 * record changed after the save cannot slip through. The residual gap is DNS rebinding between the
 * call-time lookup and the HTTP client's own; redirects are never followed, so the endpoint cannot
 * bounce the call elsewhere.
 */
@Component
@RequiredArgsConstructor
class DecisionHookUrlGuard {

    static final String KEY_INVALID_URL = "workflow.decision_hook.invalid_url";
    static final String KEY_INSECURE_SCHEME = "workflow.decision_hook.insecure_scheme";
    static final String KEY_RESTRICTED_ADDRESS = "workflow.decision_hook.restricted_address";

    private final DecisionHookProperties properties;

    /**
     * Save-time check. A host that does not resolve now is accepted — the call will fail closed as
     * a transport error — so a DNS blip cannot block an admin from saving.
     *
     * @throws IllegalDecisionHookException carrying the message key of the first rule broken
     */
    URI validate(String endpointUrl) {
        var uri = parse(endpointUrl);
        try {
            if (anyRefused(InetAddress.getAllByName(uri.getHost()))) {
                throw new IllegalDecisionHookException(KEY_RESTRICTED_ADDRESS);
            }
        } catch (UnknownHostException ex) {
            // Accepted on purpose, see above.
        }
        return uri;
    }

    /** Call-time check: whether the resolved endpoint may be called. */
    CallTarget resolve(String endpointUrl) {
        URI uri;
        try {
            uri = parse(endpointUrl);
        } catch (IllegalDecisionHookException ex) {
            return CallTarget.restricted();
        }
        try {
            return anyRefused(InetAddress.getAllByName(uri.getHost()))
                    ? CallTarget.restricted()
                    : CallTarget.allowed(uri);
        } catch (UnknownHostException ex) {
            return CallTarget.unresolvable();
        }
    }

    private URI parse(String endpointUrl) {
        URI uri;
        try {
            uri = new URI(endpointUrl == null ? "" : endpointUrl.trim());
        } catch (URISyntaxException ex) {
            throw new IllegalDecisionHookException(KEY_INVALID_URL);
        }
        var scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!uri.isAbsolute() || uri.getHost() == null || uri.getHost().isBlank()
                || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                || !(scheme.equals("https") || scheme.equals("http"))) {
            throw new IllegalDecisionHookException(KEY_INVALID_URL);
        }
        if (scheme.equals("http") && !properties.allowPrivateNetwork()) {
            throw new IllegalDecisionHookException(KEY_INSECURE_SCHEME);
        }
        if (isRefused(OutboundAddressClassifier.classifyHostName(uri.getHost()))) {
            throw new IllegalDecisionHookException(KEY_RESTRICTED_ADDRESS);
        }
        return uri;
    }

    private boolean anyRefused(InetAddress[] addresses) {
        return Arrays.stream(addresses)
                .anyMatch(address -> isRefused(OutboundAddressClassifier.classify(address)));
    }

    private boolean isRefused(Set<OutboundAddressCategory> categories) {
        if (properties.allowPrivateNetwork()) {
            return categories.contains(OutboundAddressCategory.LINK_LOCAL)
                    || categories.contains(OutboundAddressCategory.METADATA);
        }
        return !categories.isEmpty();
    }

    /** Whether the strict policy (the switch off) refuses {@code address}. */
    static boolean isRestricted(InetAddress address) {
        return !OutboundAddressClassifier.classify(address).isEmpty();
    }

    /** The call-time verdict on an endpoint. */
    record CallTarget(URI uri, boolean blocked) {

        static CallTarget allowed(URI uri) {
            return new CallTarget(uri, false);
        }

        static CallTarget restricted() {
            return new CallTarget(null, true);
        }

        /** The host did not resolve: not an SSRF block, a transport failure. */
        static CallTarget unresolvable() {
            return new CallTarget(null, false);
        }
    }
}
