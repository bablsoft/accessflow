package com.bablsoft.accessflow.ai.internal;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.ai.api.BehaviorAnomalyDetectionService;
import com.bablsoft.accessflow.ai.api.BehaviorAnomalyStatus;
import com.bablsoft.accessflow.ai.internal.persistence.entity.BehaviorAnomalyEntity;
import com.bablsoft.accessflow.ai.internal.persistence.repo.BehaviorAnomalyRepository;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.realtime.internal.ws.SessionRegistry;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.AbstractWebSocketHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * An anomaly found by the scheduled pass must reach both of its consumers: the notification fan-out
 * and the WebSocket push. The pass is driven exactly as {@code BehaviorAnomalyDetectionJob} drives
 * it — {@code refreshAndDetectAll} with no surrounding transaction — because that is the condition
 * under which an after-commit-only listener never runs.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ImportTestcontainers(TestcontainersConfig.class)
class BehaviorAnomalyDeliveryIntegrationTest {

    private static final Duration DELIVERY_TIMEOUT = Duration.ofSeconds(10);
    private static final Instant FIRST_WINDOW = Instant.parse("2026-03-02T10:00:00Z");
    private static final int BASELINE_WINDOWS = 8;

    @LocalServerPort int port;

    @Autowired BehaviorAnomalyDetectionService detectionService;
    @Autowired BehaviorAnomalyRepository anomalyRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired JwtService jwtService;
    @Autowired SessionRegistry sessionRegistry;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired ObjectMapper objectMapper;

    private final List<String> pushed = new CopyOnWriteArrayList<>();
    private OrganizationEntity org;
    private UserEntity subject;
    private UserEntity admin;
    private DatasourceEntity datasource;
    private WebSocketSession session;

    @BeforeEach
    void setUp() {
        org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Anomaly delivery");
        org.setSlug("anomaly-delivery-" + UUID.randomUUID());
        organizationRepository.save(org);

        subject = persistUser("subject", UserRoleType.ANALYST);
        admin = persistUser("admin", UserRoleType.ADMIN);

        datasource = new DatasourceEntity();
        datasource.setId(UUID.randomUUID());
        datasource.setOrganization(org);
        datasource.setName("DS-" + UUID.randomUUID());
        datasource.setDbType(DbType.POSTGRESQL);
        datasource.setHost("nope.invalid");
        datasource.setPort(65000);
        datasource.setDatabaseName("db");
        datasource.setUsername("u");
        datasource.setPasswordEncrypted(encryptionService.encrypt("p"));
        datasource.setSslMode(SslMode.DISABLE);
        datasource.setConnectionPoolSize(5);
        datasource.setMaxRowsPerQuery(1000);
        datasource.setRequireReviewReads(false);
        datasource.setRequireReviewWrites(true);
        datasource.setAiAnalysisEnabled(false);
        datasource.setActive(true);
        datasourceRepository.save(datasource);
    }

    @AfterEach
    void closeSocket() throws Exception {
        if (session != null && session.isOpen()) {
            session.close(CloseStatus.NORMAL);
        }
    }

    @Test
    void anAnomalyFoundByTheScheduledPassReachesTheAdminInbox() {
        var anomalies = detectAnomalies();

        await().atMost(DELIVERY_TIMEOUT).untilAsserted(() ->
                assertThat(inboxCount(admin)).isEqualTo(anomalies.size()));
        // One transaction writes every recipient's row, so the flagged user's count is final too.
        assertThat(inboxCount(subject)).isZero();
    }

    @Test
    void anAnomalyFoundByTheScheduledPassIsPushedToTheAdminSocket() throws Exception {
        session = new StandardWebSocketClient()
                .execute(new CollectingHandler(), "ws://localhost:" + port + "/ws?token="
                        + jwtService.generateAccessToken(toUserView(admin)))
                .get(5, TimeUnit.SECONDS);
        await().atMost(Duration.ofSeconds(5))
                .until(() -> sessionRegistry.sessionCount(admin.getId()) == 1);

        var anomalies = detectAnomalies();

        var anomalyIds = anomalies.stream().map(a -> a.getId().toString()).toList();
        await().atMost(DELIVERY_TIMEOUT).untilAsserted(() ->
                assertThat(pushedAnomalyIds()).containsExactlyInAnyOrderElementsOf(anomalyIds));
        assertThat(pushedEvents("anomaly.detected")).allSatisfy(data -> {
            assertThat(data.get("user_id").asString()).isEqualTo(subject.getId().toString());
            assertThat(data.get("datasource_id").asString()).isEqualTo(datasource.getId().toString());
        });
    }

