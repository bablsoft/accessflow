package com.bablsoft.accessflow.apigov.internal.persistence.repo;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateChangeType;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateVisibility;
import com.bablsoft.accessflow.apigov.api.ApiPaginationStopReason;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiCallTemplateEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiCallTemplateVersionEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiOperationPaginationEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiRequestEntity;
import com.bablsoft.accessflow.core.api.QueryStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Entity ↔ DDL parity for the #977 template, recurrence and pagination storage under
 * {@code ddl-auto=validate}: every column and pg enum round-trips, and the foreign keys and unique
 * constraints behave as documented.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class ApiGovPersistenceIntegrationTest {

    @Autowired
    private ApiCallTemplateRepository templateRepository;

    @Autowired
    private ApiCallTemplateVersionRepository versionRepository;

    @Autowired
    private ApiOperationPaginationRepository paginationRepository;

    @Autowired
    private ApiConnectorRepository connectorRepository;

    @Autowired
    private ApiRequestRepository requestRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private UUID organizationId;
    private UUID ownerId;

    @BeforeEach
    void setUp() {
        organizationId = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO organizations (id, name, slug) VALUES (?, ?, ?)",
                organizationId, "templates", "templates-" + organizationId);
        ownerId = user();
    }

    private UUID user() {
        var id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO users (id, organization_id, email, role) "
                        + "VALUES (?, ?, ?, 'ANALYST'::user_role_type)",
                id, organizationId, id + "@example.com");
        return id;
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    private ApiConnectorEntity connector() {
        var e = new ApiConnectorEntity();
        e.setId(UUID.randomUUID());
        e.setOrganizationId(organizationId);
        e.setName("connector-" + UUID.randomUUID());
        e.setProtocol(ApiProtocol.REST);
        e.setBaseUrl("https://api.example.com");
        return e;
    }

    private ApiCallTemplateEntity template(UUID owner, String name) {
        var e = new ApiCallTemplateEntity();
        e.setId(UUID.randomUUID());
        e.setOrganizationId(organizationId);
        e.setOwnerId(owner);
        e.setName(name);
        e.setVisibility(ApiCallTemplateVisibility.PRIVATE);
        e.setVerb("GET");
        e.setRequestPath("/orders");
        return e;
    }

    private ApiCallTemplateVersionEntity version(ApiCallTemplateEntity template, int number,
                                                 ApiCallTemplateChangeType changeType) {
        var e = new ApiCallTemplateVersionEntity();
        e.setId(UUID.randomUUID());
        e.setTemplateId(template.getId());
        e.setOrganizationId(organizationId);
        e.setVersionNumber(number);
        e.setName(template.getName());
        e.setVisibility(template.getVisibility());
        e.setVerb(template.getVerb());
        e.setRequestPath(template.getRequestPath());
        e.setChangeType(changeType);
        e.setAuthorId(ownerId);
        return e;
    }

    private static ApiOperationPaginationEntity pagination(UUID connectorId, String operationId) {
        var e = new ApiOperationPaginationEntity();
        e.setId(UUID.randomUUID());
        e.setConnectorId(connectorId);
        e.setOperationId(operationId);
        e.setConfig("{\"strategy\":\"LINK_HEADER\"}");
        return e;
    }

    private ApiRequestEntity request() {
        var e = new ApiRequestEntity();
        e.setId(UUID.randomUUID());
        e.setConnectorId(UUID.randomUUID());
        e.setOrganizationId(organizationId);
        e.setSubmittedBy(ownerId);
        e.setVerb("GET");
        e.setRequestPath("/orders");
        e.setStatus(QueryStatus.APPROVED);
        return e;
    }

    @Test
    void templateRoundTripsEveryColumn() {
        var connector = connectorRepository.save(connector());
        var createdAt = now().minus(1, ChronoUnit.DAYS);
        var updatedAt = now();
        var template = template(ownerId, "Weekly orders");
        template.setConnectorId(connector.getId());
        template.setDescription("Every open order");
        template.setTags(new String[] {"finance", "weekly"});
        template.setVisibility(ApiCallTemplateVisibility.TEAM);
        template.setOperationId("createOrder");
        template.setVerb("POST");
        template.setRequestHeaders("{\"Accept\":\"application/json\"}");
        template.setQueryParams("{\"status\":\"open\"}");
        template.setBodyType(ApiBodyType.FORM_DATA);
        template.setRequestContentType("multipart/form-data");
        template.setRequestBody("body");
        template.setFormFields("[{\"key\":\"file\"}]");
        template.setBinaryFilename("orders.csv");
        template.setCreatedAt(createdAt);
        template.setUpdatedAt(updatedAt);
        templateRepository.save(template);

        var loaded = templateRepository.findById(template.getId()).orElseThrow();
        assertThat(loaded.getOrganizationId()).isEqualTo(organizationId);
        assertThat(loaded.getOwnerId()).isEqualTo(ownerId);
        assertThat(loaded.getConnectorId()).isEqualTo(connector.getId());
        assertThat(loaded.getName()).isEqualTo("Weekly orders");
        assertThat(loaded.getDescription()).isEqualTo("Every open order");
        assertThat(loaded.getTags()).containsExactly("finance", "weekly");
        assertThat(loaded.getVisibility()).isEqualTo(ApiCallTemplateVisibility.TEAM);
        assertThat(loaded.getOperationId()).isEqualTo("createOrder");
        assertThat(loaded.getVerb()).isEqualTo("POST");
        assertThat(loaded.getRequestPath()).isEqualTo("/orders");
        assertThat(loaded.getRequestHeaders()).contains("Accept", "application/json");
        assertThat(loaded.getQueryParams()).contains("status", "open");
        assertThat(loaded.getBodyType()).isEqualTo(ApiBodyType.FORM_DATA);
        assertThat(loaded.getRequestContentType()).isEqualTo("multipart/form-data");
        assertThat(loaded.getRequestBody()).isEqualTo("body");
        assertThat(loaded.getFormFields()).contains("key", "file");
        assertThat(loaded.getBinaryFilename()).isEqualTo("orders.csv");
        assertThat(loaded.getVersion()).isZero();
        assertThat(loaded.getCreatedAt()).isEqualTo(createdAt);
        assertThat(loaded.getUpdatedAt()).isEqualTo(updatedAt);
    }

    @Test
    void templateInsertedWithOnlyTheRequiredColumnsReadsBackWithDefaults() {
        var id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO api_call_templates "
                        + "(id, organization_id, owner_id, name, visibility, verb, request_path) "
                        + "VALUES (?, ?, ?, 'minimal', 'PRIVATE'::api_call_template_visibility, 'GET', '/x')",
                id, organizationId, ownerId);

        var loaded = templateRepository.findById(id).orElseThrow();

        assertThat(loaded.getTags()).isEmpty();
        assertThat(loaded.getRequestHeaders()).isEqualTo("{}");
        assertThat(loaded.getQueryParams()).isEqualTo("{}");
        assertThat(loaded.getFormFields()).isEqualTo("[]");
        assertThat(loaded.getBodyType()).isEqualTo(ApiBodyType.RAW);
        assertThat(loaded.getConnectorId()).isNull();
        assertThat(loaded.getCreatedAt()).isNotNull();
        assertThat(loaded.getUpdatedAt()).isNotNull();
    }

    @Test
    void staleTemplateSaveIsRejectedByTheVersionColumn() {
        var id = templateRepository.save(template(ownerId, "contended")).getId();
        var first = templateRepository.findById(id).orElseThrow();
        var stale = templateRepository.findById(id).orElseThrow();
        first.setDescription("first");
        templateRepository.save(first);
        stale.setDescription("stale");

        assertThatThrownBy(() -> templateRepository.save(stale))
                .isInstanceOf(ObjectOptimisticLockingFailureException.class);
    }

    @Test
    void templateNamesAreUniquePerOwnerIgnoringCase() {
        var saved = templateRepository.saveAndFlush(template(ownerId, "Weekly Orders"));

        assertThatThrownBy(() -> templateRepository.saveAndFlush(template(ownerId, "weekly orders")))
                .isInstanceOf(DataIntegrityViolationException.class);
        var otherOwner = user();
        var other = templateRepository.saveAndFlush(template(otherOwner, "weekly orders"));

        assertThat(templateRepository.findByOrganizationIdAndOwnerIdAndNameIgnoreCase(
                organizationId, ownerId, "WEEKLY ORDERS")).map(ApiCallTemplateEntity::getId)
                .contains(saved.getId());
        assertThat(templateRepository.findByOrganizationIdAndOwnerIdAndNameIgnoreCase(
                organizationId, otherOwner, "WEEKLY ORDERS")).map(ApiCallTemplateEntity::getId)
                .contains(other.getId());
        assertThat(templateRepository.findByOrganizationIdAndOwnerIdAndNameIgnoreCase(
                organizationId, ownerId, "other")).isEmpty();
    }

    @Test
    void versionRoundTripsEveryColumn() {
        var template = templateRepository.save(template(ownerId, "versioned"));
        // Neither the connector nor the author carries a foreign key on a snapshot.
        var connectorId = UUID.randomUUID();
        var authorId = UUID.randomUUID();
        var createdAt = now();
        var version = version(template, 1, ApiCallTemplateChangeType.CREATED);
        version.setConnectorId(connectorId);
        version.setAuthorId(authorId);
        version.setDescription("first");
        version.setTags(new String[] {"finance"});
        version.setVisibility(ApiCallTemplateVisibility.TEAM);
        version.setOperationId("uploadOrder");
        version.setRequestHeaders("{\"Accept\":\"text/csv\"}");
        version.setQueryParams("{\"dry\":\"true\"}");
        version.setBodyType(ApiBodyType.BINARY);
        version.setRequestContentType("text/csv");
        version.setRequestBody("YQ==");
        version.setFormFields("[{\"key\":\"k\"}]");
        version.setBinaryFilename("orders.csv");
        version.setCreatedAt(createdAt);
        versionRepository.save(version);

        var loaded = versionRepository.findByTemplateIdAndId(template.getId(), version.getId()).orElseThrow();
        assertThat(loaded.getOrganizationId()).isEqualTo(organizationId);
        assertThat(loaded.getVersionNumber()).isEqualTo(1);
        assertThat(loaded.getConnectorId()).isEqualTo(connectorId);
        assertThat(loaded.getAuthorId()).isEqualTo(authorId);
        assertThat(loaded.getName()).isEqualTo("versioned");
        assertThat(loaded.getDescription()).isEqualTo("first");
        assertThat(loaded.getTags()).containsExactly("finance");
        assertThat(loaded.getVisibility()).isEqualTo(ApiCallTemplateVisibility.TEAM);
        assertThat(loaded.getOperationId()).isEqualTo("uploadOrder");
        assertThat(loaded.getVerb()).isEqualTo("GET");
        assertThat(loaded.getRequestPath()).isEqualTo("/orders");
        assertThat(loaded.getRequestHeaders()).contains("text/csv");
        assertThat(loaded.getQueryParams()).contains("dry");
        assertThat(loaded.getBodyType()).isEqualTo(ApiBodyType.BINARY);
        assertThat(loaded.getRequestContentType()).isEqualTo("text/csv");
        assertThat(loaded.getRequestBody()).isEqualTo("YQ==");
        assertThat(loaded.getFormFields()).contains("key");
        assertThat(loaded.getBinaryFilename()).isEqualTo("orders.csv");
        assertThat(loaded.getChangeType()).isEqualTo(ApiCallTemplateChangeType.CREATED);
        assertThat(loaded.getCreatedAt()).isEqualTo(createdAt);
        assertThat(versionRepository.findByTemplateIdAndId(UUID.randomUUID(), version.getId())).isEmpty();
    }

    @Test
    void versionsListNewestFirstRoundTripEveryChangeTypeAndRejectADuplicateNumber() {
        var template = templateRepository.save(template(ownerId, "history"));
        var types = ApiCallTemplateChangeType.values();
        for (int i = 0; i < types.length; i++) {
            versionRepository.save(version(template, i + 1, types[i]));
        }

        assertThat(versionRepository.findByTemplateIdOrderByVersionNumberDesc(template.getId(),
                PageRequest.of(0, 10)).getContent())
                .extracting(ApiCallTemplateVersionEntity::getChangeType)
                .containsExactly(types[2], types[1], types[0]);
        assertThat(versionRepository.findTopByTemplateIdOrderByVersionNumberDesc(template.getId()))
                .map(ApiCallTemplateVersionEntity::getVersionNumber).contains(3);
        assertThatThrownBy(() -> versionRepository.saveAndFlush(
                version(template, 3, ApiCallTemplateChangeType.UPDATED)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void deletingATemplateCascadesToItsVersions() {
        var template = templateRepository.save(template(ownerId, "doomed"));
        var version = versionRepository.save(version(template, 1, ApiCallTemplateChangeType.CREATED));

        templateRepository.deleteById(template.getId());

        assertThat(versionRepository.findById(version.getId())).isEmpty();
    }

    @Test
    void deletingTheOwnerCascadesToTheirTemplates() {
        var template = templateRepository.save(template(ownerId, "owned"));

        jdbcTemplate.update("DELETE FROM users WHERE id = ?", ownerId);

        assertThat(templateRepository.findById(template.getId())).isEmpty();
    }

    @Test
    void deletingAConnectorUnpinsTemplatesAndCascadesToPagination() {
        var connector = connectorRepository.save(connector());
        var pinned = template(ownerId, "pinned");
        pinned.setConnectorId(connector.getId());
        templateRepository.save(pinned);
        var pagination = paginationRepository.save(pagination(connector.getId(), "listOrders"));

        connectorRepository.deleteById(connector.getId());

        assertThat(templateRepository.findById(pinned.getId()).orElseThrow().getConnectorId()).isNull();
        assertThat(paginationRepository.findById(pagination.getId())).isEmpty();
    }

    @Test
    void operationPaginationRoundTripsAndIsUniquePerConnectorAndOperation() {
        var connector = connectorRepository.save(connector());
        var other = connectorRepository.save(connector());
        var createdAt = now().minus(1, ChronoUnit.HOURS);
        var updatedAt = now();
        var orders = pagination(connector.getId(), "listOrders");
        orders.setCreatedAt(createdAt);
        orders.setUpdatedAt(updatedAt);
        paginationRepository.saveAndFlush(orders);
        var users = paginationRepository.saveAndFlush(pagination(connector.getId(), "listUsers"));
        paginationRepository.saveAndFlush(pagination(other.getId(), "listOrders"));

        var loaded = paginationRepository.findByConnectorIdAndOperationId(connector.getId(), "listOrders")
                .orElseThrow();
        assertThat(loaded.getId()).isEqualTo(orders.getId());
        assertThat(loaded.getConfig()).contains("strategy", "LINK_HEADER");
        assertThat(loaded.getCreatedAt()).isEqualTo(createdAt);
        assertThat(loaded.getUpdatedAt()).isEqualTo(updatedAt);
        assertThat(paginationRepository.findByConnectorId(connector.getId()))
                .extracting(ApiOperationPaginationEntity::getId)
                .containsExactlyInAnyOrder(orders.getId(), users.getId());
        assertThatThrownBy(() -> paginationRepository.saveAndFlush(pagination(connector.getId(), "listOrders")))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void connectorPaginationDefaultsAreNullUntilSet() {
        var id = connectorRepository.save(connector()).getId();
        var loaded = connectorRepository.findById(id).orElseThrow();
        assertThat(loaded.getPaginationDefaults()).isNull();

        loaded.setPaginationDefaults("{\"strategy\":\"OFFSET\"}");
        connectorRepository.save(loaded);

        assertThat(connectorRepository.findById(id).orElseThrow().getPaginationDefaults()).contains("OFFSET");
    }

    @Test
    void requestRoundTripsEveryNewColumn() {
        var parent = requestRepository.save(request());
        var until = now().plus(30, ChronoUnit.DAYS);
        var nextRunAt = now().plus(1, ChronoUnit.DAYS);

        for (var stopReason : ApiPaginationStopReason.values()) {
            var request = request();
            request.setRecurrenceRule("0 0 9 * * MON");
            request.setRecurrenceUntil(until);
            request.setRecurrenceNextRunAt(nextRunAt);
            request.setRecurrenceHaltedReason("PERMISSION_LOST");
            request.setRecurringParentId(parent.getId());
            request.setPagesFetched(3);
            request.setPaginationStopReason(stopReason);
            requestRepository.save(request);

            var loaded = requestRepository.findById(request.getId()).orElseThrow();
            assertThat(loaded.getRecurrenceRule()).isEqualTo("0 0 9 * * MON");
            assertThat(loaded.getRecurrenceUntil()).isEqualTo(until);
            assertThat(loaded.getRecurrenceNextRunAt()).isEqualTo(nextRunAt);
            assertThat(loaded.getRecurrenceHaltedReason()).isEqualTo("PERMISSION_LOST");
            assertThat(loaded.getRecurringParentId()).isEqualTo(parent.getId());
            assertThat(loaded.getPagesFetched()).isEqualTo(3);
            assertThat(loaded.getPaginationStopReason()).isEqualTo(stopReason);
        }
    }

    @Test
    void requestWrittenWithoutTheNewColumnsReadsBackNull() {
        var id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO api_requests "
                        + "(id, connector_id, organization_id, submitted_by, verb, request_path) "
                        + "VALUES (?, ?, ?, ?, 'GET', '/orders')",
                id, UUID.randomUUID(), organizationId, ownerId);

        var loaded = requestRepository.findById(id).orElseThrow();

        assertThat(loaded.getRecurrenceRule()).isNull();
        assertThat(loaded.getRecurrenceUntil()).isNull();
        assertThat(loaded.getRecurrenceNextRunAt()).isNull();
        assertThat(loaded.getRecurrenceHaltedReason()).isNull();
        assertThat(loaded.getRecurringParentId()).isNull();
        assertThat(loaded.getPagesFetched()).isNull();
        assertThat(loaded.getPaginationStopReason()).isNull();
    }

    @Test
    void anOccurrenceMustPointAtAnExistingParent() {
        var orphan = request();
        orphan.setRecurringParentId(UUID.randomUUID());

        assertThatThrownBy(() -> requestRepository.saveAndFlush(orphan))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
