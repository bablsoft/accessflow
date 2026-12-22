package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateChangeType;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateVisibility;
import com.bablsoft.accessflow.apigov.api.ApiFormField;
import com.bablsoft.accessflow.apigov.api.ApiFormField.ApiFormFieldType;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiCallTemplateEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiCallTemplateVersionEntity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.json.JsonMapper;

import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class ApiCallTemplateMapperTest {

    private static final ApiFormField FIELD =
            new ApiFormField("k", ApiFormFieldType.TEXT, "v", null, null);

    private final ApiCallTemplateMapper mapper = new ApiCallTemplateMapper(JsonMapper.builder().build());
    private final ApiCallTemplateEntity template = ApiCallTemplateFixtures.template(UUID.randomUUID(),
            UUID.randomUUID(), ApiCallTemplateVisibility.TEAM);

    @Test
    void templateViewCarriesEveryField() {
        var view = mapper.toView(template, "Ada", 3);

        assertThat(view.id()).isEqualTo(template.getId());
        assertThat(view.organizationId()).isEqualTo(template.getOrganizationId());
        assertThat(view.ownerId()).isEqualTo(template.getOwnerId());
        assertThat(view.ownerDisplayName()).isEqualTo("Ada");
        assertThat(view.connectorId()).isEqualTo(template.getConnectorId());
        assertThat(view.name()).isEqualTo("Weekly orders");
        assertThat(view.description()).isEqualTo("Open orders");
        assertThat(view.tags()).containsExactly("finance", "weekly");
        assertThat(view.visibility()).isEqualTo(ApiCallTemplateVisibility.TEAM);
        assertThat(view.operationId()).isEqualTo("listOrders");
        assertThat(view.verb()).isEqualTo("GET");
        assertThat(view.requestPath()).isEqualTo("/orders");
        assertThat(view.requestHeaders()).containsEntry("X-Team", "ops").hasSize(2);
        assertThat(view.queryParams()).isEqualTo(Map.of("status", "open"));
        assertThat(view.bodyType()).isEqualTo(ApiBodyType.FORM_DATA);
        assertThat(view.requestContentType()).isEqualTo("multipart/form-data");
        assertThat(view.requestBody()).isEqualTo("raw");
        assertThat(view.formFields()).containsExactly(FIELD);
        assertThat(view.binaryFilename()).isEqualTo("orders.bin");
        assertThat(view.versionNumber()).isEqualTo(3);
        assertThat(view.createdAt()).isEqualTo(ApiCallTemplateFixtures.CREATED);
        assertThat(view.updatedAt()).isEqualTo(ApiCallTemplateFixtures.CREATED);
    }

    @Test
    void versionViewCarriesEveryField() {
        var version = ApiCallTemplateFixtures.version(template, 2);

        var view = mapper.toView(version, "Ada");

        assertThat(view.id()).isEqualTo(version.getId());
        assertThat(view.templateId()).isEqualTo(template.getId());
        assertThat(view.versionNumber()).isEqualTo(2);
        assertThat(view.connectorId()).isEqualTo(template.getConnectorId());
        assertThat(view.name()).isEqualTo("Weekly orders");
        assertThat(view.description()).isEqualTo("Open orders");
        assertThat(view.tags()).containsExactly("finance", "weekly");
        assertThat(view.visibility()).isEqualTo(ApiCallTemplateVisibility.TEAM);
        assertThat(view.operationId()).isEqualTo("listOrders");
        assertThat(view.verb()).isEqualTo("GET");
        assertThat(view.requestPath()).isEqualTo("/orders");
        assertThat(view.requestHeaders()).hasSize(2);
        assertThat(view.queryParams()).hasSize(1);
        assertThat(view.bodyType()).isEqualTo(ApiBodyType.FORM_DATA);
        assertThat(view.requestContentType()).isEqualTo("multipart/form-data");
        assertThat(view.requestBody()).isEqualTo("raw");
        assertThat(view.formFields()).containsExactly(FIELD);
        assertThat(view.binaryFilename()).isEqualTo("orders.bin");
        assertThat(view.changeType()).isEqualTo(ApiCallTemplateChangeType.CREATED);
        assertThat(view.authorId()).isEqualTo(template.getOwnerId());
        assertThat(view.authorDisplayName()).isEqualTo("Ada");
        assertThat(view.createdAt()).isEqualTo(ApiCallTemplateFixtures.CREATED);
    }

    @Test
    void contentSurvivesTheTripToASnapshotAndBack() {
        var snapshot = new ApiCallTemplateVersionEntity();
        mapper.copyContent(template, snapshot);
        assertThat(mapper.sameContent(snapshot, template)).isTrue();
        assertThat(snapshot.getTags()).isNotSameAs(template.getTags());

        var restored = new ApiCallTemplateEntity();
        mapper.copyContent(snapshot, restored);
        assertThat(mapper.sameContent(snapshot, restored)).isTrue();
    }

    @Test
    void jsonSpacingAndKeyOrderAreNotAChange() {
        assertThat(mapper.sameContent(ApiCallTemplateFixtures.version(template, 1), template)).isTrue();
    }

    static Stream<Consumer<ApiCallTemplateEntity>> anyFieldChanged() {
        return Stream.of(
                t -> t.setConnectorId(null),
                t -> t.setName("weekly orders"),
                t -> t.setDescription(null),
                t -> t.setTags(new String[] {"weekly", "finance"}),
                t -> t.setVisibility(ApiCallTemplateVisibility.PRIVATE),
                t -> t.setOperationId(null),
                t -> t.setVerb("POST"),
                t -> t.setRequestPath("/invoices"),
                t -> t.setRequestHeaders("{}"),
                t -> t.setQueryParams("{\"status\":\"closed\"}"),
                t -> t.setBodyType(ApiBodyType.NONE),
                t -> t.setRequestContentType(null),
                t -> t.setRequestBody(null),
                t -> t.setFormFields("[]"),
                t -> t.setBinaryFilename(null));
    }

    @ParameterizedTest
    @MethodSource("anyFieldChanged")
    void aChangeToAnyContentFieldIsDetected(Consumer<ApiCallTemplateEntity> change) {
        var version = ApiCallTemplateFixtures.version(template, 1);
        change.accept(template);
        assertThat(mapper.sameContent(version, template)).isFalse();
    }

    @Test
    void writesNullAsEmptyAndDropsNullFormFields() {
        assertThat(mapper.writeMap(null)).isEqualTo("{}");
        assertThat(mapper.writeMap(Map.of("a", "b"))).isEqualTo("{\"a\":\"b\"}");
        assertThat(mapper.writeFormFields(null)).isEqualTo("[]");

        template.setFormFields(mapper.writeFormFields(Arrays.asList(null, FIELD)));
        assertThat(mapper.toView(template, null, 1).formFields()).containsExactly(FIELD);
    }
}
