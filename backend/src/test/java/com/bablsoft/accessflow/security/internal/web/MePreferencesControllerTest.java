package com.bablsoft.accessflow.security.internal.web;

import com.bablsoft.accessflow.core.api.UserPreferenceService;
import com.bablsoft.accessflow.core.api.UserPreferencesView;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.security.api.JwtClaims;
import com.bablsoft.accessflow.security.internal.web.model.UpdateMePreferencesRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/** Each verb acts on the caller of the token and on nobody else. */
@ExtendWith(MockitoExtension.class)
class MePreferencesControllerTest {

    private static final Instant UPDATED_AT = Instant.parse("2026-12-29T12:00:00Z");
    private static final Map<String, Object> BODY = Map.of("ui.theme", "dark");
    private static final Map<String, Object> RESULT = Map.of("ui.theme", "dark", "nav.sidebar", true);

    @Mock UserPreferenceService service;
    @InjectMocks MePreferencesController controller;

    private final UUID userId = UUID.randomUUID();
    private final Authentication caller = new TestingAuthenticationToken(JwtClaims.forSystemRole(
            userId, "alice@example.com", UserRoleType.READONLY, UUID.randomUUID(), false), null);

    @Test
    void getReadsTheCallersDocument() {
        when(service.getPreferences(userId)).thenReturn(new UserPreferencesView(RESULT, UPDATED_AT));

        var response = controller.get(caller);

        assertThat(response.preferences()).isEqualTo(RESULT);
        assertThat(response.updatedAt()).isEqualTo(UPDATED_AT);
    }

    @Test
    void putReplacesTheCallersDocument() {
        when(service.replacePreferences(userId, BODY)).thenReturn(new UserPreferencesView(BODY, UPDATED_AT));

        assertThat(controller.replace(new UpdateMePreferencesRequest(BODY), caller).preferences()).isEqualTo(BODY);
    }

    @Test
    void patchChangesTheCallersDocument() {
        when(service.patchPreferences(userId, BODY)).thenReturn(new UserPreferencesView(RESULT, UPDATED_AT));

        assertThat(controller.patch(new UpdateMePreferencesRequest(BODY), caller).preferences()).isEqualTo(RESULT);
    }
}
