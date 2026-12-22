package com.bablsoft.accessflow.apigov.api;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The remaining #977 {@code apigov.api} records and exceptions: every component lands where it is named. */
class ApiCallTemplateAndPaginationTypesTest {

    @Test
    void templateExceptionsCarryTheirSubject() {
        var templateId = UUID.randomUUID();
        var versionId = UUID.randomUUID();

        var notFound = new ApiCallTemplateNotFoundException(templateId);
        assertThat(notFound).isInstanceOf(ApiGovException.class).hasMessageContaining(templateId.toString());
        assertThat(notFound.templateId()).isEqualTo(templateId);

        var denied = new ApiCallTemplateAccessDeniedException(templateId);
        assertThat(denied).isInstanceOf(ApiGovException.class).hasMessageContaining(templateId.toString());
        assertThat(denied.templateId()).isEqualTo(templateId);

        var duplicate = new ApiCallTemplateNameAlreadyExistsException("weekly");
        assertThat(duplicate).isInstanceOf(ApiGovException.class).hasMessageContaining("weekly");
        assertThat(duplicate.name()).isEqualTo("weekly");

        var versionNotFound = new ApiCallTemplateVersionNotFoundException(templateId, versionId);
        assertThat(versionNotFound).isInstanceOf(ApiGovException.class)
                .hasMessageContaining(templateId.toString()).hasMessageContaining(versionId.toString());
        assertThat(versionNotFound.templateId()).isEqualTo(templateId);
        assertThat(versionNotFound.versionId()).isEqualTo(versionId);
    }

    @Test
    void validationExceptionsKeepTheResolvedMessageVerbatim() {
        assertThat(new InvalidApiRecurrenceRuleException("resolved")).isInstanceOf(ApiGovException.class)
                .hasMessage("resolved");
        assertThat(new InvalidApiPaginationConfigException("resolved")).isInstanceOf(ApiGovException.class)
                .hasMessage("resolved");
    }

    @Test
    void paginationRecordsExposeTheirComponents() {
        var config = new ApiPaginationConfig(ApiPaginationStrategy.CURSOR, "meta.next", "cursor", "offset",
                "limit", 50, "data.items", 10);
        assertThat(config.strategy()).isEqualTo(ApiPaginationStrategy.CURSOR);
        assertThat(config.cursorPath()).isEqualTo("meta.next");
        assertThat(config.cursorParam()).isEqualTo("cursor");
        assertThat(config.offsetParam()).isEqualTo("offset");
        assertThat(config.limitParam()).isEqualTo("limit");
        assertThat(config.pageSize()).isEqualTo(50);
        assertThat(config.itemsPath()).isEqualTo("data.items");
        assertThat(config.maxPages()).isEqualTo(10);

        assertThat(ResolvedApiPagination.NONE.config()).isNull();
        assertThat(ResolvedApiPagination.NONE.source()).isEqualTo(ApiPaginationSource.NONE);
        var resolved = new ResolvedApiPagination(config, ApiPaginationSource.OPERATION);
        assertThat(resolved.config()).isEqualTo(config);
        assertThat(resolved.source()).isEqualTo(ApiPaginationSource.OPERATION);

        var id = UUID.randomUUID();
        var connectorId = UUID.randomUUID();
        var created = Instant.parse("2026-12-01T10:00:00Z");
        var updated = Instant.parse("2026-12-02T10:00:00Z");
        var view = new ApiOperationPaginationView(id, connectorId, "listOrders", config, true, created, updated);
        assertThat(view.id()).isEqualTo(id);
        assertThat(view.connectorId()).isEqualTo(connectorId);
        assertThat(view.operationId()).isEqualTo("listOrders");
        assertThat(view.config()).isEqualTo(config);
        assertThat(view.orphaned()).isTrue();
        assertThat(view.createdAt()).isEqualTo(created);
        assertThat(view.updatedAt()).isEqualTo(updated);
    }

    @Test
    void templateFilterAndCommandsExposeTheirComponents() {
        var organizationId = UUID.randomUUID();
        var ownerId = UUID.randomUUID();
        var connectorId = UUID.randomUUID();
        var filter = new ApiCallTemplateFilter(connectorId, "finance", ApiCallTemplateVisibility.TEAM, "week");
        assertThat(filter.connectorId()).isEqualTo(connectorId);
        assertThat(filter.tag()).isEqualTo("finance");
        assertThat(filter.visibility()).isEqualTo(ApiCallTemplateVisibility.TEAM);
        assertThat(filter.search()).isEqualTo("week");

        var headers = Map.of("Accept", "application/json");
        var params = Map.of("status", "open");
        var create = new ApiCallTemplateService.CreateApiCallTemplateCommand(organizationId, ownerId,
                connectorId, "weekly", "desc", List.of("finance"), ApiCallTemplateVisibility.PRIVATE,
                "createOrder", "POST", "/orders", headers, params, ApiBodyType.RAW, "application/json", "{}",
                List.of(), "report.pdf");
        assertThat(create.organizationId()).isEqualTo(organizationId);
        assertThat(create.ownerId()).isEqualTo(ownerId);
        assertThat(create.connectorId()).isEqualTo(connectorId);
        assertThat(create.requestHeaders()).isEqualTo(headers);
        assertThat(create.queryParams()).isEqualTo(params);
        assertThat(create.requestContentType()).isEqualTo("application/json");
        assertThat(create.requestBody()).isEqualTo("{}");
        assertThat(create.binaryFilename()).isEqualTo("report.pdf");

        var update = new ApiCallTemplateService.UpdateApiCallTemplateCommand(connectorId, "weekly", "desc",
                List.of("finance"), ApiCallTemplateVisibility.PRIVATE, "createOrder", "POST", "/orders",
                headers, params, ApiBodyType.RAW, "application/json", "{}", List.of(), "report.pdf");
        assertThat(update.connectorId()).isEqualTo(connectorId);
        assertThat(update.requestHeaders()).isEqualTo(headers);
        assertThat(update.queryParams()).isEqualTo(params);
        assertThat(update.requestContentType()).isEqualTo("application/json");
        assertThat(update.requestBody()).isEqualTo("{}");
        assertThat(update.binaryFilename()).isEqualTo("report.pdf");
    }
}