    /**
     * Eight steady windows build the baseline, then a query-count spike in the ninth trips the
     * detector. Returns the anomalies the last pass persisted, which is never an empty list.
     */
    private List<BehaviorAnomalyEntity> detectAnomalies() {
        for (int day = 0; day < BASELINE_WINDOWS; day++) {
            var windowStart = FIRST_WINDOW.plus(Duration.ofDays(day));
            seedQueryRows(windowStart, 5);
            detectionService.refreshAndDetectAll(windowStart.plus(Duration.ofMinutes(61)));
        }
        assertThat(openAnomalies()).as("the baseline windows are unremarkable").isEmpty();

        var spikeStart = FIRST_WINDOW.plus(Duration.ofDays(BASELINE_WINDOWS));
        seedQueryRows(spikeStart, 200);
        detectionService.refreshAndDetectAll(spikeStart.plus(Duration.ofMinutes(61)));

        var anomalies = openAnomalies();
        assertThat(anomalies).as("the spike window is flagged").isNotEmpty();
        return anomalies;
    }

    private List<BehaviorAnomalyEntity> openAnomalies() {
        return anomalyRepository.findByOrganizationIdAndUserIdAndStatus(
                org.getId(), subject.getId(), BehaviorAnomalyStatus.OPEN);
    }

    private int inboxCount(UserEntity user) {
        return jdbcTemplate.queryForObject(
                "SELECT count(*) FROM user_notifications WHERE user_id = ? AND event_type = 'ANOMALY_DETECTED'",
                Integer.class, user.getId());
    }

    private List<String> pushedAnomalyIds() {
        return pushedEvents("anomaly.detected").stream()
                .map(data -> data.get("anomaly_id").asString())
                .toList();
    }

    private List<JsonNode> pushedEvents(String eventName) {
        return pushed.stream()
                .map(objectMapper::readTree)
                .filter(envelope -> eventName.equals(envelope.get("event").asString()))
                .map(envelope -> envelope.get("data"))
                .toList();
    }

    private UserEntity persistUser(String label, UserRoleType role) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail(label + "-" + UUID.randomUUID() + "@example.com");
        user.setDisplayName("Anomaly " + label);
        user.setPasswordHash("hash");
        user.setRole(role);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(org);
        return userRepository.save(user);
    }

    private static UserView toUserView(UserEntity user) {
        return new UserView(user.getId(), user.getEmail(), user.getDisplayName(), user.getRole(),
                user.getOrganization().getId(), user.isActive(), user.getAuthProvider(),
                user.getPasswordHash(), null, user.getPreferredLanguage(), user.isTotpEnabled(),
                Instant.now());
    }

    /** Insert {@code count} QUERY_EXECUTED audit rows inside the hour starting at {@code windowStart}. */
    private void seedQueryRows(Instant windowStart, int count) {
        var metadata = """
                {"datasource_id":"%s","query_type":"SELECT","referenced_tables":["orders"],"rows_returned":7}
                """.formatted(datasource.getId());
        for (int i = 0; i < count; i++) {
            var occurredAt = windowStart.plusSeconds((long) i * 600 % 3000 + 5L);
            jdbcTemplate.update(con -> {
                var ps = con.prepareStatement(
                        "INSERT INTO audit_log "
                                + "(id, organization_id, actor_id, action, resource_type, resource_id, "
                                + " metadata, created_at) "
                                + "VALUES (?, ?, ?, 'QUERY_EXECUTED', 'query_request', ?, ?::jsonb, ?)");
                ps.setObject(1, UUID.randomUUID());
                ps.setObject(2, org.getId());
                ps.setObject(3, subject.getId());
                ps.setNull(4, Types.OTHER);
                ps.setString(5, metadata);
                ps.setTimestamp(6, Timestamp.from(occurredAt));
                return ps;
            });
        }
    }

    private final class CollectingHandler extends AbstractWebSocketHandler {
        @Override
        protected void handleTextMessage(WebSocketSession socket, TextMessage message) {
            pushed.add(message.getPayload());
        }
    }
}
