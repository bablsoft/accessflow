package com.bablsoft.accessflow.deploygov;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.deploygov.api.DeploymentTicketService;
import com.bablsoft.accessflow.deploygov.api.PipelineProvider;
import com.bablsoft.accessflow.deploygov.api.RecordDeploymentTicketCommand;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentEnvironmentEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentPipelineEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentRequestEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentEnvironmentRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentPipelineRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentRequestRepository;
import com.bablsoft.accessflow.notifications.api.CreateNotificationChannelCommand;
import com.bablsoft.accessflow.notifications.api.NotificationChannelService;
import com.bablsoft.accessflow.notifications.api.NotificationChannelType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #992 end to end: a correctly signed Jira status callback for a deployment change ticket stamps
 * the {@code deployment_tickets} decision on every verified callback and — only with
 * {@code bidirectional_sync} — decides the still-pending deployment, system-attributed.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ImportTestcontainers(TestcontainersConfig.class)
class DeploymentTicketWebhookIntegrationTest {

    private static final String SECRET = "it-webhook-secret";
    private static final String TOKEN = "it-webhook-token-0123456789abcdef";

    @LocalServerPort
    private int port;
    @Autowired
    private DeploymentPipelineRepository pipelineRepository;
    @Autowired
    private DeploymentEnvironmentRepository environmentRepository;
    @Autowired
    private DeploymentRequestRepository requestRepository;
    @Autowired
    private DeploymentTicketService ticketService;
    @Autowired
    private NotificationChannelService channelService;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private AuditLogService auditLogService;

    private final HttpClient http = HttpClient.newHttpClient();

    private UUID organizationId;
    private DeploymentRequestEntity request;

    @BeforeEach
    void seed() {
        organizationId = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO organizations (id, name, slug) VALUES (?, ?, ?)",
                organizationId, "ticket-webhook-it", "ticket-webhook-it-" + organizationId);

        var pipeline = new DeploymentPipelineEntity();
        pipeline.setId(UUID.randomUUID());
        pipeline.setOrganizationId(organizationId);
        pipeline.setName("payments-api-" + UUID.randomUUID());
        pipeline.setProvider(PipelineProvider.GENERIC);
        pipelineRepository.saveAndFlush(pipeline);

        var environment = new DeploymentEnvironmentEntity();
        environment.setId(UUID.randomUUID());
        environment.setPipelineId(pipeline.getId());
        environment.setName("production");
        environment.setSortOrder(0);
        environment = environmentRepository.saveAndFlush(environment);

