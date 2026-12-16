package com.bablsoft.accessflow.apigov.internal.client;

import com.bablsoft.accessflow.core.api.OutboundTargetGuard;
import com.bablsoft.accessflow.core.api.OutboundTargetRejection;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.Optional;

/**
 * Applies the baseline {@link OutboundTargetGuard} to the connector probe, a schema fetch and the
 * governed call itself (#1332), and words a refusal for the user. Private ranges stay allowed:
 * governing internal APIs is the point. The OAuth2 token endpoint is not behind it.
 */
@Component
@RequiredArgsConstructor
public class ApiOutboundTargets {

    private final OutboundTargetGuard guard;
    private final MessageSource messageSource;

    /** The localized refusal, or empty when the {@code http(s)} URL may be contacted. */
    public Optional<String> refusal(URI uri) {
        return guard.check(uri).map(this::describe);
    }

    /** As {@link #refusal(URI)} for a bare host — the gRPC TCP probe, whose URL has no HTTP scheme. */
    public Optional<String> refusalForHost(String host) {
        return guard.checkHost(host).map(this::describe);
    }

    private String describe(OutboundTargetRejection rejection) {
        return messageSource.getMessage("apigov.outbound." + rejection.code(), null,
                LocaleContextHolder.getLocale());
    }
}
