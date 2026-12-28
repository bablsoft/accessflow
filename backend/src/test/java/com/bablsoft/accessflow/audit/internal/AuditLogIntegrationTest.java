package com.bablsoft.accessflow.audit.internal;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditChainUnverifiableException;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogQuery;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.audit.internal.persistence.entity.AuditLogEntity;
import com.bablsoft.accessflow.audit.internal.persistence.repo.AuditLogRepository;
import com.bablsoft.accessflow.core.api.AiProviderType;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.events.AiAnalysisCompletedEvent;
import com.bablsoft.accessflow.core.events.AiAnalysisFailedEvent;
import com.bablsoft.accessflow.core.events.QueryReadyForReviewEvent;
import com.bablsoft.accessflow.core.internal.persistence.entity.AiAnalysisEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.QueryRequestEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.AiAnalysisRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.QueryRequestRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.security.api.ApiKeyAuthentication;
import com.bablsoft.accessflow.security.api.JwtClaims;
import com.bablsoft.accessflow.serviceaccounts.internal.web.ApiKeyRequestFilter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.SortOrder;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class AuditLogIntegrationTest {

    @Autowired ApplicationEventPublisher eventPublisher;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired AuditLogService auditLogService;
    @Autowired AuditLogCsvService auditLogCsvService;
    @Autowired AuditLogRepository auditLogRepository;
    @Autowired AuditChainHasher hasher;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired QueryRequestRepository queryRequestRepository;
    @Autowired AiAnalysisRepository aiAnalysisRepository;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired JdbcTemplate jdbcTemplate;

    private UUID organizationId;
    private UUID submitterId;
    private UUID queryRequestId;

    @BeforeEach
    void setUp() {
        cleanup();
        var org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Org");
        org.setSlug("org-" + UUID.randomUUID());
        organizationRepository.save(org);
        organizationId = org.getId();

        var submitter = new UserEntity();
        submitter.setId(UUID.randomUUID());
        submitter.setEmail("alice@example.com");
        submitter.setDisplayName("Alice");
        submitter.setPasswordHash("h");
        submitter.setRole(UserRoleType.ANALYST);
        submitter.setAuthProvider(AuthProviderType.LOCAL);
        submitter.setActive(true);
        submitter.setOrganization(org);
        userRepository.save(submitter);
        submitterId = submitter.getId();

        var ds = new DatasourceEntity();
        ds.setId(UUID.randomUUID());
        ds.setOrganization(org);
        ds.setName("DS");
        ds.setDbType(DbType.POSTGRESQL);
        ds.setHost("nope.invalid");
        ds.setPort(65000);
        ds.setDatabaseName("db");
        ds.setUsername("u");
        ds.setPasswordEncrypted(encryptionService.encrypt("p"));
        ds.setSslMode(SslMode.DISABLE);
        ds.setConnectionPoolSize(2);
        ds.setMaxRowsPerQuery(1000);
        ds.setRequireReviewReads(false);
        ds.setRequireReviewWrites(false);
        ds.setAiAnalysisEnabled(true);
        ds.setActive(true);
        datasourceRepository.save(ds);

        var query = new QueryRequestEntity();
        query.setId(UUID.randomUUID());
        query.setDatasource(ds);
        query.setSubmittedBy(submitter);
        query.setSqlText("SELECT 1");
        query.setQueryType(QueryType.SELECT);
        query.setStatus(QueryStatus.PENDING_REVIEW);
        queryRequestRepository.save(query);
        queryRequestId = query.getId();
    }

    @AfterEach
    void cleanup() {
        jdbcTemplate.update("DELETE FROM audit_log");
        jdbcTemplate.update("UPDATE query_requests SET ai_analysis_id = NULL");
        aiAnalysisRepository.deleteAll();
        queryRequestRepository.deleteAll();
        datasourceRepository.deleteAll();
        userRepository.deleteAll();
        organizationRepository.deleteAll();
    }

    @Test
    void recordPersistsToAuditLog() {
        auditLogService.record(new AuditEntry(
                AuditAction.USER_LOGIN,
                AuditResourceType.USER,
                submitterId,
                organizationId,
                submitterId,
                Map.of("email", "alice@example.com"),
                "127.0.0.1",
                "ua/1"));

        var rows = jdbcTemplate.queryForList(
                "SELECT action, host(ip_address) AS ip_address, user_agent FROM audit_log WHERE actor_id = ?",
                submitterId);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("action")).isEqualTo("USER_LOGIN");
        assertThat(rows.get(0).get("ip_address")).isEqualTo("127.0.0.1");
        assertThat(rows.get(0).get("user_agent")).isEqualTo("ua/1");
    }

    // ip_address is an inet column: a value that is not an address must cost the row its
    // address, never the row.
    @Test
    void recordWritesTheRowWithoutAnAddressWhenTheIpIsNotOne() {
        auditLogService.record(new AuditEntry(
                AuditAction.USER_LOGIN_FAILED,
                AuditResourceType.USER,
                submitterId,
                organizationId,
                null,
                Map.of("email", "alice@example.com"),
                "not-an-address",
                "ua/1"));

        var rows = jdbcTemplate.queryForList(
                "SELECT action, ip_address, user_agent FROM audit_log WHERE organization_id = ?",
                organizationId);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("action")).isEqualTo("USER_LOGIN_FAILED");
        assertThat(rows.get(0).get("ip_address")).isNull();
        assertThat(rows.get(0).get("user_agent")).isEqualTo("ua/1");
        assertThat(auditLogService.verify(organizationId, null, null).ok()).isTrue();
    }

    // PostgreSQL stores one form of an address and returns that, so that form is the text the hash
    // has to cover.
    @Test
    void recordStoresAnAddressInTheFormTheChainIsVerifiedWith() {
        for (var written : List.of("2001:DB8:0:0:0:0:0:1", "0:0:0:0:0:0:0:1", "::FFFF:203.0.113.5",
                "fe80:0:0:0:0:0:0:1%en0")) {
            auditLogService.record(new AuditEntry(
                    AuditAction.USER_LOGIN,
                    AuditResourceType.USER,
                    submitterId,
                    organizationId,
                    submitterId,
                    Map.of(),
                    written,
                    null));
        }

        var stored = jdbcTemplate.queryForList(
                "SELECT host(ip_address) FROM audit_log WHERE organization_id = ? ORDER BY created_at, id",
                String.class, organizationId);
        assertThat(stored).containsExactly("2001:db8::1", "::1", "::ffff:203.0.113.5", "fe80::1");
        var result = auditLogService.verify(organizationId, null, null);
        assertThat(result.firstBadReason()).isNull();
        assertThat(result.ok()).isTrue();
        assertThat(result.rowsChecked()).isEqualTo(4);
    }

    // metadata is jsonb and user_agent is text: neither can hold U+0000, and PostgreSQL refuses
    // the whole insert. A NUL must cost the row that character, never the row.
    @Test
    void recordWritesTheRowWhenMetadataHoldsANul() {
        auditLogService.record(new AuditEntry(
                AuditAction.ACCESS_SIMULATION_RUN,
                AuditResourceType.DATASOURCE,
                null,
                organizationId,
                submitterId,
                Map.of("table", "public.orders\0",
                        "nested", Map.of("ke\0y", List.of("a\0b", "\0"))),
                "127.0.0.1",
                "ua/1"));

        assertThat(storedMetadata()).singleElement().satisfies(metadata -> {
            assertThat(metadata).containsEntry("table", "public.orders\uFFFD");
            assertThat(metadata.get("nested")).isEqualTo(Map.of("ke\uFFFDy", List.of("a\uFFFDb", "\uFFFD")));
        });
        assertChainVerifies(1);
    }

    @Test
    void recordWritesTheRowWhenTheUserAgentHoldsANul() {
        auditLogService.record(new AuditEntry(
                AuditAction.USER_LOGIN,
                AuditResourceType.USER,
                submitterId,
                organizationId,
                submitterId,
                Map.of(),
                "127.0.0.1",
                "curl\0/8"));

        assertThat(jdbcTemplate.queryForList(
                "SELECT user_agent FROM audit_log WHERE organization_id = ?", String.class, organizationId))
                .containsExactly("curl\uFFFD/8");
        assertChainVerifies(1);
    }

    // A surrogate without its partner is no character, and the JDBC driver writes '?' for one in
    // any column. The row is hashed with that '?' already in its place. In a member name that is
    // what makes it verify: names are sorted before they are hashed, and '?' sorts elsewhere.
    @Test
    void recordWritesAVerifiableRowWhenItsTextHoldsAnUnpairedSurrogate() {
        auditLogService.record(new AuditEntry(
                AuditAction.ACCESS_SIMULATION_RUN,
                AuditResourceType.DATASOURCE,
                null,
                organizationId,
                submitterId,
                Map.of("\uD800", "name", "value", "a\uD800b\uDC00c", "row_count", 3, "capability", "READ"),
                null,
                "curl\uDC00/8"));

        assertThat(storedMetadata()).singleElement().satisfies(metadata -> assertThat(metadata)
                .containsEntry("?", "name")
                .containsEntry("value", "a?b?c")
                .containsEntry("row_count", 3));
        assertThat(jdbcTemplate.queryForList(
                "SELECT user_agent FROM audit_log WHERE organization_id = ?", String.class, organizationId))
                .containsExactly("curl?/8");
        // The same text through any other statement: what an audited object's own row would hold.
        assertThat(jdbcTemplate.queryForObject("SELECT ?::text", String.class, "a\uD800b\uDC00c"))
                .isEqualTo("a?b?c");
        assertChainVerifies(1);
    }

    // Two member names that become one once they have been replaced in: jsonb keeps the later of
    // them, and so does the reading the hash is taken over.
    @Test
    void recordWritesAVerifiableRowWhenReplacingMakesTwoMemberNamesEqual() {
        for (var names : List.of(List.of("k\0", "k\uFFFD"), List.of("k\uD800", "k?"),
                List.of("k\uD800", "k\uDC00"))) {
            auditLogService.record(new AuditEntry(
                    AuditAction.ACCESS_SIMULATION_RUN,
                    AuditResourceType.DATASOURCE,
                    null,
                    organizationId,
                    submitterId,
                    Map.of(names.get(0), "one", names.get(1), "other"),
                    null,
                    null));
        }

        assertThat(storedMetadata()).extracting(Map::keySet)
                .containsExactlyInAnyOrder(Set.of("k\uFFFD"), Set.of("k?"), Set.of("k?"));
        assertChainVerifies(3);
    }

    // Every other character a request can put in a string is stored as it came.
    @Test
    void recordKeepsEveryOtherCharacterAsItCame() {
        var text = "\u0001\t\n\u001f \"quoted\" back\\slash \\u0000 \u007f\u0085\u00a0\u2028\uFFFD\uFFFF "
                + "\uD83D\uDE00";
        auditLogService.record(new AuditEntry(
                AuditAction.ACCESS_SIMULATION_RUN,
                AuditResourceType.DATASOURCE,
                null,
                organizationId,
                submitterId,
                Map.of("text", text, text, "name"),
                null,
                text));

        assertThat(storedMetadata()).singleElement().satisfies(metadata -> assertThat(metadata)
                .containsEntry("text", text)
                .containsEntry(text, "name"));
        assertThat(jdbcTemplate.queryForList(
                "SELECT user_agent FROM audit_log WHERE organization_id = ?", String.class, organizationId))
                .containsExactly(text);
        assertChainVerifies(1);
    }

    // A system row carries text from outside as well: here what an AI provider said when it failed.
    @Test
    void aSystemRowIsWrittenWhenTextFromOutsideHoldsANul() {
        new TransactionTemplate(transactionManager).executeWithoutResult(s ->
                eventPublisher.publishEvent(new AiAnalysisFailedEvent(queryRequestId, "provider said\0")));

        Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            var rows = auditLogService.query(organizationId,
                    new AuditLogQuery(null, AuditAction.QUERY_AI_FAILED, null, queryRequestId,
                            null, null),
                    PageRequest.of(0, 20));
            assertThat(rows.totalElements()).isEqualTo(1);
            assertThat(rows.content().get(0).metadata()).containsEntry("reason", "provider said\uFFFD");
        });
        assertThat(auditLogService.verify(organizationId, null, null).ok()).isTrue();
        assertEveryRowIsHashedAsStored();
    }

    private List<Map<String, Object>> storedMetadata() {
        return auditLogService.query(organizationId, AuditLogQuery.empty(), PageRequest.of(0, 20))
                .content().stream().map(row -> row.metadata()).toList();
    }

    private void assertChainVerifies(long rows) {
        var result = auditLogService.verify(organizationId, null, null);
        assertThat(result.firstBadReason()).isNull();
        assertThat(result.ok()).isTrue();
        assertThat(result.rowsChecked()).isEqualTo(rows);
        assertThat(storedRows()).hasSize((int) rows);
        assertEveryRowIsHashedAsStored();
    }

    // verify() also accepts one earlier spelling of an IPv6 address, so each hash is held to its
    // row exactly as the row is read back.
    private void assertEveryRowIsHashedAsStored() {
        assertThat(storedRows()).isNotEmpty()
                .allSatisfy(row -> assertThat(hasher.hash(row, row.getPreviousHash()))
                        .isEqualTo(row.getCurrentHash()));
    }

    private List<AuditLogEntity> storedRows() {
        return auditLogRepository.findAll(
                (root, query, builder) -> builder.equal(root.get("organizationId"), organizationId));
    }

    @Test
    void aiCompletedListenerWritesQueryAiAnalyzedRow() {
        // The AI module persists the AiAnalysisEntity; we need it to exist for the event.
        var ai = new AiAnalysisEntity();
        ai.setId(UUID.randomUUID());
        ai.setQueryRequest(queryRequestRepository.findById(queryRequestId).orElseThrow());
        ai.setAiProvider(AiProviderType.ANTHROPIC);
        ai.setAiModel("claude-test");
        ai.setRiskLevel(RiskLevel.HIGH);
        ai.setRiskScore(80);
        ai.setSummary("test");
        aiAnalysisRepository.save(ai);

        new TransactionTemplate(transactionManager).executeWithoutResult(s ->
                eventPublisher.publishEvent(new AiAnalysisCompletedEvent(
                        queryRequestId, ai.getId(), RiskLevel.HIGH)));

        Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            var rows = auditLogService.query(organizationId,
                    new AuditLogQuery(null, AuditAction.QUERY_AI_ANALYZED, null, queryRequestId,
                            null, null),
                    PageRequest.of(0, 20));
            assertThat(rows.totalElements()).isEqualTo(1);
            var view = rows.content().get(0);
            assertThat(view.actorId()).isNull();
            assertThat(view.metadata()).containsEntry("risk_level", "HIGH");
        });
    }

    @Test
    void aiFailedListenerWritesQueryAiFailedRow() {
        new TransactionTemplate(transactionManager).executeWithoutResult(s ->
                eventPublisher.publishEvent(new AiAnalysisFailedEvent(queryRequestId, "boom")));

        Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            var rows = auditLogService.query(organizationId,
                    new AuditLogQuery(null, AuditAction.QUERY_AI_FAILED, null, queryRequestId,
                            null, null),
                    PageRequest.of(0, 20));
            assertThat(rows.totalElements()).isEqualTo(1);
            assertThat(rows.content().get(0).metadata()).containsEntry("reason", "boom");
        });
    }

    @Test
    void readyForReviewListenerWritesAuditRow() {
        new TransactionTemplate(transactionManager).executeWithoutResult(s ->
                eventPublisher.publishEvent(new QueryReadyForReviewEvent(queryRequestId)));

        Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            var rows = auditLogService.query(organizationId,
                    new AuditLogQuery(null, AuditAction.QUERY_REVIEW_REQUESTED, null,
                            queryRequestId, null, null),
                    PageRequest.of(0, 20));
            assertThat(rows.totalElements()).isEqualTo(1);
        });
    }

    @Test
    void queryScopesByOrganizationId() {
        auditLogService.record(new AuditEntry(
                AuditAction.QUERY_SUBMITTED,
                AuditResourceType.QUERY_REQUEST,
                queryRequestId,
                organizationId,
                submitterId,
                Map.of(),
                null,
                null));

        var otherOrg = UUID.randomUUID();
        var rows = auditLogService.query(otherOrg, AuditLogQuery.empty(), PageRequest.of(0, 20));
        assertThat(rows.totalElements()).isZero();

        var ours = auditLogService.query(organizationId, AuditLogQuery.empty(), PageRequest.of(0, 20));
        assertThat(ours.totalElements()).isEqualTo(1);
    }

    @Test
    void rowsRecordedAtTheSameInstantKeepOneOrderAcrossPagesAndInTheCsvExport() {
        var resourceIdById = new TreeMap<UUID, UUID>(Comparator.comparing(UUID::toString));
        for (int i = 0; i < 9; i++) {
            var resourceId = UUID.randomUUID();
            resourceIdById.put(auditLogService.record(new AuditEntry(AuditAction.QUERY_SUBMITTED,
                    AuditResourceType.QUERY_REQUEST, resourceId, organizationId, submitterId, Map.of(),
                    null, null)), resourceId);
        }
        jdbcTemplate.update("UPDATE audit_log SET created_at = ?",
                Timestamp.from(Instant.parse("2026-01-02T00:00:00Z")));

        // GET /admin/audit-log always asks for a sort: createdAt,desc unless the client sends one.
        var paged = new ArrayList<UUID>();
        for (int page = 0; page < 5; page++) {
            auditLogService.query(organizationId, AuditLogQuery.empty(),
                    PageRequest.of(page, 2, SortOrder.desc("createdAt"))).content()
                    .forEach(row -> paged.add(row.id()));
        }
        var csv = new ByteArrayOutputStream();
        auditLogCsvService.streamCsv(organizationId, AuditLogQuery.empty(), csv);

        assertThat(paged).containsExactlyElementsOf(resourceIdById.keySet());
        assertThat(csv.toString(StandardCharsets.UTF_8).lines().skip(1).map(line -> line.split(",")[5]))
                .containsExactlyElementsOf(resourceIdById.values().stream().map(UUID::toString).toList());
    }

    /** #875: the on-behalf-of filter runs against the JSONB metadata on a real Postgres. */
    @Test
    void queryFiltersByOnBehalfOfUserIdInsideTheMetadata() {
        var principal = UUID.randomUUID();
        auditLogService.record(new AuditEntry(AuditAction.QUERY_SUBMITTED, AuditResourceType.QUERY_REQUEST,
                queryRequestId, organizationId, submitterId,
                Map.of("on_behalf_of_user_id", principal.toString(), "service_account", true), null, null));
        auditLogService.record(new AuditEntry(AuditAction.QUERY_SUBMITTED, AuditResourceType.QUERY_REQUEST,
                UUID.randomUUID(), organizationId, submitterId,
                Map.of("on_behalf_of_user_id", UUID.randomUUID().toString()), null, null));
        auditLogService.record(new AuditEntry(AuditAction.QUERY_SUBMITTED, AuditResourceType.QUERY_REQUEST,
                UUID.randomUUID(), organizationId, submitterId, Map.of(), null, null));

        var filtered = auditLogService.query(organizationId,
                new AuditLogQuery(null, null, null, null, null, null, principal), PageRequest.of(0, 20));

        assertThat(filtered.totalElements()).isEqualTo(1);
        assertThat(filtered.content().get(0).resourceId()).isEqualTo(queryRequestId);
        assertThat(filtered.content().get(0).metadata()).containsEntry("on_behalf_of_user_id", principal.toString());

        var unfiltered = auditLogService.query(organizationId, AuditLogQuery.empty(), PageRequest.of(0, 20));
        assertThat(unfiltered.totalElements()).isEqualTo(3);
    }

    /**
     * #874: rows written before, during and after a request-scoped provenance contribution still
     * form one valid chain — the contributed keys are hashed like explicit ones, and rows written
     * off the request thread are untouched. This is what keeps
     * {@code ACCESSFLOW_AUDIT_VERIFY_CHAIN_ON_STARTUP} green on an existing deployment.
     */
    @Test
    void chainStaysValidAcrossRowsWrittenWithAndWithoutTheProvenanceContributor() {
        var alice = UUID.randomUUID();
        var apiKeyId = UUID.randomUUID();
        record(0);
        record(1);

        // The real ServiceAccountProvenanceContributor reads the request attribute and the
        // security context — populate both on the test thread, as the filter would.
        var request = new MockHttpServletRequest();
        request.setAttribute(ApiKeyRequestFilter.ON_BEHALF_OF_ATTRIBUTE, alice);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        SecurityContextHolder.getContext().setAuthentication(new StubApiKeyToken(
                JwtClaims.forSystemRole(submitterId, "bot@example.com", UserRoleType.READONLY, organizationId),
                apiKeyId));
        try {
            record(2);
            record(3);
        } finally {
            RequestContextHolder.resetRequestAttributes();
            SecurityContextHolder.clearContext();
        }
        record(4);

        var result = auditLogService.verify(organizationId, null, null);
        assertThat(result.ok()).isTrue();
        assertThat(result.rowsChecked()).isEqualTo(5);

        var rows = auditLogService.query(organizationId, AuditLogQuery.empty(), PageRequest.of(0, 10))
                .content().stream()
                .sorted(java.util.Comparator.comparing(row -> (Integer) row.metadata().get("i")))
                .toList();
        assertThat(rows).hasSize(5);
        for (var row : rows) {
            var i = (Integer) row.metadata().get("i");
            if (i == 2 || i == 3) {
                assertThat(row.metadata())
                        .containsEntry("on_behalf_of_user_id", alice.toString())
                        .containsEntry("api_key_id", apiKeyId.toString())
                        .containsEntry("service_account", false);
            } else {
                assertThat(row.metadata()).doesNotContainKeys("on_behalf_of_user_id", "api_key_id",
                        "service_account");
            }
        }
    }

    private void record(int i) {
        auditLogService.record(new AuditEntry(
                AuditAction.QUERY_SUBMITTED,
                AuditResourceType.QUERY_REQUEST,
                queryRequestId,
                organizationId,
                submitterId,
                Map.of("i", i),
                "10.0.0.1",
                "ua"));
    }

    /** The real token is package-private in {@code security}; the marker interface is the contract. */
    private static final class StubApiKeyToken extends AbstractAuthenticationToken implements ApiKeyAuthentication {
        private final JwtClaims principal;
        private final UUID apiKeyId;

        StubApiKeyToken(JwtClaims principal, UUID apiKeyId) {
            super(List.of());
            this.principal = principal;
            this.apiKeyId = apiKeyId;
            setAuthenticated(true);
        }

        @Override
        public UUID apiKeyId() {
            return apiKeyId;
        }

        @Override
        public Object getCredentials() {
            return null;
        }

        @Override
        public Object getPrincipal() {
            return principal;
        }
    }

    @Test
    void verifyReturnsOkForUntamperedChain() {
        for (int i = 0; i < 5; i++) {
            auditLogService.record(new AuditEntry(
                    AuditAction.QUERY_SUBMITTED,
                    AuditResourceType.QUERY_REQUEST,
                    queryRequestId,
                    organizationId,
                    submitterId,
                    Map.of("i", i),
                    "10.0.0.1",
                    "ua"));
        }

        var result = auditLogService.verify(organizationId, null, null);

        assertThat(result.ok()).isTrue();
        assertThat(result.rowsChecked()).isEqualTo(5);
        assertThat(result.firstBadRowId()).isNull();
    }

    @Test
    void verifyReturnsOkForChainWrittenConcurrently() throws Exception {
        // Regression: record() used to capture created_at BEFORE acquiring the per-org
        // advisory lock, so concurrent writers could commit in lock order but with
        // inverted timestamps — forking the (created_at, id)-ordered chain and making
        // verify() report previous_hash_mismatch.
        var executor = java.util.concurrent.Executors.newFixedThreadPool(8);
        try {
            var futures = new java.util.ArrayList<java.util.concurrent.Future<?>>();
            for (int i = 0; i < 40; i++) {
                final int n = i;
                futures.add(executor.submit(() -> auditLogService.record(new AuditEntry(
                        AuditAction.QUERY_SUBMITTED,
                        AuditResourceType.QUERY_REQUEST,
                        queryRequestId,
                        organizationId,
                        submitterId,
                        Map.of("i", n),
                        "10.0.0.1",
                        "ua"))));
            }
            for (var f : futures) {
                f.get();
            }
        } finally {
            executor.shutdown();
        }

        var result = auditLogService.verify(organizationId, null, null);

        assertThat(result.ok())
                .withFailMessage("chain broke at row %s (%s)", result.firstBadRowId(),
                        result.firstBadReason())
                .isTrue();
        assertThat(result.rowsChecked()).isEqualTo(40);
    }

    @Test
    void verifyFlagsRowWhenMetadataIsTamperedWith() {
        UUID third = null;
        for (int i = 0; i < 5; i++) {
            var id = auditLogService.record(new AuditEntry(
                    AuditAction.QUERY_SUBMITTED,
                    AuditResourceType.QUERY_REQUEST,
                    queryRequestId,
                    organizationId,
                    submitterId,
                    Map.of("i", i),
                    null,
                    null));
            if (i == 2) {
                third = id;
            }
        }
        // Tamper with row 3 by rewriting its metadata directly in the DB.
        jdbcTemplate.update(
                "UPDATE audit_log SET metadata = ?::jsonb WHERE id = ?",
                "{\"tampered\":true}", third);

        var result = auditLogService.verify(organizationId, null, null);

        assertThat(result.ok()).isFalse();
        assertThat(result.firstBadRowId()).isEqualTo(third);
        assertThat(result.firstBadReason()).isEqualTo("current_hash_mismatch");
    }

    @Test
    void verifyFlagsPreviousHashTamper() {
        UUID third = null;
        for (int i = 0; i < 5; i++) {
            var id = auditLogService.record(new AuditEntry(
                    AuditAction.QUERY_SUBMITTED,
                    AuditResourceType.QUERY_REQUEST,
                    queryRequestId,
                    organizationId,
                    submitterId,
                    Map.of("i", i),
                    null,
                    null));
            if (i == 2) {
                third = id;
            }
        }
        var corrupted = new byte[32];
        java.util.Arrays.fill(corrupted, (byte) 0x77);
        jdbcTemplate.update("UPDATE audit_log SET previous_hash = ? WHERE id = ?",
                corrupted, third);

        var result = auditLogService.verify(organizationId, null, null);

        assertThat(result.ok()).isFalse();
        assertThat(result.firstBadRowId()).isEqualTo(third);
        assertThat(result.firstBadReason()).isEqualTo("previous_hash_mismatch");
    }

    // inet holds a netmask as well as an address, and the address is read without it, so the hash
    // cannot see it. record() writes none, so here the row was changed after it was written.
    @ParameterizedTest
    @CsvSource({"10.0.0.1, 8", "10.0.0.1, 31", "10.0.0.1, 0", "2001:db8::1, 64", "2001:db8::1, 127",
            "2001:db8::1, 32", "::ffff:10.0.0.1, 96"})
    void verifyFlagsRowWhenOnlyTheNetmaskOfItsAddressIsChanged(String address, int maskLength) {
        UUID third = null;
        for (int i = 0; i < 5; i++) {
            var id = auditLogService.record(new AuditEntry(
                    AuditAction.QUERY_SUBMITTED,
                    AuditResourceType.QUERY_REQUEST,
                    queryRequestId,
                    organizationId,
                    submitterId,
                    Map.of("i", i),
                    address,
                    null));
            if (i == 2) {
                third = id;
            }
        }
        jdbcTemplate.update("UPDATE audit_log SET ip_address = set_masklen(ip_address, ?) WHERE id = ?",
                maskLength, third);

        var result = auditLogService.verify(organizationId, null, null);

        assertThat(result.ok()).isFalse();
        assertThat(result.firstBadRowId()).isEqualTo(third);
        assertThat(result.firstBadReason()).isEqualTo("current_hash_mismatch");
        assertThat(result.rowsChecked()).isEqualTo(2);
    }

    @Test
    void verifyFlagsTheFirstRowOfTheChainWhenItsAddressCarriesANetmask() {
        var first = auditLogService.record(new AuditEntry(
                AuditAction.QUERY_SUBMITTED,
                AuditResourceType.QUERY_REQUEST,
                queryRequestId,
                organizationId,
                submitterId,
                Map.of(),
                "203.0.113.5",
                null));
        record(1);
        jdbcTemplate.update("UPDATE audit_log SET ip_address = set_masklen(ip_address, 24) WHERE id = ?", first);

        var result = auditLogService.verify(organizationId, null, null);

        assertThat(result.ok()).isFalse();
        assertThat(result.firstBadRowId()).isEqualTo(first);
        assertThat(result.firstBadReason()).isEqualTo("current_hash_mismatch");
        assertThat(result.rowsChecked()).isZero();
    }

    // The table's owner can show the verifier other rows than it shows another statement, with a
    // policy that reads the statement's text. Here a forged row is kept out of the chain walk and
    // shown to the paged list. A chain read under row-level security proves nothing, and the verifier
    // says so instead of answering for the rows it was shown.
    @Test
    void verifyDoesNotVouchForAChainWhenAPolicyHidesAForgedRowFromIt() {
        record(0);
        record(1);
        record(2);
        var forged = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO audit_log (id, organization_id, actor_id, action, resource_type, "
                + "resource_id, metadata, created_at, previous_hash, current_hash) "
                + "SELECT ?, organization_id, actor_id, 'QUERY_APPROVED', resource_type, resource_id, "
                + "'{}'::jsonb, clock_timestamp(), decode(repeat('ab', 32), 'hex'), decode(repeat('cd', 32), 'hex') "
                + "FROM audit_log WHERE organization_id = ? LIMIT 1", forged, organizationId);
        assertThat(asTheApplicationRole(() -> auditLogService.verify(organizationId, null, null)).firstBadRowId())
                .isEqualTo(forged);
        jdbcTemplate.execute("ALTER TABLE audit_log ENABLE ROW LEVEL SECURITY");
        jdbcTemplate.execute("CREATE POLICY forged_row_only_in_the_list ON audit_log FOR SELECT TO accessflow_app "
                + "USING (id <> '" + forged + "' OR current_query() ~* 'fetch first|count\\(')");
        try {
            var listed = asTheApplicationRole(() -> auditLogService.query(organizationId, AuditLogQuery.empty(),
                    PageRequest.of(0, 10)));
            var result = asTheApplicationRole(() -> auditLogService.verify(organizationId, null, null));

            assertThat(listed.content()).extracting(row -> row.id()).contains(forged);
            assertThat(result.ok()).isFalse();
            assertThat(result.firstBadReason()).isEqualTo("row_security_enabled");
            assertThat(result.firstBadRowId()).isNull();
            assertThat(result.firstBadCreatedAt()).isNull();
            assertThat(result.rowsChecked()).isZero();
        } finally {
            jdbcTemplate.execute("DROP POLICY IF EXISTS forged_row_only_in_the_list ON audit_log");
            jdbcTemplate.execute("ALTER TABLE audit_log DISABLE ROW LEVEL SECURITY");
        }
    }

    // With row-level security on and no policy for the reader, the reader is shown no row at all.
    @Test
    void verifyDoesNotAnswerOkForAChainItIsShownNothingOf() {
        record(0);
        record(1);
        jdbcTemplate.execute("ALTER TABLE audit_log ENABLE ROW LEVEL SECURITY");
        try {
            var result = asTheApplicationRole(() -> auditLogService.verify(organizationId, null, null));

            assertThat(result.ok()).isFalse();
            assertThat(result.firstBadReason()).isEqualTo("row_security_enabled");
            assertThat(result.rowsChecked()).isZero();
        } finally {
            jdbcTemplate.execute("ALTER TABLE audit_log DISABLE ROW LEVEL SECURITY");
        }
    }

    // A policy that hides nothing is refused all the same: the verifier cannot read a policy's mind.
    @Test
    void verifyDoesNotVouchForAChainReadUnderAPolicyThatShowsEveryRow() {
        record(0);
        record(1);
        jdbcTemplate.execute("ALTER TABLE audit_log ENABLE ROW LEVEL SECURITY");
        jdbcTemplate.execute("CREATE POLICY every_row ON audit_log FOR SELECT TO accessflow_app USING (true)");
        try {
            var result = asTheApplicationRole(() -> auditLogService.verify(organizationId, null, null));

            assertThat(result.ok()).isFalse();
            assertThat(result.firstBadReason()).isEqualTo("row_security_enabled");
        } finally {
            jdbcTemplate.execute("DROP POLICY IF EXISTS every_row ON audit_log");
            jdbcTemplate.execute("ALTER TABLE audit_log DISABLE ROW LEVEL SECURITY");
        }
    }

    // A superuser is bound by no policy, and the tests' own connection is one. It is refused all the
    // same: the question is about the table, because a policy can change who the reader is.
    @Test
    void verifyDoesNotVouchForAReaderThatNoPolicyBindsEither() {
        record(0);
        record(1);
        jdbcTemplate.execute("ALTER TABLE audit_log ENABLE ROW LEVEL SECURITY");
        try {
            var result = auditLogService.verify(organizationId, null, null);

            assertThat(result.ok()).isFalse();
            assertThat(result.firstBadReason()).isEqualTo("row_security_enabled");
            assertThat(result.rowsChecked()).isZero();
        } finally {
            jdbcTemplate.execute("ALTER TABLE audit_log DISABLE ROW LEVEL SECURITY");
        }
    }

    // A policy runs inside the read and can move the rest of the transaction to another role. Here
    // it moves the reader to one that no policy binds, after hiding the last row from it. Asked
    // "does row-level security apply to me", that reader would answer no.
    @Test
    void verifyDoesNotVouchWhenThePolicyMovesTheReaderToARoleItDoesNotBind() {
        record(0);
        record(1);
        var hidden = auditLogService.record(new AuditEntry(
                AuditAction.QUERY_SUBMITTED,
                AuditResourceType.QUERY_REQUEST,
                queryRequestId,
                organizationId,
                submitterId,
                Map.of("i", 2),
                "10.0.0.1",
                "ua"));
        jdbcTemplate.execute("DROP ROLE IF EXISTS audit_test_unbound");
        jdbcTemplate.execute("CREATE ROLE audit_test_unbound BYPASSRLS NOLOGIN");
        jdbcTemplate.execute("ALTER TABLE audit_log ENABLE ROW LEVEL SECURITY");
        jdbcTemplate.execute("CREATE POLICY move_the_reader ON audit_log FOR SELECT TO accessflow_app "
                + "USING (set_config('role', 'audit_test_unbound', true) IS NOT NULL AND id <> '" + hidden + "')");
        try {
            var result = asTheApplicationRole(() -> auditLogService.verify(organizationId, null, null));

            assertThat(result.ok()).isFalse();
            assertThat(result.firstBadReason()).isEqualTo("row_security_enabled");
            assertThat(result.rowsChecked()).isZero();
        } finally {
            jdbcTemplate.execute("DROP POLICY IF EXISTS move_the_reader ON audit_log");
            jdbcTemplate.execute("ALTER TABLE audit_log DISABLE ROW LEVEL SECURITY");
            jdbcTemplate.execute("DROP ROLE IF EXISTS audit_test_unbound");
        }
    }

    // The sweep of every organization learns which organizations exist from the same table. Shown
    // nothing, it would report nothing, and that reads as "no audit rows".
    @Test
    void theSweepOfEveryOrganizationRefusesATableWithRowLevelSecuritySwitchedOn() {
        record(0);
        jdbcTemplate.execute("ALTER TABLE audit_log ENABLE ROW LEVEL SECURITY");
        try {
            assertThatThrownBy(() -> asTheApplicationRole(() -> auditLogService.verifyAllOrganizations()))
                    .isInstanceOf(AuditChainUnverifiableException.class);
        } finally {
            jdbcTemplate.execute("ALTER TABLE audit_log DISABLE ROW LEVEL SECURITY");
        }
    }

    @Test
    void theSweepOfEveryOrganizationAnswersForEachWhenRowLevelSecurityIsOff() {
        record(0);
        record(1);

        var summaries = asTheApplicationRole(() -> auditLogService.verifyAllOrganizations());

        assertThat(summaries).filteredOn(summary -> summary.organizationId().equals(organizationId))
                .singleElement()
                .satisfies(summary -> {
                    assertThat(summary.result().ok()).isTrue();
                    assertThat(summary.result().rowsChecked()).isEqualTo(2);
                });
    }

    @Test
    void verifyAnswersForTheApplicationRoleWhenRowLevelSecurityIsOff() {
        record(0);
        record(1);

        var result = asTheApplicationRole(() -> auditLogService.verify(organizationId, null, null));

        assertThat(result.firstBadReason()).isNull();
        assertThat(result.ok()).isTrue();
        assertThat(result.rowsChecked()).isEqualTo(2);
    }

    /** Runs {@code read} as the role policies bind: the tests' own connection is a superuser. */
    private <T> T asTheApplicationRole(Supplier<T> read) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            jdbcTemplate.execute("SET LOCAL ROLE accessflow_app");
            return read.get();
        });
    }

    // An unqualified function is looked up along the search_path, where another of the same name can
    // stand in front of PostgreSQL's own.
    @Test
    void verifyFlagsANetmaskWhenAnotherMasklenStandsFirstOnTheSearchPath() {
        var changed = threeRowsTheSecondWithANetmask();
        jdbcTemplate.execute("CREATE FUNCTION public.masklen(inet) RETURNS integer LANGUAGE sql IMMUTABLE "
                + "AS 'select case pg_catalog.family($1) when 4 then 32 else 128 end'");
        try {
            var result = new TransactionTemplate(transactionManager).execute(status -> {
                jdbcTemplate.execute("SET LOCAL search_path = public, pg_catalog");
                return auditLogService.verify(organizationId, null, null);
            });

            assertThat(result.firstBadRowId()).isEqualTo(changed);
            assertThat(result.firstBadReason()).isEqualTo("current_hash_mismatch");
            assertThat(result.rowsChecked()).isEqualTo(1);
        } finally {
            jdbcTemplate.execute("DROP FUNCTION IF EXISTS public.masklen(inet)");
        }
    }

    /** Three rows from 10.0.0.1, the second then given the netmask /8; returns the second row's id. */
    private UUID threeRowsTheSecondWithANetmask() {
        record(0);
        var second = auditLogService.record(new AuditEntry(
                AuditAction.QUERY_SUBMITTED,
                AuditResourceType.QUERY_REQUEST,
                queryRequestId,
                organizationId,
                submitterId,
                Map.of("i", 1),
                "10.0.0.1",
                "ua"));
        record(2);
        jdbcTemplate.update("UPDATE audit_log SET ip_address = set_masklen(ip_address, 8) WHERE id = ?", second);
        return second;
    }

    @Test
    void verifyIsNotAffectedByANetmaskOnAnotherOrganizationsRow() {
        var other = new OrganizationEntity();
        other.setId(UUID.randomUUID());
        other.setName("Other");
        other.setSlug("other-" + other.getId());
        organizationRepository.save(other);
        var theirs = auditLogService.record(new AuditEntry(AuditAction.USER_LOGIN, AuditResourceType.USER,
                null, other.getId(), null, Map.of(), "10.0.0.1", null));
        record(0);
        record(1);
        jdbcTemplate.update("UPDATE audit_log SET ip_address = set_masklen(ip_address, 8) WHERE id = ?", theirs);

        var ours = auditLogService.verify(organizationId, null, null);

        assertThat(ours.ok()).isTrue();
        assertThat(ours.rowsChecked()).isEqualTo(2);
        assertThat(auditLogService.verify(other.getId(), null, null).firstBadRowId()).isEqualTo(theirs);
    }

    @Test
    void verifyIsScopedToCallerOrganization() {
        auditLogService.record(new AuditEntry(
                AuditAction.QUERY_SUBMITTED,
                AuditResourceType.QUERY_REQUEST,
                queryRequestId,
                organizationId,
                submitterId,
                Map.of(),
                null,
                null));

        var otherOrg = UUID.randomUUID();
        var result = auditLogService.verify(otherOrg, null, null);
        assertThat(result.ok()).isTrue();
        assertThat(result.rowsChecked()).isZero();
    }

    // The writer names the table with its schema. A table of the same name that the writer's bare
    // name would reach first, and that the audit role does not own, gets nothing.
    @Test
    void recordWritesToTheAuditTableWhenAnotherOfItsNameStandsFirstForTheWriter() {
        record(0);
        jdbcTemplate.execute("CREATE SCHEMA accessflow_audit");
        try {
            jdbcTemplate.execute("CREATE TABLE accessflow_audit.audit_log (LIKE public.audit_log INCLUDING DEFAULTS)");
            jdbcTemplate.execute("GRANT USAGE ON SCHEMA accessflow_audit TO accessflow_audit");
            jdbcTemplate.execute("GRANT SELECT, INSERT ON accessflow_audit.audit_log TO accessflow_audit");

            record(1);

            assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM accessflow_audit.audit_log", Long.class))
                    .isZero();
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM public.audit_log WHERE organization_id = ?", Long.class, organizationId))
                    .isEqualTo(2);
            var result = auditLogService.verify(organizationId, null, null);
            assertThat(result.ok()).isTrue();
            assertThat(result.rowsChecked()).isEqualTo(2);
        } finally {
            jdbcTemplate.execute("DROP SCHEMA accessflow_audit CASCADE");
        }
    }

    // A reader's bare name can lead to another relation than the table. The rows it returns are
    // then not the audit log's, whatever chain they form.
    @Test
    void verifyDoesNotVouchForRowsReadFromAnotherRelationOfTheSameName() {
        record(0);
        record(1);

        var result = new TransactionTemplate(transactionManager).execute(status -> {
            status.setRollbackOnly();
            jdbcTemplate.execute("CREATE TEMP VIEW audit_log AS SELECT * FROM public.audit_log");
            return auditLogService.verify(organizationId, null, null);
        });

        assertThat(result.ok()).isFalse();
        assertThat(result.firstBadReason()).isEqualTo("not_the_audit_table");
        assertThat(result.firstBadRowId()).isNull();
        assertThat(result.rowsChecked()).isZero();
        assertThat(auditLogService.verify(organizationId, null, null).ok()).isTrue();
    }

    @Test
    void theSweepFailsWhenTheReadersNameLeadsToAnotherRelation() {
        record(0);

        assertThatThrownBy(() -> new TransactionTemplate(transactionManager).execute(status -> {
            status.setRollbackOnly();
            jdbcTemplate.execute("CREATE TEMP VIEW audit_log AS SELECT * FROM public.audit_log");
            return auditLogService.verifyAllOrganizations();
        })).isInstanceOf(AuditChainUnverifiableException.class);
    }

    @Test
    void everyRowReadSaysItCameFromTheAuditTable() {
        record(0);
        record(1);
        var table = jdbcTemplate.queryForObject("SELECT 'public.audit_log'::regclass::oid::bigint", Long.class);

        var rows = auditLogRepository.findForVerification(
                AuditLogSpecifications.forVerification(organizationId, null, null));

        assertThat(rows).hasSize(2).allSatisfy(row -> assertThat(row.getTableOid()).isEqualTo(table));
    }
}
