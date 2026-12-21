package com.bablsoft.accessflow.netzone.internal.web;

import com.bablsoft.accessflow.netzone.api.NetworkZoneEnvironmentNotReachableException;
import com.bablsoft.accessflow.netzone.api.NetworkZoneIncompleteScopeException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.StaticMessageSource;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

class NetworkZoneEnforcementExceptionHandlerTest {

    private final StaticMessageSource messages = new StaticMessageSource();
    private final NetworkZoneEnforcementExceptionHandler handler = new NetworkZoneEnforcementExceptionHandler(messages);

    @BeforeEach
    void setUp() {
        messages.addMessage("error.network_zone_environment_not_reachable", Locale.GERMAN, "nicht erreichbar: {0}");
        messages.addMessage("error.network_zone_incomplete_scope", Locale.GERMAN, "unvollständig");
        messages.addMessage("error.network_zone_list_too_long", Locale.GERMAN, "zu lang");
        LocaleContextHolder.setLocale(Locale.GERMAN);
    }

    @AfterEach
    void resetLocale() {
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    void anUnreachableEnvironmentIsForbiddenAndNamesTheEnvironment() {
        var problem = handler.handleEnvironmentNotReachable(
                new NetworkZoneEnvironmentNotReachableException("PRODUCTION"));

        assertThat(problem.getStatus()).isEqualTo(403);
        assertThat(problem.getDetail()).isEqualTo("nicht erreichbar: PRODUCTION");
        assertThat(problem.getProperties())
                .containsEntry("error", "NETWORK_ZONE_ENVIRONMENT_NOT_REACHABLE")
                .containsEntry("environment", "PRODUCTION")
                .containsKey("timestamp");
    }

    @Test
    void anIncompleteScopeIsForbidden() {
        var problem = handler.handleIncompleteScope(new NetworkZoneIncompleteScopeException());

        assertThat(problem.getStatus()).isEqualTo(403);
        assertThat(problem.getDetail()).isEqualTo("unvollständig");
        assertThat(problem.getProperties())
                .containsEntry("error", "NETWORK_ZONE_INCOMPLETE_SCOPE")
                .containsKey("timestamp")
                .doesNotContainKey("environment")
                .doesNotContainKey("reason");
    }

    @Test
    void aListTooLongToFilterSaysSo() {
        var problem = handler.handleIncompleteScope(NetworkZoneIncompleteScopeException.forList());

        assertThat(problem.getStatus()).isEqualTo(403);
        assertThat(problem.getDetail()).isEqualTo("zu lang");
        assertThat(problem.getProperties())
                .containsEntry("error", "NETWORK_ZONE_INCOMPLETE_SCOPE")
                .containsEntry("reason", "LIST_TOO_LONG");
    }
}
