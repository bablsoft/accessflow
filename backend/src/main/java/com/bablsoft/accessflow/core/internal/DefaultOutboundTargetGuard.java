package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.OutboundAddressCategory;
import com.bablsoft.accessflow.core.api.OutboundAddressClassifier;
import com.bablsoft.accessflow.core.api.OutboundTargetGuard;
import com.bablsoft.accessflow.core.api.OutboundTargetRejection;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Optional;
import java.util.Set;

/**
 * The baseline {@link OutboundTargetGuard}. The residual gap is DNS rebinding between this lookup
 * and the HTTP client's own; operators who need a hard boundary restrict egress at the network layer.
 */
@Service
class DefaultOutboundTargetGuard implements OutboundTargetGuard {

    private final HostResolver resolver;

    @Autowired
    DefaultOutboundTargetGuard() {
        this(InetAddress::getAllByName);
    }

    DefaultOutboundTargetGuard(HostResolver resolver) {
        this.resolver = resolver;
    }

    @Override
    public Optional<OutboundTargetRejection> checkHost(String host) {
        var name = OutboundAddressClassifier.normalizeHost(host);
        if (name.isEmpty()) {
            return Optional.of(OutboundTargetRejection.HOST_MISSING);
        }
        var byName = verdict(OutboundAddressClassifier.classifyHostName(name));
        if (byName.isPresent()) {
            return byName;
        }
        InetAddress[] addresses;
        try {
            addresses = resolver.resolve(name);
        } catch (UnknownHostException ex) {
            return Optional.empty();
        }
        Optional<OutboundTargetRejection> restricted = Optional.empty();
        for (var address : addresses == null ? new InetAddress[0] : addresses) {
            var verdict = verdict(OutboundAddressClassifier.classify(address));
            if (verdict.filter(OutboundTargetRejection.METADATA_ENDPOINT::equals).isPresent()) {
                return verdict;
            }
            if (verdict.isPresent()) {
                restricted = verdict;
            }
        }
        return restricted;
    }

    private static Optional<OutboundTargetRejection> verdict(Set<OutboundAddressCategory> categories) {
        if (categories.contains(OutboundAddressCategory.METADATA)) {
            return Optional.of(OutboundTargetRejection.METADATA_ENDPOINT);
        }
        if (categories.contains(OutboundAddressCategory.LOOPBACK)
                || categories.contains(OutboundAddressCategory.UNSPECIFIED)
                || categories.contains(OutboundAddressCategory.LINK_LOCAL)) {
            return Optional.of(OutboundTargetRejection.RESTRICTED_ADDRESS);
        }
        return Optional.empty();
    }

    /** Resolves a host name or literal to its addresses; a seam so tests need no network. */
    @FunctionalInterface
    interface HostResolver {

        InetAddress[] resolve(String host) throws UnknownHostException;
    }
}
