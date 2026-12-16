package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.security.api.JwtClaims;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NetworkZoneRequestContextTest {

    private static final UUID ORG = UUID.randomUUID();

    private final DefaultNetworkZoneSettingsService settings = mock(DefaultNetworkZoneSettingsService.class);
    private final NetworkZoneRequestContext context = new NetworkZoneRequestContext(settings);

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
        assertThat(zone.request()).isSameAs(request);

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