        request = new DeploymentRequestEntity();
        request.setId(UUID.randomUUID());
        request.setPipelineId(pipeline.getId());
        request.setEnvironmentId(environment.getId());
        request.setOrganizationId(organizationId);
        request.setSubmittedBy(UUID.randomUUID());
        request.setVersion("2.4.1");
        request.setStatus(QueryStatus.PENDING_REVIEW);
        request = requestRepository.saveAndFlush(request);
    }

    @Test
    void syncOnApprovesPendingDeploymentAndStampsDecision() throws Exception {
        var channelId = jiraChannel(true);
        var externalId = linkTicket(channelId);

        var response = post(channelId, externalId, "Done");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("decision_applied");
        assertThat(ticketDecision(channelId)).isEqualTo("APPROVED");
        assertThat(requestRepository.findById(request.getId()).orElseThrow().getStatus())
                .isEqualTo(QueryStatus.APPROVED);

        var synced = auditRow("TICKET_STATUS_SYNCED");
        assertThat(synced.get("resource_type")).isEqualTo("deployment_ticket");
        assertThat(synced.get("actor_id")).isNull();
        assertThat((String) synced.get("metadata")).contains("\"decision\": \"APPROVED\"");

        var approved = auditRow("DEPLOYMENT_APPROVED");
        assertThat(approved.get("resource_type")).isEqualTo("deployment_request");
        assertThat(approved.get("actor_id")).isNull();
        assertThat((String) approved.get("metadata"))
                .contains("\"trigger\": \"ticket\"")
                .contains("\"ticket_system\": \"JIRA\"")
                .contains("\"actor\": \"jdoe\"");
    }

    // The actor is text the ticket system chose and nothing but the audit rows keeps it. jsonb
    // cannot hold U+0000, and both writers log a failed audit write and carry on: the deployment
    // was approved with neither row.
    @Test
    void anApprovalByTicketIsAuditedWhenTheActorHoldsANul() throws Exception {
        var channelId = jiraChannel(true);
        var externalId = linkTicket(channelId);

        var response = post(channelId, externalId, "Done", "jdoe\\u0000");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("decision_applied");
        assertThat(requestRepository.findById(request.getId()).orElseThrow().getStatus())
                .isEqualTo(QueryStatus.APPROVED);
        assertThat((String) auditRow("TICKET_STATUS_SYNCED").get("metadata"))
                .contains("\"actor\": \"jdoe\uFFFD\"");
        assertThat((String) auditRow("DEPLOYMENT_APPROVED").get("metadata"))
                .contains("\"trigger\": \"ticket\"")
                .contains("\"actor\": \"jdoe\uFFFD\"");
        var verification = auditLogService.verify(organizationId, null, null);
        assertThat(verification.firstBadReason()).isNull();
        assertThat(verification.ok()).isTrue();
    }

    @Test
    void syncOffStampsDecisionButLeavesDeploymentPending() throws Exception {
        var channelId = jiraChannel(false);
        var externalId = linkTicket(channelId);

        var response = post(channelId, externalId, "Done");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("synced");
        assertThat(ticketDecision(channelId)).isEqualTo("APPROVED");
        assertThat(requestRepository.findById(request.getId()).orElseThrow().getStatus())
                .isEqualTo(QueryStatus.PENDING_REVIEW);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_log WHERE organization_id = ? AND action = ?",
                Integer.class, organizationId, "DEPLOYMENT_APPROVED")).isZero();
    }

    // #1878: a sender that cannot compute an HMAC (Jira Automation) sends the secret itself.
    @Test
    void tokenModeChannelAcceptsTheTokenHeaderAndRefusesAWrongOne() throws Exception {
        var config = jiraConfig(true);
        config.put("webhook_auth", "TOKEN");
        config.put("webhook_secret", TOKEN);
        var channelId = channelService.create(new CreateNotificationChannelCommand(organizationId,
                NotificationChannelType.JIRA, "Jira " + UUID.randomUUID(), config)).id();
        var externalId = linkTicket(channelId);
        var body = "{\"external_id\":\"" + externalId + "\",\"status\":\"Done\"}";

        var wrong = postWithToken(channelId, body, TOKEN + "x");
        assertThat(wrong.statusCode()).isEqualTo(401);
        assertThat(wrong.body()).contains("invalid_token");
        assertThat(requestRepository.findById(request.getId()).orElseThrow().getStatus())
                .isEqualTo(QueryStatus.PENDING_REVIEW);

        var signed = post(channelId, externalId, "Done");
        assertThat(signed.statusCode()).isEqualTo(401);

        var response = postWithToken(channelId, body, TOKEN);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("decision_applied");
        assertThat(requestRepository.findById(request.getId()).orElseThrow().getStatus())
                .isEqualTo(QueryStatus.APPROVED);
    }

    // A deployment ticket's verdict is stamped with sync off too (#992), so TOKEN mode guards
    // the change-ticket gate there as well.
    @Test
    void tokenModeWithSyncOffStampsTheVerdictOnlyForTheRightToken() throws Exception {
        var config = jiraConfig(false);
        config.put("webhook_auth", "TOKEN");
        config.put("webhook_secret", TOKEN);
        var channelId = channelService.create(new CreateNotificationChannelCommand(organizationId,
                NotificationChannelType.JIRA, "Jira " + UUID.randomUUID(), config)).id();
        var externalId = linkTicket(channelId);
        var body = "{\"external_id\":\"" + externalId + "\",\"status\":\"Done\"}";

        var wrong = postWithToken(channelId, body, "x" + TOKEN.substring(1));
        assertThat(wrong.statusCode()).isEqualTo(401);
        assertThat(ticketDecision(channelId)).isNull();

        var response = postWithToken(channelId, body, TOKEN);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("synced");
        assertThat(ticketDecision(channelId)).isEqualTo("APPROVED");
        assertThat(requestRepository.findById(request.getId()).orElseThrow().getStatus())
                .isEqualTo(QueryStatus.PENDING_REVIEW);
    }

    private HttpResponse<String> postWithToken(UUID channelId, String body, String token)
            throws Exception {
        var httpRequest = HttpRequest.newBuilder(URI.create("http://localhost:" + port
                        + "/api/v1/integrations/jira/webhook/" + channelId))
                .header("Content-Type", "application/json")
                .header("X-AccessFlow-Webhook-Token", token)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return http.send(httpRequest, HttpResponse.BodyHandlers.ofString());
    }

    private UUID jiraChannel(boolean bidirectionalSync) {
        return channelService.create(new CreateNotificationChannelCommand(organizationId,
                NotificationChannelType.JIRA, "Jira " + UUID.randomUUID(),
                jiraConfig(bidirectionalSync))).id();
    }

    private static HashMap<String, Object> jiraConfig(boolean bidirectionalSync) {
        var config = new HashMap<String, Object>();
        config.put("base_url", "https://example.atlassian.net");
        config.put("user_email", "bot@example.com");
        config.put("api_token", "token");
        config.put("project_key", "OPS");
        config.put("triggers", List.of("DEPLOYMENT_SUBMITTED"));
        config.put("bidirectional_sync", bidirectionalSync);
        config.put("webhook_secret", SECRET);
        return config;
    }

    private String linkTicket(UUID channelId) {
        var externalId = "10" + Math.abs(UUID.randomUUID().getMostSignificantBits() % 100000);
        ticketService.recordCreated(new RecordDeploymentTicketCommand(organizationId,
                request.getId(), channelId, "JIRA", "DEPLOYMENT_SUBMITTED", externalId,
                "OPS-" + externalId, null, "To Do"));
        return externalId;
    }

    private HttpResponse<String> post(UUID channelId, String externalId, String status)
            throws Exception {
        return post(channelId, externalId, status, "jdoe");
    }

    /** {@code actor} is written into the body as it is, so it may hold a JSON escape. */
    private HttpResponse<String> post(UUID channelId, String externalId, String status, String actor)
            throws Exception {
        var body = "{\"external_id\":\"" + externalId + "\",\"status\":\"" + status
                + "\",\"actor\":\"" + actor + "\"}";
        var timestamp = String.valueOf(Instant.now().getEpochSecond());
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        var signature = "sha256=" + HexFormat.of().formatHex(
                mac.doFinal(("v1:" + timestamp + ":" + body).getBytes(StandardCharsets.UTF_8)));
        var httpRequest = HttpRequest.newBuilder(URI.create("http://localhost:" + port
                        + "/api/v1/integrations/jira/webhook/" + channelId))
                .header("Content-Type", "application/json")
                .header("X-AccessFlow-Timestamp", timestamp)
                .header("X-AccessFlow-Signature", signature)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return http.send(httpRequest, HttpResponse.BodyHandlers.ofString());
    }

    private String ticketDecision(UUID channelId) {
        return ticketService.listByDeploymentRequest(request.getId(), organizationId).stream()
                .filter(ticket -> ticket.channelId().equals(channelId))
                .findFirst().orElseThrow().decision();
    }

    private Map<String, Object> auditRow(String action) {
        return jdbcTemplate.queryForMap("SELECT resource_type, actor_id, metadata::text AS metadata"
                        + " FROM audit_log WHERE organization_id = ? AND action = ?",
                organizationId, action);
    }
}
