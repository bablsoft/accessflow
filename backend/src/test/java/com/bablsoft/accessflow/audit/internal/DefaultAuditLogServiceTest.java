package com.bablsoft.accessflow.audit.internal;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditChainUnverifiableException;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogQuery;
import com.bablsoft.accessflow.audit.api.AuditMetadataContributor;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.audit.internal.persistence.entity.AuditLogEntity;
import com.bablsoft.accessflow.audit.internal.persistence.repo.AuditLogRepository;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.SortOrder;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DefaultAuditLogServiceTest {

    private final AuditLogRepository repository = mock(AuditLogRepository.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final byte[] key = "01234567890123456789012345678901".getBytes();
    private final AuditChainHasher hasher = new AuditChainHasher(key, objectMapper);
    private final JdbcTemplate auditJdbcTemplate = mock(JdbcTemplate.class);
    private final PlatformTransactionManager auditTxManager = mock(PlatformTransactionManager.class);
    private final TransactionTemplate auditTransactionTemplate = new TransactionTemplate(auditTxManager);
    private final List<AuditMetadataContributor> contributors = new ArrayList<>();
    private final AuditTable auditTable = mock(AuditTable.class);
    private final DefaultAuditLogService service = new DefaultAuditLogService(
            repository, objectMapper, hasher, auditJdbcTemplate, auditTransactionTemplate,
            provider(contributors), auditTable);

    private final UUID organizationId = UUID.randomUUID();
    private final UUID actorId = UUID.randomUUID();
    private final UUID resourceId = UUID.randomUUID();

    DefaultAuditLogServiceTest() {
        // Both advisory-lock and prev-hash reads use query(sql, ResultSetExtractor, args).
        // Default behaviour: no rows / void result.
        when(auditJdbcTemplate.query(any(String.class), any(ResultSetExtractor.class), any(Object[].class)))
                .thenReturn(null);
        // The created_at read (SELECT clock_timestamp(), taken under the advisory lock)
        // uses the no-args query(sql, ResultSetExtractor) overload.
        when(auditJdbcTemplate.query(any(String.class), any(ResultSetExtractor.class)))
                .thenReturn(java.time.Instant.parse("2026-01-01T00:00:00Z"));
        when(auditJdbcTemplate.update(any(PreparedStatementCreator.class))).thenReturn(1);
        when(auditTable.qualifiedName()).thenReturn("audit_log");
        when(auditTable.is(any())).thenReturn(true);
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<AuditMetadataContributor> provider(List<AuditMetadataContributor> beans) {
        var provider = (ObjectProvider<AuditMetadataContributor>) mock(ObjectProvider.class);
        // The service resolves the stream once, in its constructor; the list is shared so tests
        // that register a contributor afterwards need a fresh service (see contributorService()).
        when(provider.orderedStream()).thenAnswer(inv -> beans.stream());
        return provider;
    }

    private DefaultAuditLogService contributorService(AuditMetadataContributor... beans) {
        return new DefaultAuditLogService(repository, objectMapper, hasher, auditJdbcTemplate,
                auditTransactionTemplate, provider(List.of(beans)), auditTable);
    }

    /** The JSON the captured insert bound at index 7. */
    private String insertedMetadataJson() throws SQLException {
        var json = ArgumentCaptor.forClass(String.class);
        verify(insertedStatement()).setString(eq(7), json.capture());
        return json.getValue();
    }

    private AuditEntry entryWith(Map<String, Object> metadata) {
        return new AuditEntry(AuditAction.QUERY_SUBMITTED, AuditResourceType.QUERY_REQUEST,
                resourceId, organizationId, actorId, metadata, null, null);
    }

    private AuditEntry entryFrom(String ipAddress) {
        return new AuditEntry(AuditAction.USER_LOGIN_FAILED, AuditResourceType.USER,
                resourceId, organizationId, null, Map.of(), ipAddress, "ua/1");
    }

    /** Runs the captured insert against a mock connection and returns the statement it filled in. */
    private PreparedStatement insertedStatement() throws SQLException {
        var captor = ArgumentCaptor.forClass(PreparedStatementCreator.class);
        verify(auditJdbcTemplate).update(captor.capture());
        var connection = mock(Connection.class);
        var statement = mock(PreparedStatement.class);
        when(connection.prepareStatement(any(String.class))).thenReturn(statement);
        captor.getValue().createPreparedStatement(connection);
        return statement;
    }

    /** The row {@link #entryFrom} produces, as the verifier reads it back with {@code ipAddress}. */
    private byte[] hashOfRowReadBackWith(UUID id, String ipAddress) {
        var row = new AuditLogEntity();
        row.setId(id);
        row.setOrganizationId(organizationId);
        row.setAction(AuditAction.USER_LOGIN_FAILED.name());
        row.setResourceType(AuditResourceType.USER.dbValue());
        row.setResourceId(resourceId);
        row.setMetadata("{}");
        row.setIpAddress(ipAddress);
        row.setUserAgent("ua/1");
        row.setCreatedAt(Instant.parse("2026-01-01T00:00:00Z"));
        return hasher.hash(row, null);
    }

    // ip_address is inet: PostgreSQL stores and returns one form of an address, so that form is
    // what must be bound and hashed, whatever spelling the caller passed.
    @Test
    void recordBindsAndHashesTheAddressInTheFormPostgresqlPrints() throws SQLException {
        var id = service.record(entryFrom("2001:DB8:0:0:0:0:0:1"));

        var statement = insertedStatement();
        verify(statement).setString(8, "2001:db8::1");
        var hash = ArgumentCaptor.forClass(byte[].class);
        verify(statement).setBytes(eq(12), hash.capture());
        assertThat(hash.getValue()).isEqualTo(hashOfRowReadBackWith(id, "2001:db8::1"));
    }

    @Test
    void recordWritesTheRowWithoutAnAddressWhenTheValueIsNotOne() throws SQLException {
        var id = service.record(entryFrom("not-an-address"));

        var statement = insertedStatement();
        verify(statement).setString(8, null);
        verify(statement).setString(9, "ua/1");
        var hash = ArgumentCaptor.forClass(byte[].class);
        verify(statement).setBytes(eq(12), hash.capture());
        assertThat(hash.getValue()).isEqualTo(hashOfRowReadBackWith(id, null));
    }

    @Test
    void recordKeepsAMissingAddressMissing() throws SQLException {
        service.record(entryFrom(null));

        verify(insertedStatement()).setString(8, null);
    }

    // metadata is jsonb and user_agent is text: PostgreSQL refuses U+0000 in either, so the row
    // is bound and hashed with U+FFFD in its place.
    @Test
    void recordBindsAndHashesMetadataAndUserAgentWithEachNulReplaced() throws SQLException {
        var id = service.record(new AuditEntry(AuditAction.ACCESS_SIMULATION_RUN, AuditResourceType.DATASOURCE,
                resourceId, organizationId, actorId, Map.of("ta\0ble", "public.orders\0"), null, "curl\0/8"));

        var statement = insertedStatement();
        verify(statement).setString(7, "{\"ta\uFFFDble\":\"public.orders\uFFFD\"}");
        verify(statement).setString(9, "curl\uFFFD/8");
        var readBack = readBack(id, "{\"ta\uFFFDble\": \"public.orders\uFFFD\"}", "curl\uFFFD/8");
        var hash = ArgumentCaptor.forClass(byte[].class);
        verify(statement).setBytes(eq(12), hash.capture());
        assertThat(hash.getValue()).isEqualTo(hasher.hash(readBack, null));
    }

    // A surrogate without its partner is bound and hashed as '?', which the driver would send for
    // it anyway. Left to the driver, a member name was sorted and hashed as one text and stored
    // as another: the name with the surrogate sorts after "kz", the stored name before it. The
    // row read back is the bound text as the driver's UTF-8 encoding of it spells it.
    @Test
    void recordBindsAndHashesMetadataAndUserAgentWithEachUnpairedSurrogateReplaced() throws SQLException {
        var id = service.record(new AuditEntry(AuditAction.ACCESS_SIMULATION_RUN, AuditResourceType.DATASOURCE,
                resourceId, organizationId, actorId, Map.of("k\uD800", "public\uDC00", "kz", "other"), null,
                "curl\uD800"));

        var statement = insertedStatement();
        var bound = ArgumentCaptor.forClass(String.class);
        verify(statement).setString(eq(7), bound.capture());
        assertThat(objectMapper.readValue(bound.getValue(), Map.class))
                .isEqualTo(Map.of("k?", "public?", "kz", "other"));
        verify(statement).setString(9, "curl?");
        var stored = new String(bound.getValue().getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
        var hash = ArgumentCaptor.forClass(byte[].class);
        verify(statement).setBytes(eq(12), hash.capture());
        assertThat(hash.getValue()).isEqualTo(hasher.hash(readBack(id, stored, "curl?"), null));
    }

    private AuditLogEntity readBack(UUID id, String metadata, String userAgent) {
        var row = new AuditLogEntity();
        row.setId(id);
        row.setOrganizationId(organizationId);
        row.setActorId(actorId);
        row.setAction(AuditAction.ACCESS_SIMULATION_RUN.name());
        row.setResourceType(AuditResourceType.DATASOURCE.dbValue());
        row.setResourceId(resourceId);
        row.setMetadata(metadata);
        row.setUserAgent(userAgent);
        row.setCreatedAt(Instant.parse("2026-01-01T00:00:00Z"));
        return row;
    }

    @Test
    void recordSaysWhichRowHadTextReplacedAndLogsNoneOfTheText() {
        var logger = (Logger) LoggerFactory.getLogger(DefaultAuditLogService.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            var id = service.record(new AuditEntry(AuditAction.ACCESS_SIMULATION_RUN,
                    AuditResourceType.DATASOURCE, resourceId, organizationId, actorId,
                    Map.of("table", "secret_orders\0"), null, "probe-agent\0"));
            service.record(entryWith(Map.of("table", "public.orders")));

            assertThat(appender.list).singleElement().satisfies(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.WARN);
                assertThat(event.getFormattedMessage())
                        .contains(id.toString(), "ACCESS_SIMULATION_RUN", organizationId.toString())
                        .doesNotContain("secret_orders", "probe-agent");
                assertThat(event.getThrowableProxy()).isNull();
            });
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void recordLeavesTextWithoutANulAsItCame() throws SQLException {
        var text = "\\u0000 \uFFFD \u0001\u00e9";

        service.record(new AuditEntry(AuditAction.ACCESS_SIMULATION_RUN, AuditResourceType.DATASOURCE,
                resourceId, organizationId, actorId, Map.of("table", text), null, text));

        var statement = insertedStatement();
        verify(statement).setString(7, objectMapper.writeValueAsString(Map.of("table", text)));
        verify(statement).setString(9, text);
    }

    @Test
    void recordKeepsAMissingUserAgentMissing() throws SQLException {
        service.record(entryWith(Map.of("table", "public.orders\0")));

        verify(insertedStatement()).setString(9, null);
    }

    @Test
    void contributedKeysAreWrittenIntoTheRowMetadata() throws SQLException {
        var service = contributorService(() -> Map.of("on_behalf_of_user_id", "alice",
                "api_key_id", "key-1"));

        service.record(entryWith(Map.of("channel", "mcp")));

        assertThat(objectMapper.readValue(insertedMetadataJson(), Map.class))
                .containsEntry("on_behalf_of_user_id", "alice")
                .containsEntry("api_key_id", "key-1")
                .containsEntry("channel", "mcp");
    }

    @Test
    void explicitMetadataWinsOverContributedKeyOnCollision() throws SQLException {
        var service = contributorService(() -> Map.of("trigger", "contributed"));

        service.record(entryWith(Map.of("trigger", "sql_review")));

        assertThat(objectMapper.readValue(insertedMetadataJson(), Map.class))
                .containsEntry("trigger", "sql_review");
    }

    @Test
    void throwingContributorStillWritesTheRowWithoutItsKeys() throws SQLException {
        var service = contributorService(
                () -> { throw new IllegalStateException("boom"); },
                () -> Map.of("api_key_id", "key-1"));

        var id = service.record(entryWith(Map.of("channel", "mcp")));

        assertThat(id).isNotNull();
        assertThat(objectMapper.readValue(insertedMetadataJson(), Map.class))
                .containsEntry("api_key_id", "key-1")
                .containsEntry("channel", "mcp");
    }

    @Test
    void nullContributionIsIgnored() throws SQLException {
        var service = contributorService(() -> null);

        service.record(entryWith(Map.of("channel", "mcp")));

        assertThat(objectMapper.readValue(insertedMetadataJson(), Map.class))
                .containsOnlyKeys("channel");
    }

    @Test
    void noContributorsLeavesEmptyMetadataAsEmptyObject() throws SQLException {
        service.record(entryWith(Map.of()));

        assertThat(insertedMetadataJson()).isEqualTo("{}");
    }

    @Test
    void recordReturnsGeneratedId() {
        var id = service.record(new AuditEntry(
                AuditAction.QUERY_SUBMITTED,
                AuditResourceType.QUERY_REQUEST,
                resourceId,
                organizationId,
                actorId,
                Map.of("foo", "bar"),
                "10.0.0.1",
                "Mozilla/5.0"));

        assertThat(id).isNotNull();
        verify(auditJdbcTemplate).update(any(PreparedStatementCreator.class));
    }

    @Test
    void recordAcquiresAdvisoryLockWithOrgIdBasedKey() {
        service.record(new AuditEntry(
                AuditAction.QUERY_SUBMITTED,
                AuditResourceType.QUERY_REQUEST,
                resourceId,
                organizationId,
                actorId,
                Map.of(),
                null,
                null));

        long expected = organizationId.getMostSignificantBits()
                ^ organizationId.getLeastSignificantBits();
        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        var argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(auditJdbcTemplate, atLeastOnce()).query(
                sqlCaptor.capture(),
                any(ResultSetExtractor.class),
                argsCaptor.capture());

        // First call must be the advisory lock, with the org-id-derived key.
        assertThat(sqlCaptor.getAllValues()).contains("SELECT pg_advisory_xact_lock(?)");
        assertThat(argsCaptor.getAllValues()).anySatisfy(args ->
                assertThat(args).containsExactly(expected));
    }

    @Test
    void recordReadsPreviousHashForOrganization() {
        service.record(new AuditEntry(
                AuditAction.QUERY_SUBMITTED,
                AuditResourceType.QUERY_REQUEST,
                resourceId,
                organizationId,
                actorId,
                Map.of(),
                null,
                null));

        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        var argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(auditJdbcTemplate, atLeastOnce()).query(
                sqlCaptor.capture(),
                any(ResultSetExtractor.class),
                argsCaptor.capture());

        assertThat(sqlCaptor.getAllValues()).anyMatch(sql ->
                sql.startsWith("SELECT current_hash FROM audit_log WHERE organization_id"));
        assertThat(argsCaptor.getAllValues()).anySatisfy(args ->
                assertThat(args).containsExactly(organizationId));
    }

    @Test
    void recordChainsToPriorRowHashWhenPresent() {
        var priorHash = new byte[32];
        java.util.Arrays.fill(priorHash, (byte) 0xAB);
        when(auditJdbcTemplate.query(
                eq("SELECT current_hash FROM audit_log WHERE organization_id = ? "
                        + "ORDER BY created_at DESC, id DESC LIMIT 1"),
                any(ResultSetExtractor.class),
                any(Object[].class)))
                .thenReturn(priorHash);

        var id = service.record(new AuditEntry(
                AuditAction.QUERY_APPROVED,
                AuditResourceType.QUERY_REQUEST,
                resourceId,
                organizationId,
                actorId,
                Map.of(),
                null,
                null));

        // Smoke test: the insert was issued. End-to-end hash chaining is covered by
        // AuditLogIntegrationTest against a real Postgres testcontainer.
        assertThat(id).isNotNull();
        verify(auditJdbcTemplate).update(any(PreparedStatementCreator.class));
    }

    @Test
    void queryRequiresOrganizationId() {
        assertThatThrownBy(() -> service.query(null, AuditLogQuery.empty(),
                com.bablsoft.accessflow.core.api.PageRequest.of(0, 20)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void queryReturnsMappedViews() {
        var entity = new AuditLogEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(organizationId);
        entity.setActorId(actorId);
        entity.setAction(AuditAction.QUERY_SUBMITTED.name());
        entity.setResourceType(AuditResourceType.QUERY_REQUEST.dbValue());
        entity.setResourceId(resourceId);
        entity.setMetadata("{\"foo\":\"bar\"}");
        entity.setCreatedAt(Instant.parse("2026-05-06T10:00:00Z"));
        var pageable = com.bablsoft.accessflow.core.api.PageRequest.of(0, 20);
        Page<AuditLogEntity> page = new PageImpl<>(java.util.List.of(entity),
                org.springframework.data.domain.PageRequest.of(0, 20), 1);
        when(repository.findAll(any(Specification.class), any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(page);

        var result = service.query(organizationId, AuditLogQuery.empty(), pageable);

        assertThat(result.totalElements()).isEqualTo(1);
        var view = result.content().get(0);
        assertThat(view.action()).isEqualTo(AuditAction.QUERY_SUBMITTED);
        assertThat(view.resourceType()).isEqualTo(AuditResourceType.QUERY_REQUEST);
        assertThat(view.metadata()).isInstanceOf(Map.class);
        assertThat(((Map<?, ?>) view.metadata()).get("foo")).isEqualTo("bar");
        verify(repository).findAll(any(Specification.class), any(org.springframework.data.domain.Pageable.class));
    }

    @Test
    void queryAddsIdAsTheTieBreakerToARequestedSort() {
        assertThat(sortPassedFor(SortOrder.desc("createdAt")))
                .isEqualTo(Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("id")));
    }

    @Test
    void queryLeavesTheOrderToTheSpecificationWhenNoSortIsRequested() {
        assertThat(sortPassedFor().isUnsorted()).isTrue();
    }

    private Sort sortPassedFor(SortOrder... sort) {
        when(repository.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(), org.springframework.data.domain.PageRequest.of(0, 20), 0));

        service.query(organizationId, AuditLogQuery.empty(), PageRequest.of(0, 20, sort));

        var pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(repository).findAll(any(Specification.class), pageable.capture());
        return pageable.getValue().getSort();
    }

    @Test
    void queryHandlesEmptyMetadataString() {
        var entity = new AuditLogEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(organizationId);
        entity.setAction(AuditAction.USER_LOGIN.name());
        entity.setResourceType(AuditResourceType.USER.dbValue());
        entity.setMetadata("");
        entity.setCreatedAt(Instant.now());
        var pageable = com.bablsoft.accessflow.core.api.PageRequest.of(0, 20);
        when(repository.findAll(any(Specification.class), any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new PageImpl<>(java.util.List.of(entity),
                        org.springframework.data.domain.PageRequest.of(0, 20), 1));

        var result = service.query(organizationId, null, pageable);

        assertThat(result.content().get(0).metadata()).isEqualTo(Map.of());
    }

    @Test
    void recordSerializesNullMetadataAsEmptyObject() {
        var metadata = new LinkedHashMap<String, Object>();
        var entry = new AuditEntry(
                AuditAction.USER_LOGIN,
                AuditResourceType.USER,
                actorId,
                organizationId,
                actorId,
                metadata,
                null,
                null);

        var id = service.record(entry);

        assertThat(id).isNotNull();
        verify(auditJdbcTemplate).update(any(PreparedStatementCreator.class));
    }

    @Test
    void verifyRequiresOrganizationId() {
        assertThatThrownBy(() -> service.verify(null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // --- All-organizations verification sweep (AF-458) ---

    @Test
    void verifyAllOrganizationsReturnsEmptyWhenNoAuditRows() {
        when(repository.findDistinctOrganizationIds()).thenReturn(java.util.List.of());

        assertThat(service.verifyAllOrganizations()).isEmpty();
    }

    @Test
    void verifyAllOrganizationsReportsPerOrgOutcome() {
        var intactOrg = UUID.randomUUID();
        var tamperedOrg = UUID.randomUUID();
        when(repository.findDistinctOrganizationIds())
                .thenReturn(java.util.List.of(intactOrg, tamperedOrg));

        var intactAnchor = chainRow(intactOrg, null);
        var intactNext = chainRow(intactOrg, intactAnchor.getCurrentHash());
        var tamperedAnchor = chainRow(tamperedOrg, null);
        tamperedAnchor.setMetadata("{\"tampered\":true}"); // stored hash no longer matches content
        when(repository.findForVerification(any(Specification.class)))
                .thenReturn(java.util.List.of(intactAnchor, intactNext))
                .thenReturn(java.util.List.of(tamperedAnchor));

        var summaries = service.verifyAllOrganizations();

        assertThat(summaries).hasSize(2);
        assertThat(summaries.get(0).organizationId()).isEqualTo(intactOrg);
        assertThat(summaries.get(0).result().ok()).isTrue();
        assertThat(summaries.get(0).result().rowsChecked()).isEqualTo(2);
        assertThat(summaries.get(1).organizationId()).isEqualTo(tamperedOrg);
        assertThat(summaries.get(1).result().ok()).isFalse();
        assertThat(summaries.get(1).result().firstBadReason())
                .isEqualTo(DefaultAuditLogService.REASON_CURRENT_HASH_MISMATCH);
        assertThat(summaries.get(1).result().firstBadRowId()).isEqualTo(tamperedAnchor.getId());
    }

    // A row written before record() spelled addresses the way PostgreSQL prints them carries the
    // hash of the request's text, and an IPv6 client connected directly arrived as 0:0:0:0:0:0:0:1.
    @Test
    void verifyAcceptsRowsHashedWithTheSpellingAnIpv6PeerArrivedIn() {
        var anchor = earlierRow(null, "0:0:0:0:0:0:0:1", "::1");
        var next = earlierRow(anchor.getCurrentHash(), "2001:db8:0:0:0:0:0:1", "2001:db8::1");
        var last = chainRow(organizationId, next.getCurrentHash());
        when(repository.findForVerification(any(Specification.class))).thenReturn(List.of(anchor, next, last));

        var result = service.verify(organizationId, null, null);

        assertThat(result.firstBadReason()).isNull();
        assertThat(result.ok()).isTrue();
        assertThat(result.rowsChecked()).isEqualTo(3);
    }

    @Test
    void verifyReportsAnEarlierRowThatNowHoldsAnotherAddress() {
        var anchor = chainRow(organizationId, null);
        var changed = earlierRow(anchor.getCurrentHash(), "2001:db8:0:0:0:0:0:1", "2001:db8::2");
        var last = chainRow(organizationId, changed.getCurrentHash());
        when(repository.findForVerification(any(Specification.class))).thenReturn(List.of(anchor, changed, last));

        var result = service.verify(organizationId, null, null);

        assertThat(result.ok()).isFalse();
        assertThat(result.firstBadRowId()).isEqualTo(changed.getId());
        assertThat(result.firstBadReason()).isEqualTo(DefaultAuditLogService.REASON_CURRENT_HASH_MISMATCH);
        assertThat(result.rowsChecked()).isEqualTo(1);
    }

    @Test
    void verifyReportsAnEarlierAnchorRowThatNowHoldsAnotherAddress() {
        var changed = earlierRow(null, "0:0:0:0:0:0:0:1", "::2");
        when(repository.findForVerification(any(Specification.class))).thenReturn(List.of(changed));

        var result = service.verify(organizationId, null, null);

        assertThat(result.ok()).isFalse();
        assertThat(result.firstBadRowId()).isEqualTo(changed.getId());
        assertThat(result.firstBadReason()).isEqualTo(DefaultAuditLogService.REASON_CURRENT_HASH_MISMATCH);
        assertThat(result.rowsChecked()).isZero();
    }

    // inet holds a netmask that the address is read without; the row brings its length along.
    @Test
    void verifyReportsARowWhoseAddressCarriesANetmask() {
        var anchor = chainRow(organizationId, null);
        var netmasked = chainRow(organizationId, anchor.getCurrentHash());
        netmasked.setIpAddress("10.0.0.1");
        netmasked.setCurrentHash(hasher.hash(netmasked, anchor.getCurrentHash()));
        netmasked.setIpMaskLength(8);
        var last = chainRow(organizationId, netmasked.getCurrentHash());
        when(repository.findForVerification(any(Specification.class))).thenReturn(List.of(anchor, netmasked, last));

        var result = service.verify(organizationId, null, null);

        assertThat(result.ok()).isFalse();
        assertThat(result.firstBadRowId()).isEqualTo(netmasked.getId());
        assertThat(result.firstBadReason()).isEqualTo(DefaultAuditLogService.REASON_CURRENT_HASH_MISMATCH);
        assertThat(result.rowsChecked()).isEqualTo(1);
    }

    @Test
    void verifyReportsTheFirstRowOfTheChainWhenItsAddressCarriesANetmask() {
        var anchor = chainRow(organizationId, null);
        anchor.setIpAddress("2001:db8::1");
        anchor.setCurrentHash(hasher.hash(anchor, null));
        var next = chainRow(organizationId, anchor.getCurrentHash());
        anchor.setIpMaskLength(64);
        when(repository.findForVerification(any(Specification.class))).thenReturn(List.of(anchor, next));

        var result = service.verify(organizationId, null, null);

        assertThat(result.ok()).isFalse();
        assertThat(result.firstBadRowId()).isEqualTo(anchor.getId());
        assertThat(result.firstBadReason()).isEqualTo(DefaultAuditLogService.REASON_CURRENT_HASH_MISMATCH);
        assertThat(result.rowsChecked()).isZero();
    }

    @Test
    void verifyAcceptsHostAddressesReadWithTheirFullMaskLength() {
        var anchor = chainRow(organizationId, null);
        anchor.setIpAddress("10.0.0.1");
        anchor.setCurrentHash(hasher.hash(anchor, null));
        anchor.setIpMaskLength(32);
        var next = chainRow(organizationId, anchor.getCurrentHash());
        next.setIpAddress("2001:db8::1");
        next.setCurrentHash(hasher.hash(next, anchor.getCurrentHash()));
        next.setIpMaskLength(128);
        when(repository.findForVerification(any(Specification.class))).thenReturn(List.of(anchor, next));

        var result = service.verify(organizationId, null, null);

        assertThat(result.firstBadReason()).isNull();
        assertThat(result.ok()).isTrue();
        assertThat(result.rowsChecked()).isEqualTo(2);
    }

    // Under row-level security a policy decides which rows each statement is shown.
    @Test
    void verifyNamesNoRowWhenRowLevelSecurityIsSwitchedOn() {
        var anchor = chainRow(organizationId, null);
        var next = chainRow(organizationId, anchor.getCurrentHash());
        when(repository.findForVerification(any(Specification.class))).thenReturn(List.of(anchor, next));
        when(repository.isRowSecurityEnabled()).thenReturn(true);

        var result = service.verify(organizationId, null, null);

        assertThat(result.ok()).isFalse();
        assertThat(result.firstBadReason()).isEqualTo(DefaultAuditLogService.REASON_ROW_SECURITY_ENABLED);
        assertThat(result.firstBadRowId()).isNull();
        assertThat(result.firstBadCreatedAt()).isNull();
        assertThat(result.rowsChecked()).isZero();
    }

    @Test
    void verifyNamesNoRowWhenRowLevelSecurityShowsItNothing() {
        when(repository.findForVerification(any(Specification.class))).thenReturn(List.of());
        when(repository.isRowSecurityEnabled()).thenReturn(true);

        var result = service.verify(organizationId, null, null);

        assertThat(result.ok()).isFalse();
        assertThat(result.firstBadReason()).isEqualTo(DefaultAuditLogService.REASON_ROW_SECURITY_ENABLED);
    }

    // The read's lock on the table is what keeps it from being switched off before the question.
    @Test
    void verifyAsksAboutRowLevelSecurityAfterReadingTheRows() {
        when(repository.findForVerification(any(Specification.class))).thenReturn(List.of());

        service.verify(organizationId, null, null);

        var order = inOrder(repository);
        order.verify(repository).findForVerification(any(Specification.class));
        order.verify(repository).isRowSecurityEnabled();
    }

    // The sweep learns which organizations exist from the same table: under a policy the list may be
    // short, or empty, and an empty list reads as "no audit rows".
    @Test
    void verifyAllOrganizationsRefusesATableWithRowLevelSecuritySwitchedOn() {
        when(repository.findDistinctOrganizationIds()).thenReturn(List.of());
        when(repository.isRowSecurityEnabled()).thenReturn(true);

        assertThatThrownBy(() -> service.verifyAllOrganizations())
                .isInstanceOf(AuditChainUnverifiableException.class)
                .hasMessageContaining("audit_log");

        var order = inOrder(repository);
        order.verify(repository).findDistinctOrganizationIds();
        order.verify(repository).isRowSecurityEnabled();
    }

    @Test
    void verifyAllOrganizationsRefusesItForTheOrganizationsItWasShownToo() {
        when(repository.findDistinctOrganizationIds()).thenReturn(List.of(UUID.randomUUID(), UUID.randomUUID()));
        when(repository.isRowSecurityEnabled()).thenReturn(true);

        assertThatThrownBy(() -> service.verifyAllOrganizations())
                .isInstanceOf(AuditChainUnverifiableException.class);
    }

    // The question comes after the read, and only inside one transaction does the read's lock on the
    // table still hold when it is asked.
    @Test
    void bothVerificationsRunInATransaction() throws NoSuchMethodException {
        assertThat(DefaultAuditLogService.class.getMethod("verify", UUID.class, Instant.class, Instant.class)
                .isAnnotationPresent(Transactional.class)).isTrue();
        assertThat(DefaultAuditLogService.class.getMethod("verifyAllOrganizations")
                .isAnnotationPresent(Transactional.class)).isTrue();
    }

    /** A row hashed over {@code hashedOver}, the request's text, and read back as {@code readBack}. */
    private AuditLogEntity earlierRow(byte[] previousHash, String hashedOver, String readBack) {
        var row = chainRow(organizationId, previousHash);
        row.setIpAddress(hashedOver);
        row.setCurrentHash(hasher.hash(row, previousHash));
        row.setIpAddress(readBack);
        return row;
    }

    private AuditLogEntity chainRow(UUID orgId, byte[] previousHash) {
        var row = new AuditLogEntity();
        row.setId(UUID.randomUUID());
        row.setOrganizationId(orgId);
        row.setActorId(actorId);
        row.setAction(AuditAction.USER_LOGIN.name());
        row.setResourceType(AuditResourceType.USER.dbValue());
        row.setMetadata("{}");
        row.setCreatedAt(Instant.parse("2026-01-01T00:00:00Z"));
        row.setPreviousHash(previousHash);
        row.setCurrentHash(hasher.hash(row, previousHash));
        return row;
    }

    @SuppressWarnings("unused")
    private static long unusedLong() { return anyLong(); }

    @Test
    void recordNamesTheTableWithTheSchemaTheAuditTableGives() {
        when(auditTable.qualifiedName()).thenReturn("\"public\".audit_log");

        service.record(new AuditEntry(AuditAction.USER_LOGIN, AuditResourceType.USER, null,
                organizationId, null, Map.of(), null, null));

        verify(auditJdbcTemplate).query(
                eq("SELECT current_hash FROM \"public\".audit_log WHERE organization_id = ? "
                        + "ORDER BY created_at DESC, id DESC LIMIT 1"),
                any(ResultSetExtractor.class), any(Object[].class));
    }

    @Test
    void verifyDoesNotVouchForRowsReadFromAnotherRelation() {
        when(repository.findForVerification(any())).thenReturn(List.of());
        when(repository.findReadRelationOid()).thenReturn(42L);
        when(auditTable.is(42L)).thenReturn(false);

        var result = service.verify(organizationId, null, null);

        assertThat(result.ok()).isFalse();
        assertThat(result.firstBadReason()).isEqualTo("not_the_audit_table");
        assertThat(result.firstBadRowId()).isNull();
        assertThat(result.rowsChecked()).isZero();
    }

    @Test
    void theSweepFailsWhenTheNameLeadsToAnotherRelation() {
        when(repository.findDistinctOrganizationIds()).thenReturn(List.of(organizationId));
        when(repository.findReadRelationOid()).thenReturn(42L);
        when(auditTable.is(42L)).thenReturn(false);

        assertThatThrownBy(service::verifyAllOrganizations)
                .isInstanceOf(AuditChainUnverifiableException.class);
    }

    // The name can lead elsewhere between two statements; each row says where it came from.
    @Test
    void verifyDoesNotVouchForARowThatCameFromAnotherRelation() {
        var row = new AuditLogEntity();
        row.setTableOid(99L);
        when(repository.findForVerification(any())).thenReturn(List.of(row));
        when(auditTable.is(99L)).thenReturn(false);

        var result = service.verify(organizationId, null, null);

        assertThat(result.ok()).isFalse();
        assertThat(result.firstBadReason()).isEqualTo("not_the_audit_table");
        assertThat(result.rowsChecked()).isZero();
    }
}
