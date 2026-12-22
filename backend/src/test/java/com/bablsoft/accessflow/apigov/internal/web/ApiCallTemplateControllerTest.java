package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateChangeType;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateFilter;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateService;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateService.CreateApiCallTemplateCommand;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateService.UpdateApiCallTemplateCommand;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateVersionService;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateVersionView;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateView;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateVisibility;
import com.bablsoft.accessflow.apigov.api.ApiFormField;
import com.bablsoft.accessflow.apigov.api.ApiFormField.ApiFormFieldType;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.security.api.JwtClaims;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.MessageSource;
import org.springframework.data.domain.Pageable;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ApiCallTemplateControllerTest {

    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");
    private static final ApiFormField FIELD = new ApiFormField("k", ApiFormFieldType.TEXT, "v", null, null);

    private final UUID orgId = UUID.randomUUID();
    private final UUID user = UUID.randomUUID();
    private final UUID id = UUID.randomUUID();
    private final UUID versionId = UUID.randomUUID();
    private final UUID connectorId = UUID.randomUUID();
    private final RequestAuditContext auditContext = new RequestAuditContext("203.0.113.9", "ua/1");
    private final Authentication auth = new UsernamePasswordAuthenticationToken(
            JwtClaims.forSystemRole(user, "a@example.com", UserRoleType.ANALYST, orgId), "n/a", List.of());

    private ApiCallTemplateService templates;
    private ApiCallTemplateVersionService versions;
    private AuditLogService auditLog;
    private ApiCallTemplateController controller;

    @BeforeEach
    void setUp() {
        templates = mock(ApiCallTemplateService.class);
        versions = mock(ApiCallTemplateVersionService.class);
        auditLog = mock(AuditLogService.class);
        var messages = mock(MessageSource.class);
        when(messages.getMessage(any(String.class), any(), any())).thenAnswer(i -> i.getArgument(0));
        controller = new ApiCallTemplateController(templates, versions, new ApiGovAuditWriter(auditLog),
                messages);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(
                new MockHttpServletRequest("POST", "/api/v1/api-call-templates")));
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
    }

    private ApiCallTemplateView view(UUID owner, UUID connector) {
        return new ApiCallTemplateView(id, orgId, owner, "Ada", connector, "weekly", "desc", List.of("t"),
                ApiCallTemplateVisibility.TEAM, "op", "GET", "/orders", Map.of("H", "1"), Map.of("q", "2"),
                ApiBodyType.FORM_DATA, "ct", "body", List.of(FIELD), "f.bin", 3, NOW, NOW.plusSeconds(1));
    }

    private ApiCallTemplateVersionView version() {
        return new ApiCallTemplateVersionView(versionId, id, 2, connectorId, "weekly", "desc", List.of("t"),
                ApiCallTemplateVisibility.TEAM, "op", "GET", "/orders", Map.of("H", "1"), Map.of("q", "2"),
                ApiBodyType.FORM_DATA, "ct", "body", List.of(FIELD), "f.bin",
                ApiCallTemplateChangeType.UPDATED, user, "Ada", NOW);
    }

    private AuditEntry audited(AuditAction action) {
        var captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLog).record(captor.capture());
        var entry = captor.getValue();
        assertThat(entry.action()).isEqualTo(action);
        assertThat(entry.resourceType()).isEqualTo(AuditResourceType.API_CALL_TEMPLATE);
        assertThat(entry.resourceId()).isEqualTo(id);
        assertThat(entry.metadata()).containsEntry("visibility", "TEAM").containsEntry("version_number", 3);
        return entry;
    }

    @Test
    void listPassesTheFiltersBoundsThePageAndMarksOwnTemplatesEditable() {
        when(templates.list(any(), any(), any(), any())).thenReturn(new PageResponse<>(
                List.of(view(user, null), view(UUID.randomUUID(), null)), 1, 100, 102, 2));

        var page = controller.list("text", ApiCallTemplateVisibility.TEAM, connectorId, "t", auth,
                org.springframework.data.domain.PageRequest.of(1, 2000));

        verify(templates).list(orgId, user, new ApiCallTemplateFilter(connectorId, "t",
                ApiCallTemplateVisibility.TEAM, "text"), PageRequest.of(1, 100));
        assertThat(page.content()).extracting(ApiCallTemplateResponse::editable).containsExactly(true, false);
        assertThat(page.page()).isEqualTo(1);
        assertThat(page.size()).isEqualTo(100);
        assertThat(page.totalElements()).isEqualTo(102);
        assertThat(page.totalPages()).isEqualTo(2);
        verifyNoInteractions(auditLog);
    }

    @Test
    void createReturns201WithLocationAndAudits() {
        when(templates.create(any())).thenReturn(view(user, connectorId));
        var body = new CreateApiCallTemplateRequest("weekly", "desc", List.of("t"),
                ApiCallTemplateVisibility.TEAM, connectorId, "op", "GET", "/orders", Map.of("H", "1"),
                Map.of("q", "2"), ApiBodyType.FORM_DATA, "ct", "body", List.of(FIELD), "f.bin", null);

        var response = controller.create(body, auth, auditContext);

        assertThat(response.getStatusCode().value()).isEqualTo(201);
        assertThat(response.getHeaders().getLocation()).hasPath("/api/v1/api-call-templates/" + id);
        verify(templates).create(new CreateApiCallTemplateCommand(orgId, user, connectorId, "weekly", "desc",
                List.of("t"), ApiCallTemplateVisibility.TEAM, "op", "GET", "/orders", Map.of("H", "1"),
                Map.of("q", "2"), ApiBodyType.FORM_DATA, "ct", "body", List.of(FIELD), "f.bin"));
        var entry = audited(AuditAction.API_CALL_TEMPLATE_CREATED);
        assertThat(entry.metadata()).containsEntry("connector_id", connectorId.toString());
        assertThat(entry.actorId()).isEqualTo(user);
        assertThat(entry.ipAddress()).isEqualTo("203.0.113.9");
    }

    @Test
    void getMapsEveryField() {
        when(templates.get(id, orgId, user)).thenReturn(view(user, connectorId));

        assertThat(controller.get(id, auth)).isEqualTo(new ApiCallTemplateResponse(id, orgId, user, "Ada",
                connectorId, "weekly", "desc", List.of("t"), ApiCallTemplateVisibility.TEAM, "op", "GET",
                "/orders", Map.of("H", "1"), Map.of("q", "2"), ApiBodyType.FORM_DATA, "ct", "body",
                List.of(FIELD), "f.bin", 3, true, NOW, NOW.plusSeconds(1)));
    }

    @Test
    void updateDelegatesAndAuditsWithoutAnAbsentConnector() {
        when(templates.update(eq(id), eq(orgId), eq(user), any())).thenReturn(view(user, null));
        var body = new UpdateApiCallTemplateRequest("weekly", "desc", List.of("t"),
                ApiCallTemplateVisibility.TEAM, null, "op", "GET", "/orders", null, null, null, "ct", "body",
                null, "f.bin", null);

        assertThat(controller.update(id, body, auth, auditContext).name()).isEqualTo("weekly");

        verify(templates).update(id, orgId, user, new UpdateApiCallTemplateCommand(null, "weekly", "desc",
                List.of("t"), ApiCallTemplateVisibility.TEAM, "op", "GET", "/orders", null, null, null, "ct",
                "body", null, "f.bin"));
        assertThat(audited(AuditAction.API_CALL_TEMPLATE_UPDATED).metadata()).doesNotContainKey("connector_id");
    }

    @Test
    void deleteAuditsWhatWasDeleted() {
        when(templates.delete(id, orgId, user)).thenReturn(view(user, connectorId));

        controller.delete(id, auth, auditContext);

        assertThat(audited(AuditAction.API_CALL_TEMPLATE_DELETED).metadata())
                .containsEntry("connector_id", connectorId.toString());
    }

    @Test
    void versionsAreListedAndRead() {
        when(versions.listVersions(id, orgId, user, PageRequest.of(0, 100)))
                .thenReturn(new PageResponse<>(List.of(version()), 0, 100, 1, 1));
        when(versions.getVersion(id, versionId, orgId, user)).thenReturn(version());
        var expected = new ApiCallTemplateVersionResponse(versionId, id, 2, connectorId, "weekly", "desc",
                List.of("t"), ApiCallTemplateVisibility.TEAM, "op", "GET", "/orders", Map.of("H", "1"),
                Map.of("q", "2"), ApiBodyType.FORM_DATA, "ct", "body", List.of(FIELD), "f.bin",
                ApiCallTemplateChangeType.UPDATED, user, "Ada", NOW);

        assertThat(controller.listVersions(id, auth, Pageable.unpaged()))
                .isEqualTo(new ApiCallTemplateVersionPageResponse(List.of(expected), 0, 100, 1, 1));
        assertThat(controller.getVersion(id, versionId, auth)).isEqualTo(expected);
        verifyNoInteractions(auditLog);
    }

    @Test
    void restoreAuditsTheRestoredVersion() {
        when(templates.restoreVersion(id, versionId, orgId, user)).thenReturn(view(user, null));

        assertThat(controller.restoreVersion(id, versionId, auth, auditContext).versionNumber()).isEqualTo(3);

        assertThat(audited(AuditAction.API_CALL_TEMPLATE_RESTORED).metadata())
                .containsEntry("restored_version_id", versionId.toString());
    }

    @Test
    void anUnreadableBodyIs400() {
        var problem = controller.handleUnreadableBody(mock(HttpMessageNotReadableException.class));

        assertThat(problem.getStatus()).isEqualTo(400);
        assertThat(problem.getDetail()).isEqualTo("error.api_call_template_body_unreadable");
        assertThat(problem.getProperties()).containsEntry("error", "VALIDATION_ERROR");
    }
}
