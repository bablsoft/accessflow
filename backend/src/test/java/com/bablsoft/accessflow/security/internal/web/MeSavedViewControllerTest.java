package com.bablsoft.accessflow.security.internal.web;

import com.bablsoft.accessflow.core.api.SaveSavedViewCommand;
import com.bablsoft.accessflow.core.api.SavedViewInvalidException;
import com.bablsoft.accessflow.core.api.SavedViewList;
import com.bablsoft.accessflow.core.api.SavedViewService;
import com.bablsoft.accessflow.core.api.SavedViewView;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.security.api.JwtClaims;
import com.bablsoft.accessflow.security.internal.web.model.CreateSavedViewRequest;
import com.bablsoft.accessflow.security.internal.web.model.SavedViewResponse;
import com.bablsoft.accessflow.security.internal.web.model.UpdateSavedViewRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Each verb acts on the caller of the token and on nobody else. */
@ExtendWith(MockitoExtension.class)
class MeSavedViewControllerTest {

    private static final Instant CREATED_AT = Instant.parse("2026-12-29T12:00:00Z");
    private static final Instant UPDATED_AT = Instant.parse("2026-12-30T12:00:00Z");
    private static final Map<String, Object> STATE = Map.of("v", 1);

    @Mock SavedViewService service;
    @InjectMocks MeSavedViewController controller;

    private final UUID userId = UUID.randomUUID();
    private final UUID viewId = UUID.randomUUID();
    private final Authentication caller = new TestingAuthenticationToken(JwtClaims.forSystemRole(
            userId, "alice@example.com", UserRoleType.READONLY, UUID.randomUUID(), false), null);
    private final SavedViewView view = new SavedViewView(viewId, SavedViewList.AUDIT_LOG, "Mine", STATE, true,
            CREATED_AT, UPDATED_AT);
    private final SavedViewResponse response = new SavedViewResponse(viewId, "audit_log", "Mine", true, STATE,
            CREATED_AT, UPDATED_AT);

    @Test
    void listReadsTheCallersViewsOfTheNamedList() {
        when(service.list(userId, SavedViewList.AUDIT_LOG)).thenReturn(List.of(view));

        assertThat(controller.list("audit_log", caller)).containsExactly(response);
    }

    @Test
    void createSavesForTheCaller() {
        when(service.create(userId, new SaveSavedViewCommand(SavedViewList.AUDIT_LOG, "Mine", STATE, true)))
                .thenReturn(view);

        assertThat(controller.create(new CreateSavedViewRequest("audit_log", "Mine", STATE, true), caller))
                .isEqualTo(response);
    }

    @Test
    void updateReplacesTheCallersView() {
        when(service.update(userId, viewId, new SaveSavedViewCommand(null, "Mine", STATE, true))).thenReturn(view);

        assertThat(controller.update(viewId, new UpdateSavedViewRequest("Mine", STATE, true), caller))
                .isEqualTo(response);
    }

    @Test
    void deleteRemovesTheCallersView() {
        controller.delete(viewId, caller);

        verify(service).delete(userId, viewId);
    }

    @Test
    void anUnknownListNeverReachesTheService() {
        assertThatThrownBy(() -> controller.list("users", caller)).isInstanceOf(SavedViewInvalidException.class);
        assertThatThrownBy(() -> controller.create(new CreateSavedViewRequest("users", "a", STATE, true), caller))
                .isInstanceOf(SavedViewInvalidException.class);
        verifyNoInteractions(service);
    }
}
