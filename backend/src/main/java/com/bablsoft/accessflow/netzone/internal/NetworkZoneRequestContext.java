package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.netzone.api.NetworkZoneDecision;
import com.bablsoft.accessflow.security.api.JwtClaims;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The zone restriction that applies to the current thread, if any. A restriction applies only on
 * an authenticated HTTP request thread of an organization that enabled zones: background jobs and
 * asynchronous listeners have no client network and are left alone. The decision is cached on the
 * request.
 */
@Component
class NetworkZoneRequestContext {

    static final String FORWARDED_FOR = "X-Forwarded-For";
    private static final String DECISION_ATTRIBUTE = NetworkZoneRequestContext.class.getName() + ".decision";

    private final DefaultNetworkZoneSettingsService settingsService;

    NetworkZoneRequestContext(DefaultNetworkZoneSettingsService settingsService) {
        this.settingsService = settingsService;
    }

    Optional<ActiveZone> current() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
            return Optional.empty();
        }
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof JwtClaims claims)
                || claims.organizationId() == null) {
            return Optional.empty();
        }
        var request = attributes.getRequest();
        if (request.getAttribute(DECISION_ATTRIBUTE) instanceof NetworkZoneDecision cached) {
            return Optional.of(new ActiveZone(cached, claims.organizationId(), claims.userId(), request));
        }
        var zones = settingsService.compiled(claims.organizationId());
        if (!zones.appliesTo(claims)) {
            return Optional.empty();
        }
        var decision = zones.resolve(request.getRemoteAddr(), forwardedFor(request));
        request.setAttribute(DECISION_ATTRIBUTE, decision);
        return Optional.of(new ActiveZone(decision, claims.organizationId(), claims.userId(), request));
    }

    static List<String> forwardedFor(HttpServletRequest request) {
        return Collections.list(request.getHeaders(FORWARDED_FOR));
    }

    /** A restriction in force on the current request. */
    record ActiveZone(NetworkZoneDecision decision, UUID organizationId, UUID userId,
                      HttpServletRequest request) {
    }
}
