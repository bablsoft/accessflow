package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.netzone.api.NetworkZoneClient;
import com.bablsoft.accessflow.netzone.api.NetworkZoneConnectionService;
import com.bablsoft.accessflow.netzone.api.NetworkZoneDecision;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSubject;
import com.bablsoft.accessflow.security.api.JwtClaims;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The zone restriction that applies to the current thread, if any. A restriction applies on an
 * authenticated HTTP request thread of an organization that enabled zones, and on work run through
 * {@link #callAs} for a connection opened over HTTP (WebSocket frames). Background jobs and
 * asynchronous listeners have no client network and are left alone. The decision is cached for the
 * request or the call.
 */
@Component
class NetworkZoneRequestContext implements NetworkZoneConnectionService {

    private static final String SCRATCH_ATTRIBUTE = NetworkZoneRequestContext.class.getName() + ".scratch";
    private static final String DECISION_KEY = "decision";
    private static final ThreadLocal<Connection> CONNECTION = new ThreadLocal<>();

    private final DefaultNetworkZoneSettingsService settingsService;
    private final NetworkZoneClientAddress clientAddress;
    private final NetworkZoneAccess access;

    NetworkZoneRequestContext(DefaultNetworkZoneSettingsService settingsService,
                              NetworkZoneClientAddress clientAddress, NetworkZoneAccess access) {
        this.settingsService = settingsService;
        this.clientAddress = clientAddress;
        this.access = access;
    }

    Optional<ActiveZone> current() {
        var connection = CONNECTION.get();
        if (connection != null) {
            return active(connection.claims(), connection.client(), connection.scratch());
        }
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
            return Optional.empty();
        }
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof JwtClaims claims)) {
            return Optional.empty();
        }
        var request = attributes.getRequest();
        @SuppressWarnings("unchecked")
        var scratch = (Map<String, Object>) request.getAttribute(SCRATCH_ATTRIBUTE);
        if (scratch == null) {
            scratch = new HashMap<>();
            request.setAttribute(SCRATCH_ATTRIBUTE, scratch);
        }
        return active(claims, null, scratch);
    }

    private Optional<ActiveZone> active(JwtClaims claims, NetworkZoneClient client, Map<String, Object> scratch) {
        if (claims == null || claims.organizationId() == null) {
            return Optional.empty();
        }
        if (scratch.get(DECISION_KEY) instanceof NetworkZoneDecision cached) {
            return Optional.of(new ActiveZone(cached, claims.organizationId(), claims.userId(), scratch));
        }
        var zones = settingsService.compiled(claims.organizationId());
        if (!zones.appliesTo(claims)) {
            return Optional.empty();
        }
        var observed = client != null ? client : currentClient();
        var decision = zones.resolve(observed.peer(), observed.forwardedFor());
        scratch.put(DECISION_KEY, decision);
        return Optional.of(new ActiveZone(decision, claims.organizationId(), claims.userId(), scratch));
    }

    @Override
    public NetworkZoneClient currentClient() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            return clientAddress.read(attributes.getRequest())
                    .map(o -> new NetworkZoneClient(o.peer(), o.forwardedFor()))
                    .orElseGet(() -> new NetworkZoneClient(null, List.of()));
        }
        return new NetworkZoneClient(null, List.of());
    }

    /** Replaces, not narrows, the zone of a request on this thread; see the interface. */
    @Override
    public <T> T callAs(NetworkZoneClient client, JwtClaims claims, Supplier<T> action) {
        var previous = CONNECTION.get();
        CONNECTION.set(new Connection(client == null ? new NetworkZoneClient(null, List.of()) : client,
                claims, new HashMap<>()));
        try {
            return action.get();
        } finally {
            if (previous == null) {
                CONNECTION.remove();
            } else {
                CONNECTION.set(previous);
            }
        }
    }

    @Override
    public boolean reaches(NetworkZoneClient client, JwtClaims claims, NetworkZoneSubject subject) {
        var references = new References();
        references.add(referenceKind(subject.kind()), subject.id());
        return callAs(client, claims, () -> current().map(zone -> access.allows(zone, references)).orElse(true));
    }

    static ReferenceKind referenceKind(NetworkZoneSubject.Kind kind) {
        return switch (kind) {
            case DATASOURCE -> ReferenceKind.DATASOURCE;
            case QUERY_REQUEST -> ReferenceKind.QUERY_REQUEST;
            case REQUEST_GROUP -> ReferenceKind.REQUEST_GROUP;
            case ACCESS_REQUEST -> ReferenceKind.ACCESS_REQUEST;
            case SCHEMA_CHANGE_PROMOTION -> ReferenceKind.SCHEMA_CHANGE_PROMOTION;
        };
    }

    private record Connection(NetworkZoneClient client, JwtClaims claims, Map<String, Object> scratch) {
    }

    /** A restriction in force on the current request, with a scratch map that lives as long. */
    record ActiveZone(NetworkZoneDecision decision, UUID organizationId, UUID userId,
                      Map<String, Object> scratch) {
    }
}
