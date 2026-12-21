package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.netzone.api.NetworkZoneClient;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSubject;
import com.bablsoft.accessflow.security.api.JwtClaims;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NetworkZoneRequestContextTest {

    private static final UUID ORG = UUID.randomUUID();

    private final DefaultNetworkZoneSettingsService settings = mock(DefaultNetworkZoneSettingsService.class);
    private final NetworkZoneAccess access = mock(NetworkZoneAccess.class);
    private final NetworkZoneRequestContext context = new NetworkZoneRequestContext(settings,
            new NetworkZoneClientAddress(new MockEnvironment(), java.time.Clock.systemUTC()), access);

    @AfterEach
    void clear() {
        RequestContextHolder.resetRequestAttributes();
        SecurityContextHolder.clearContext();
    }

    @Test
    void noRequestThreadMeansNoRestriction() {
        assertThat(context.current()).isEmpty();
    }

    @Test
    void unauthenticatedOrOrganizationlessRequestsAreNotRestricted() {
        bindRequest(TestZones.DEV_IP);
        assertThat(context.current()).isEmpty();

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("someone", null, List.of()));
        assertThat(context.current()).isEmpty();

        authenticate(new JwtClaims(UUID.randomUUID(), "a@b", UserRoleType.ANALYST, null, "ANALYST", null, null, false));
        assertThat(context.current()).isEmpty();
    }

    @Test
    void disabledOrganizationIsNotRestricted() {
        bindRequest(TestZones.DEV_IP);
        authenticate(claims(UserRoleType.ANALYST));
        when(settings.compiled(ORG)).thenReturn(TestZones.compiled(false, true));

        assertThat(context.current()).isEmpty();
    }

    @Test
    void enabledOrganizationRestrictsAndCachesTheDecisionOnTheRequest() {
        var request = bindRequest(TestZones.PROXY);
        request.addHeader("X-Forwarded-For", TestZones.PROD_IP);
        authenticate(claims(UserRoleType.ANALYST));
        when(settings.compiled(ORG)).thenReturn(TestZones.compiled(true, true));

        var zone = context.current().orElseThrow();
        assertThat(zone.decision().zone()).isEqualTo("prod");
        assertThat(zone.organizationId()).isEqualTo(ORG);
        assertThat(request.getAttribute(NetworkZoneRequestContext.class.getName() + ".scratch"))
                .isSameAs(zone.scratch());

        assertThat(context.current()).isPresent();
        verify(settings, times(1)).compiled(ORG);
    }

    @Test
    void adminsAreExemptOnlyWhenRestrictAdminsIsOff() {
        bindRequest(TestZones.DEV_IP);
        authenticate(claims(UserRoleType.ADMIN));
        when(settings.compiled(ORG)).thenReturn(TestZones.compiled(true, false));
        assertThat(context.current()).isEmpty();

        when(settings.compiled(ORG)).thenReturn(TestZones.compiled(true, true));
        assertThat(context.current()).isPresent();
    }

    @Test
    void platformAdminCountsAsAdmin() {
        var platformAdmin = new JwtClaims(UUID.randomUUID(), "p@b", UserRoleType.ANALYST, null, "ANALYST",
                null, ORG, true);
        assertThat(TestZones.compiled(true, false).appliesTo(platformAdmin)).isFalse();
        assertThat(TestZones.compiled(true, false).appliesTo(claims(UserRoleType.ANALYST)))
                .isTrue();
        assertThat(AdminCheck.isAdmin(null)).isFalse();
    }

    @Test
    void aConnectionIsClassifiedByTheClientItWasOpenedFromAndOnlyDuringTheCall() {
        when(settings.compiled(ORG)).thenReturn(TestZones.compiled(true, true));
        var client = new NetworkZoneClient(TestZones.DEV_IP, List.of());

        var zone = context.callAs(client, claims(UserRoleType.ANALYST), () -> context.current().orElseThrow());

        assertThat(zone.decision().zone()).isEqualTo("dev");
        assertThat(context.current()).isEmpty();
    }

    @Test
    void aNestedCallRestoresTheOuterConnection() {
        when(settings.compiled(ORG)).thenReturn(TestZones.compiled(true, true));
        var dev = new NetworkZoneClient(TestZones.DEV_IP, List.of());
        var prod = new NetworkZoneClient(TestZones.PROD_IP, List.of());

        var zones = context.callAs(dev, claims(UserRoleType.ANALYST), () -> List.of(
                context.callAs(prod, claims(UserRoleType.ANALYST), () -> context.current().orElseThrow())
                        .decision().zone(),
                context.current().orElseThrow().decision().zone()));

        assertThat(zones).containsExactly("prod", "dev");
    }

    @Test
    void aConnectionWithoutAKnownClientIsTreatedAsUnmatched() {
        when(settings.compiled(ORG)).thenReturn(TestZones.compiled(true, true));

        var zone = context.callAs(null, claims(UserRoleType.ANALYST), () -> context.current().orElseThrow());

        assertThat(zone.decision().zone()).isNull();
        assertThat(zone.decision().allowedEnvironments()).isEmpty();
    }

    @Test
    void theCurrentClientIsReadFromTheRequest() {
        var request = bindRequest(TestZones.PROXY);
        request.addHeader("X-Forwarded-For", TestZones.DEV_IP);

        assertThat(context.currentClient())
                .isEqualTo(new NetworkZoneClient(TestZones.PROXY, List.of(TestZones.DEV_IP)));
        RequestContextHolder.resetRequestAttributes();
        assertThat(context.currentClient()).isEqualTo(new NetworkZoneClient(null, List.of()));
    }

    @Test
    void aConnectionThatNoZoneRestrictsReachesEverySubjectWithoutResolvingIt() {
        when(settings.compiled(ORG)).thenReturn(TestZones.compiled(false, true));

        assertThat(context.reaches(new NetworkZoneClient(TestZones.DEV_IP, List.of()), claims(UserRoleType.ANALYST),
                NetworkZoneSubject.query(UUID.randomUUID()))).isTrue();
        verify(access, never()).allows(any(), any());
    }

    @Test
    void aRestrictedConnectionIsDecidedByTheZoneItWasOpenedFrom() {
        when(settings.compiled(ORG)).thenReturn(TestZones.compiled(true, true));
        var queryId = UUID.randomUUID();
        var dev = new NetworkZoneClient(TestZones.DEV_IP, List.of());
        var prod = new NetworkZoneClient(TestZones.PROD_IP, List.of());
        when(access.allows(argThat(zone -> zone != null && "dev".equals(zone.decision().zone())), any())).thenReturn(false);
        when(access.allows(argThat(zone -> zone != null && "prod".equals(zone.decision().zone())), any())).thenReturn(true);

        assertThat(context.reaches(dev, claims(UserRoleType.ANALYST), NetworkZoneSubject.query(queryId))).isFalse();
        assertThat(context.reaches(prod, claims(UserRoleType.ANALYST), NetworkZoneSubject.query(queryId))).isTrue();
        verify(access, times(2)).allows(any(), argThat(refs -> refs != null && refs.refs().equals(
                java.util.Set.of(new References.Ref(ReferenceKind.QUERY_REQUEST, queryId)))));
        assertThat(context.current()).isEmpty();
    }

    @Test
    void everySubjectKindMapsToTheGuardsReferenceKind() {
        for (var kind : NetworkZoneSubject.Kind.values()) {
            assertThat(NetworkZoneRequestContext.referenceKind(kind).name()).isEqualTo(kind.name());
        }
    }

    @Test
    void subjectFactoriesNameTheirKind() {
        var id = UUID.randomUUID();
        assertThat(NetworkZoneSubject.datasource(id).kind()).isEqualTo(NetworkZoneSubject.Kind.DATASOURCE);
        assertThat(NetworkZoneSubject.query(id).kind()).isEqualTo(NetworkZoneSubject.Kind.QUERY_REQUEST);
        assertThat(NetworkZoneSubject.requestGroup(id).kind()).isEqualTo(NetworkZoneSubject.Kind.REQUEST_GROUP);
        assertThat(NetworkZoneSubject.accessRequest(id).kind()).isEqualTo(NetworkZoneSubject.Kind.ACCESS_REQUEST);
        assertThat(NetworkZoneSubject.schemaChangePromotion(id).kind())
                .isEqualTo(NetworkZoneSubject.Kind.SCHEMA_CHANGE_PROMOTION);
        assertThat(NetworkZoneSubject.query(id).id()).isEqualTo(id);
    }

    private static MockHttpServletRequest bindRequest(String remoteAddr) {
        var request = new MockHttpServletRequest();
        request.setRemoteAddr(remoteAddr);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        return request;
    }

    private static void authenticate(JwtClaims claims) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(claims, null, List.of()));
    }

    static JwtClaims claims(UserRoleType role) {
        return JwtClaims.forSystemRole(UUID.randomUUID(), "u@example.com", role, ORG);
    }
}
