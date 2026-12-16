package com.bablsoft.accessflow.core.api;

import java.net.URI;
import java.util.Locale;
import java.util.Optional;

/**
 * The baseline outbound policy for admin-supplied URLs AccessFlow calls from inside the deployment's
 * network (#1332): private ranges are allowed, but a target that is, or resolves to, a loopback,
 * unspecified or link-local address or a cloud metadata endpoint is always refused. A host that
 * does not resolve is not refused here — the call fails as an ordinary transport error.
 *
 * <p>Guards with a stricter or configurable policy (the decision hook, deployment verification)
 * build on {@link OutboundAddressClassifier} directly instead.
 */
@FunctionalInterface
public interface OutboundTargetGuard {

    /** The rejection, or empty when {@code host} (a name or an address literal) may be contacted. */
    Optional<OutboundTargetRejection> checkHost(String host);

    /** As {@link #checkHost}, and also requires an {@code http(s)} URL with a host and no user-info. */
    default Optional<OutboundTargetRejection> check(URI uri) {
        var scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            return Optional.of(OutboundTargetRejection.SCHEME_NOT_ALLOWED);
        }
        if (uri.getRawUserInfo() != null) {
            return Optional.of(OutboundTargetRejection.USERINFO_PRESENT);
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            return Optional.of(OutboundTargetRejection.HOST_MISSING);
        }
        return checkHost(uri.getHost());
    }
}
