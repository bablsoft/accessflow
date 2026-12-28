package com.bablsoft.accessflow.lifecycle.internal.web;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditLogQuery;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditLogView;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.lifecycle.api.ErasureStatus;
import com.bablsoft.accessflow.lifecycle.internal.ErasureExecutionService;
import com.bablsoft.accessflow.lifecycle.internal.persistence.repo.DeletionRequestRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.context.WebApplicationContext;

import java.io.UnsupportedEncodingException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class ErasureRequestControllerIntegrationTest {

    @Autowired WebApplicationContext context;
    @Autowired UserRepository userRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired DeletionRequestRepository deletionRequestRepository;
    @Autowired ErasureExecutionService executionService;
    @Autowired AuditLogService auditLogService;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired JwtService jwtService;
    @Autowired JdbcTemplate jdbcTemplate;

    private MockMvcTester mvc;
    private OrganizationEntity org;
    private UUID datasourceId;
    private String adminToken;
    private String userToken;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        cleanup();
        org = saveOrganization("Primary");
        datasourceId = saveDatasource(org);
        adminToken = token(saveUser(org, "admin@example.com", UserRoleType.ADMIN), org);
        userToken = token(saveUser(org, "user@example.com", UserRoleType.ANALYST), org);
    }

    @AfterEach
    void cleanup() {
        jdbcTemplate.update("DELETE FROM deletion_request_decisions");
        jdbcTemplate.update("DELETE FROM deletion_requests");
        jdbcTemplate.update("DELETE FROM audit_log");
        jdbcTemplate.update("DELETE FROM datasources");
        userRepository.deleteAll();
        organizationRepository.deleteAll();
    }

    private UUID submitAndAwaitReview(String token, String subject) {
        var res = mvc.post().uri("/api/v1/lifecycle/erasure-requests")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"datasource_id":"%s","subject_type":"EMAIL","subject_identifier":"%s",
                         "reason":"GDPR"}
                        """.formatted(datasourceId, subject))
                .exchange();
        assertThat(res).hasStatus(202);
        var id = deletionRequestRepository.findAll().stream()
                .filter(d -> d.getSubjectIdentifier().equals(subject)).findFirst().orElseThrow()
                .getId();
        Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(deletionRequestRepository.findById(id).orElseThrow().getStatus())
                        .isEqualTo(ErasureStatus.PENDING_REVIEW));
        return id;
    }

    /** The datasource id is the caller's to choose; it must be one of their own organization. */
    @Test
    void submitReturns404ForADatasourceOfAnotherOrganization() {
        var foreignDatasource = saveDatasource(saveOrganization("Other"));

        var res = mvc.post().uri("/api/v1/lifecycle/erasure-requests")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + userToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"datasource_id":"%s","subject_type":"EMAIL",
                         "subject_identifier":"someone@example.com","reason":"GDPR"}
                        """.formatted(foreignDatasource))
                .exchange();

        assertThat(res).hasStatus(404);
        assertThat(res).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("DATASOURCE_NOT_FOUND");
        assertThat(deletionRequestRepository.findAll()).isEmpty();
    }

    @Test
    void submitAdvancesToReviewThenAdminApproves() {
        var id = submitAndAwaitReview(userToken, "approve@example.com");
        var res = mvc.post().uri("/api/v1/lifecycle/erasure-reviews/{id}/approve", id)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"comment\":\"approved\"}")
                .exchange();
        assertThat(res).hasStatus(200);
        assertThat(res).bodyJson().extractingPath("$.status").asString().isEqualTo("APPROVED");
        assertThat(res).bodyJson().extractingPath("$.scope_snapshot").asString()
                .contains("approve@example.com");
    }

    /**
     * A request that names only a subject takes its tables from the datasource's retention
     * policies. This datasource has none, so the approved request has nothing to delete from: it
     * must not end as an executed erasure.
     */
    @Test
    void anApprovedRequestWithNoTableInScopeEndsFailedAndIsNotAuditedAsCompleted() {
        var id = submitAndAwaitReview(userToken, "nothing-in-scope@example.com");
        assertThat(mvc.post().uri("/api/v1/lifecycle/erasure-reviews/{id}/approve", id)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON).content("{}").exchange()).hasStatus(200);

        assertThat(executionService.execute(id)).isTrue();

        var request = deletionRequestRepository.findById(id).orElseThrow();
        assertThat(request.getStatus()).isEqualTo(ErasureStatus.FAILED);
        assertThat(request.getFailureReason()).isEqualTo("No table in scope");
        var organizationId = request.getOrganizationId();
        assertThat(auditRows(organizationId, id, AuditAction.DATA_ERASURE_COMPLETED)).isEmpty();
        assertThat(auditRows(organizationId, id, AuditAction.DATA_ERASURE_FAILED)).singleElement()
                .satisfies(row -> assertThat(row.metadata())
                        .containsEntry("reason", "no_table_in_scope")
                        .containsEntry("tables", List.of()));
    }

    private List<AuditLogView> auditRows(UUID organizationId, UUID requestId, AuditAction action) {
        return auditLogService.query(organizationId,
                new AuditLogQuery(null, action, null, requestId, null, null),
                PageRequest.of(0, 20)).content();
    }

    /**
     * The notice is written after the approval commits, on another thread, by the notifications
     * module. It names the datasource the request was filed on.
     */
    @Test
    void approvalReachesTheSubmittersInbox() {
        var id = submitAndAwaitReview(userToken, "notify@example.com");
        var datasourceName = datasourceRepository.findById(datasourceId).orElseThrow().getName();

        assertThat(mvc.post().uri("/api/v1/lifecycle/erasure-reviews/{id}/approve", id)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON).content("{}").exchange()).hasStatus(200);

        Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(jdbcTemplate.queryForList("""
                        SELECT n.payload ->> 'datasource'
                          FROM user_notifications n JOIN users u ON u.id = n.user_id
                         WHERE u.email = 'user@example.com'
                           AND n.event_type = 'ERASURE_APPROVED'
                        """, String.class)).containsExactly(datasourceName));
    }

    @Test
    void adminRejects() {
        var id = submitAndAwaitReview(userToken, "reject@example.com");
        var res = mvc.post().uri("/api/v1/lifecycle/erasure-reviews/{id}/reject", id)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"comment\":\"not valid\"}")
                .exchange();
        assertThat(res).hasStatus(200);
        assertThat(res).bodyJson().extractingPath("$.status").asString().isEqualTo("REJECTED");
    }

    @Test
    void submitterCannotApproveOwnRequest() {
        var id = submitAndAwaitReview(adminToken, "self@example.com");
        var res = mvc.post().uri("/api/v1/lifecycle/erasure-reviews/{id}/approve", id)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")
                .exchange();
        assertThat(res).hasStatus(403);
        assertThat(res).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("DELETION_REQUEST_SELF_APPROVAL");
    }

    @Test
    void listPendingExcludesOwnAndAdminSees() {
        submitAndAwaitReview(userToken, "queue@example.com");
        var res = mvc.get().uri("/api/v1/lifecycle/erasure-reviews")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken).exchange();
        assertThat(res).hasStatus(200);
        assertThat(res).bodyJson().extractingPath("$.content.length()").isEqualTo(1);
    }

    @Test
    void listMineReturnsCallerRequests() {
        submitAndAwaitReview(userToken, "mine@example.com");
        var res = mvc.get().uri("/api/v1/lifecycle/erasure-requests")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + userToken).exchange();
        assertThat(res).hasStatus(200);
        assertThat(res).bodyJson().extractingPath("$.content.length()").isEqualTo(1);
    }

    @Test
    void cancelReturns204ThenApprovedCannotCancel() {
        var cancelId = submitAndAwaitReview(userToken, "cancel@example.com");
        assertThat(mvc.post().uri("/api/v1/lifecycle/erasure-requests/{id}/cancel", cancelId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + userToken).exchange()).hasStatus(204);

        var approvedId = submitAndAwaitReview(userToken, "locked@example.com");
        mvc.post().uri("/api/v1/lifecycle/erasure-reviews/{id}/approve", approvedId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON).content("{}").exchange();
        var res = mvc.post().uri("/api/v1/lifecycle/erasure-requests/{id}/cancel", approvedId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + userToken).exchange();
        assertThat(res).hasStatus(409);
        assertThat(res).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("DELETION_REQUEST_INVALID_STATE");
    }

    @Test
    void getReturns404WhenMissing() {
        var res = getRequest(UUID.randomUUID(), userToken);
        assertThat(res).hasStatus(404);
    }

    @Test
    void getReturnsTheCallersOwnRequest() {
        var id = submitAndAwaitReview(userToken, "own@example.com");

        var res = getRequest(id, userToken);

        assertThat(res).hasStatus(200);
        assertThat(res).bodyJson().extractingPath("$.id").asString().isEqualTo(id.toString());
        assertThat(res).bodyJson().extractingPath("$.subject_identifier").asString()
                .isEqualTo("own@example.com");
    }

    /**
     * A request names a data subject and the person who asked for the erasure. Another member of the
     * organization gets the answer of an id that does not exist, so the read does not even confirm
     * the id.
     */
    @Test
    void getReturns404ForARequestOfAnotherUser() {
        var id = submitAndAwaitReview(userToken, "subject@example.com");
        var otherToken = token(saveUser(org, "other@example.com", UserRoleType.ANALYST), org);

        var res = getRequest(id, otherToken);

        assertThat(res).hasStatus(404);
        assertThat(res).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("DELETION_REQUEST_NOT_FOUND");
        assertThat(problemOf(res)).isEqualTo(problemOf(getRequest(UUID.randomUUID(), otherToken)));
    }

    @Test
    void cancelReturns404ForARequestOfAnotherUser() {
        var id = submitAndAwaitReview(userToken, "kept@example.com");
        var otherToken = token(saveUser(org, "other@example.com", UserRoleType.ANALYST), org);

        var res = mvc.post().uri("/api/v1/lifecycle/erasure-requests/{id}/cancel", id)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + otherToken).exchange();

        assertThat(res).hasStatus(404);
        assertThat(deletionRequestRepository.findById(id).orElseThrow().getStatus())
                .isEqualTo(ErasureStatus.PENDING_REVIEW);
    }

    /** A reviewer reads a pending request in the review queue; the read by id stays the requester's. */
    @Test
    void getReturns404ForAReviewerWhoCanDecideTheRequest() {
        var id = submitAndAwaitReview(userToken, "queued@example.com");

        assertThat(getRequest(id, adminToken)).hasStatus(404);

        var queue = mvc.get().uri("/api/v1/lifecycle/erasure-reviews")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken).exchange();
        assertThat(queue).bodyJson().extractingPath("$.content[0].id").asString()
                .isEqualTo(id.toString());
        assertThat(queue).bodyJson().extractingPath("$.content[0].subject_identifier").asString()
                .isEqualTo("queued@example.com");
    }

    @Test
    void approveReturns403ForNonAdmin() {
        var id = submitAndAwaitReview(userToken, "forbidden@example.com");
        assertThat(mvc.post().uri("/api/v1/lifecycle/erasure-reviews/{id}/approve", id)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + userToken)
                .contentType(MediaType.APPLICATION_JSON).content("{}").exchange())
                .hasStatus(403);
    }

    private MvcTestResult getRequest(UUID id, String token) {
        return mvc.get().uri("/api/v1/lifecycle/erasure-requests/{id}", id)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token).exchange();
    }

    /** A problem body without the two members that differ between any two requests. */
    private static String problemOf(MvcTestResult result) {
        try {
            return result.getResponse().getContentAsString()
                    .replaceAll("\"(timestamp|traceId)\":\"[^\"]*\"", "\"$1\":\"-\"");
        } catch (UnsupportedEncodingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private UUID saveDatasource(OrganizationEntity org) {
        var datasource = new DatasourceEntity();
        datasource.setId(UUID.randomUUID());
        datasource.setOrganization(org);
        datasource.setName("ds-" + UUID.randomUUID());
        datasource.setDbType(DbType.POSTGRESQL);
        datasource.setHost("h");
        datasource.setPort(5432);
        datasource.setDatabaseName("db");
        datasource.setUsername("u");
        datasource.setPasswordEncrypted("ENC");
        datasource.setAiAnalysisEnabled(false);
        datasource.setActive(true);
        datasource.setCreatedAt(Instant.now());
        return datasourceRepository.save(datasource).getId();
    }

    private OrganizationEntity saveOrganization(String name) {
        var org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName(name);
        org.setSlug(name.toLowerCase() + "-" + UUID.randomUUID());
        return organizationRepository.save(org);
    }

    private UserEntity saveUser(OrganizationEntity org, String email, UserRoleType role) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail(email);
        user.setDisplayName(email);
        user.setPasswordHash(passwordEncoder.encode("Password123!"));
        user.setRole(role);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(org);
        return userRepository.save(user);
    }

    private String token(UserEntity user, OrganizationEntity org) {
        return jwtService.generateAccessToken(new UserView(
                user.getId(), user.getEmail(), user.getDisplayName(), user.getRole(),
                org.getId(), true, AuthProviderType.LOCAL, user.getPasswordHash(),
                null, null, false, Instant.now()));
    }
}
