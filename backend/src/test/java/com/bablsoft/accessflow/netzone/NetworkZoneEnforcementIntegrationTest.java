package com.bablsoft.accessflow.netzone;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.DatasourceEnvironment;
import com.bablsoft.accessflow.core.api.DatasourceNotFoundException;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryResultPersistenceService;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.SubmissionReason;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceUserPermissionEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.QueryRequestEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceUserPermissionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.QueryRequestRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.netzone.api.NetworkZoneClient;
import com.bablsoft.accessflow.netzone.api.NetworkZoneConnectionService;
import com.bablsoft.accessflow.netzone.api.NetworkZoneRule;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettings;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsService;
import com.bablsoft.accessflow.netzone.internal.persistence.repo.NetworkZoneSettingsRepository;
import com.bablsoft.accessflow.security.api.ApiKeyService;
import com.bablsoft.accessflow.security.api.JwtClaims;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import com.bablsoft.accessflow.workflow.api.QuerySnapshotService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.context.WebApplicationContext;

import java.io.UnsupportedEncodingException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/** End to end: the zone of the client address decides which datasources a request can see (#1423). */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class NetworkZoneEnforcementIntegrationTest {

    private static final String DEV_IP = "172.20.0.7";
    private static final String PROD_IP = "172.30.0.7";
    private static final String UNMATCHED_IP = "10.99.0.7";

    @Autowired WebApplicationContext context;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired NetworkZoneSettingsRepository settingsRepository;
    @Autowired NetworkZoneSettingsService settingsService;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired JwtService jwtService;
    @Autowired QueryRequestRepository queryRequestRepository;
    @Autowired QueryResultPersistenceService resultPersistenceService;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired QuerySnapshotService querySnapshotService;
    @Autowired DatasourceUserPermissionRepository permissionRepository;
    @Autowired ApiKeyService apiKeyService;
    @Autowired NetworkZoneConnectionService networkZones;
    @Autowired DatasourceAdminService datasourceAdminService;

    private MockMvcTester mvc;
    private OrganizationEntity org;
    private UserEntity admin;
    private String adminToken;
    private DatasourceEntity devDatasource;
    private DatasourceEntity prodDatasource;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        cleanUp();

        org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Primary");
        org.setSlug("primary-" + UUID.randomUUID());
        organizationRepository.save(org);

        admin = saveUser("admin@example.com", UserRoleType.ADMIN);
        adminToken = generateToken(admin);
        devDatasource = saveDatasource("dev-orders", DatasourceEnvironment.DEVELOPMENT);
        prodDatasource = saveDatasource("prod-orders", DatasourceEnvironment.PRODUCTION);
    }

    @AfterEach
    void tearDown() {
        cleanUp();
    }

    @Test
    void withZonesOffEveryDatasourceIsVisible() {
        var result = get("/api/v1/datasources", DEV_IP);

        assertThat(result).hasStatus(200);
        assertThat(contentOf(result)).contains("dev-orders", "prod-orders");
    }

    @Test
    void theClientZoneDecidesWhichDatasourcesAreVisible() {
        enableZones(true);

        assertThat(contentOf(get("/api/v1/datasources", DEV_IP)))
                .contains("dev-orders").doesNotContain("prod-orders");
        assertThat(contentOf(get("/api/v1/datasources", PROD_IP)))
                .contains("prod-orders").doesNotContain("dev-orders");
    }

    @Test
    void aDatasourceOutsideTheZoneLooksLikeItDoesNotExist() {
        enableZones(true);

        assertThat(get("/api/v1/datasources/" + devDatasource.getId(), DEV_IP)).hasStatus(200);
        assertThat(get("/api/v1/datasources/" + prodDatasource.getId(), DEV_IP)).hasStatus(404);
        assertThat(get("/api/v1/datasources/" + prodDatasource.getId() + "/permissions", DEV_IP))
                .hasStatus(404);
    }

    @Test
    void anUnmatchedAddressSeesNothingByDefault() {
        enableZones(true);

        assertThat(contentOf(get("/api/v1/datasources", "198.51.100.7")))
                .doesNotContain("dev-orders").doesNotContain("prod-orders");
    }

    @Test
    void adminsAreExemptWhenRestrictAdminsIsOff() {
        enableZones(false);

        assertThat(contentOf(get("/api/v1/datasources", DEV_IP))).contains("dev-orders", "prod-orders");
    }

    @Test
    void aRequestGroupTouchingAnOutOfZoneDatasourceLooksLikeItDoesNotExist() {
        enableZones(true);
        var body = groupBody("prod-bundle", prodDatasource.getId());

        assertThat(post("/api/v1/request-groups", DEV_IP, body)).hasStatus(404);
        var created = post("/api/v1/request-groups", PROD_IP, body);
        assertThat(created).hasStatus(201);
        var groupId = jsonId(contentOf(created));

        assertThat(get("/api/v1/request-groups/" + groupId, DEV_IP)).hasStatus(404);
        assertThat(post("/api/v1/request-groups/" + groupId + "/submit", DEV_IP, "{\"break_glass\":false}")).hasStatus(404);
        assertThat(contentOf(get("/api/v1/request-groups", DEV_IP))).doesNotContain("prod-bundle");
        assertThat(get("/api/v1/request-groups/" + groupId, PROD_IP)).hasStatus(200);
        assertThat(contentOf(get("/api/v1/request-groups", PROD_IP))).contains("prod-bundle");
    }

    @Test
    void resultsOfAnOutOfZoneQueryCannotBeExported() {
        var queryId = saveExecutedSelect(prodDatasource);
        enableZones(true);

        assertThat(get("/api/v1/queries/" + queryId + "/results/export", DEV_IP)).hasStatus(404);
        assertThat(get("/api/v1/queries/" + queryId + "/results/export-decision", DEV_IP)).hasStatus(404);
        assertThat(get("/api/v1/queries/" + queryId + "/results/export", PROD_IP)).hasStatus(200);
    }

    @Test
    void policiesOfAnOutOfZoneDatasourceCannotBeReadOrChanged() {
        enableZones(true);

        assertThat(get("/api/v1/datasources/" + prodDatasource.getId() + "/masking-policies", DEV_IP))
                .hasStatus(404);
        assertThat(delete("/api/v1/datasources/" + prodDatasource.getId() + "/masking-policies/"
                + UUID.randomUUID(), DEV_IP)).hasStatus(404);
        assertThat(get("/api/v1/datasources/" + devDatasource.getId() + "/masking-policies", DEV_IP))
                .hasStatus(200);
    }

    @Test
    void aDatasourceCannotBeMovedIntoAnUnreachableEnvironment() {
        enableZones(true);

        var moved = put("/api/v1/datasources/" + devDatasource.getId(), DEV_IP, "{\"environment\":\"PRODUCTION\"}");

        assertThat(moved).hasStatus(403);
        assertThat(contentOf(moved)).contains("NETWORK_ZONE_ENVIRONMENT_NOT_REACHABLE");
        assertThat(datasourceRepository.findById(devDatasource.getId()).orElseThrow().getEnvironment())
                .isEqualTo(DatasourceEnvironment.DEVELOPMENT);
        assertThat(put("/api/v1/datasources/" + devDatasource.getId(), DEV_IP,
                "{\"clear_environment\":true}")).hasStatus(403);
    }


    @Test
    void discoveryFindingsOfAnOutOfZoneDatasourceCannotBeReadOrDismissed() {
        var findingId = saveFinding(prodDatasource);
        enableZones(true);
        var base = "/api/v1/datasources/" + prodDatasource.getId() + "/discovery/findings";
        var dismiss = "{\"finding_ids\":[\"" + findingId + "\"],\"decision\":\"DISMISS\"}";

        assertThat(get(base, DEV_IP)).hasStatus(404);
        assertThat(post(base + "/bulk-decision", DEV_IP, dismiss)).hasStatus(404);
        assertThat(findingStatus(findingId)).isEqualTo("PENDING");
        assertThat(contentOf(get(base, PROD_IP))).contains(findingId.toString());
    }

    @Test
    void schemaDriftOfAnOutOfZoneDatasourceCannotBeListedOrAcknowledged() {
        var prodFinding = saveDriftFinding(prodDatasource);
        var devFinding = saveDriftFinding(devDatasource);
        enableZones(true);

        var scans = contentOf(get("/api/v1/schema-drift/scans", DEV_IP));
        assertThat(scans).contains(devDatasource.getId().toString())
                .doesNotContain(prodDatasource.getId().toString());
        var findings = contentOf(get("/api/v1/schema-drift/findings", DEV_IP));
        assertThat(findings).contains(devFinding.toString()).doesNotContain(prodFinding.toString())
                .contains("\"total_elements\":1");
        assertThat(post("/api/v1/schema-drift/findings/" + prodFinding + "/acknowledge", DEV_IP, "{}"))
                .hasStatus(404);
        assertThat(driftFindingStatus(prodFinding)).isEqualTo("OPEN");

        assertThat(contentOf(get("/api/v1/schema-drift/findings", PROD_IP))).contains(prodFinding.toString());
        assertThat(post("/api/v1/schema-drift/findings/" + prodFinding + "/acknowledge", PROD_IP, "{}"))
                .hasStatus(200);
        assertThat(driftFindingStatus(prodFinding)).isEqualTo("ACKNOWLEDGED");
    }

    @Test
    void anAddressThatReachesNothingListsNoSchemaDrift() {
        saveDriftFinding(devDatasource);
        enableZones(true);

        assertThat(contentOf(get("/api/v1/schema-drift/findings", UNMATCHED_IP)))
                .contains("\"total_elements\":0");
        assertThat(contentOf(get("/api/v1/schema-drift/scans", UNMATCHED_IP)))
                .contains("\"total_elements\":0");
    }

    @Test
    void aSchemaChangePromotionOfAnOutOfZoneDatasourceLooksLikeItDoesNotExist() {
        var changeSetId = saveChangeSet();
        var prodPromotion = savePromotion(changeSetId, prodDatasource);
        var devPromotion = savePromotion(changeSetId, devDatasource);
        enableZones(true);

        assertThat(get("/api/v1/schema-change-promotions/" + prodPromotion, DEV_IP)).hasStatus(404);
        assertThat(post("/api/v1/schema-change-promotions/" + prodPromotion + "/cancel", DEV_IP, "{}"))
                .hasStatus(404);
        // A promotion names its request group too; resolving it must not turn an in-zone read into an error.
        assertThat(get("/api/v1/schema-change-promotions/" + devPromotion, DEV_IP)).hasStatus(200);
        assertThat(contentOf(get("/api/v1/schema-change-sets/" + changeSetId + "/promotions", DEV_IP)))
                .contains(devPromotion.toString()).doesNotContain(prodPromotion.toString());
        assertThat(get("/api/v1/schema-change-promotions/" + prodPromotion, PROD_IP)).hasStatus(200);
    }

    @Test
    void aBreakGlassEventOfAnOutOfZoneDatasourceCannotBeAcknowledged() {
        var analyst = saveUser("analyst@example.com", UserRoleType.ANALYST);
        var eventId = saveBreakGlassEvent(prodDatasource, analyst);
        enableZones(true);
        var acknowledge = "/api/v1/admin/break-glass/" + eventId + "/acknowledge";

        assertThat(get("/api/v1/admin/break-glass/" + eventId, DEV_IP)).hasStatus(404);
        assertThat(post(acknowledge, DEV_IP, "{}")).hasStatus(404);
        assertThat(contentOf(get("/api/v1/admin/break-glass", DEV_IP))).doesNotContain(eventId.toString())
                .contains("\"total_elements\":0");
        assertThat(contentOf(get("/api/v1/admin/break-glass", PROD_IP))).contains(eventId.toString())
                .contains("\"total_elements\":1");
        assertThat(breakGlassStatus(eventId)).isEqualTo("PENDING_REVIEW");
        assertThat(post(acknowledge, PROD_IP, "{}")).hasStatus(200);
        assertThat(breakGlassStatus(eventId)).isEqualTo("REVIEWED");
    }

    /**
     * An erasure request is placed by the datasource it names, whoever asks: the requester reading
     * or cancelling their own request, and a reviewer deciding someone else's.
     */
    @Test
    void anErasureRequestOfAnOutOfZoneDatasourceCannotBeReadCancelledOrDecided() {
        var analyst = saveUser("analyst@example.com", UserRoleType.ANALYST);
        var analystToken = generateToken(analyst);
        var requestId = savePendingErasure(prodDatasource, analyst);
        enableZones(true);
        var own = "/api/v1/lifecycle/erasure-requests/" + requestId;
        var reject = "/api/v1/lifecycle/erasure-reviews/" + requestId + "/reject";

        assertThat(send(mvc.get().uri(own), analystToken, DEV_IP)).hasStatus(404);
        assertThat(send(mvc.post().uri(own + "/cancel"), analystToken, DEV_IP)).hasStatus(404);
        assertThat(post(reject, DEV_IP, "{}")).hasStatus(404);
        assertThat(erasureStatus(requestId)).isEqualTo("PENDING_REVIEW");

        assertThat(send(mvc.get().uri(own), analystToken, PROD_IP)).hasStatus(200);
        // Inside the zone the request is still only its requester's to read.
        assertThat(get(own, PROD_IP)).hasStatus(404);
        assertThat(post(reject, PROD_IP, "{}")).hasStatus(200);
        assertThat(erasureStatus(requestId)).isEqualTo("REJECTED");
    }

    @Test
    void theAccessRequestQueueIsNarrowedInTheQueryAndKeepsConnectorRequests() {
        var analyst = saveUser("analyst@example.com", UserRoleType.ANALYST);
        var devRequest = savePendingAccessRequest(analyst, devDatasource.getId(), null);
        var prodRequest = savePendingAccessRequest(analyst, prodDatasource.getId(), null);
        var connectorRequest = savePendingAccessRequest(analyst, null, UUID.randomUUID());
        enableZones(true);

        var queue = contentOf(get("/api/v1/admin/access-requests?size=1&page=0", DEV_IP))
                + contentOf(get("/api/v1/admin/access-requests?size=1&page=1", DEV_IP));

        assertThat(queue).contains(devRequest.toString(), connectorRequest.toString())
                .doesNotContain(prodRequest.toString()).contains("\"total_elements\":2");
    }

    /** Taking access away works from any network, and so does learning that some of it stays. */
    @Test
    void anAccessRequestForAnOutOfZoneDatasourceCanStillBeRevoked() {
        var analyst = saveUser("analyst@example.com", UserRoleType.ANALYST);
        grantRead(analyst, prodDatasource);
        var requestId = savePendingAccessRequest(analyst, prodDatasource.getId(), null);
        jdbcTemplate.update("""
                UPDATE access_grant_request SET status = 'APPROVED'::access_grant_status,
                    expires_at = now() + interval '1 hour', granted_permission_id = ? WHERE id = ?
                """, UUID.randomUUID(), requestId);
        enableZones(true);

        var revoked = post("/api/v1/admin/access-requests/" + requestId + "/revoke", DEV_IP, "{}");

        assertThat(revoked).hasStatus(200);
        assertThat(contentOf(revoked)).contains("\"resulting_status\":\"REVOKED\"",
                "\"permission_retained\":true", "\"permission_outcome\":\"KEPT_AS_ADMIN_GRANT\"");
    }

    @Test
    void aNonAdminIsRestrictedEvenWhenAdminsAreExempt() {
        var analyst = saveUser("analyst@example.com", UserRoleType.ANALYST);
        grantRead(analyst, devDatasource);
        grantRead(analyst, prodDatasource);
        var devQuery = saveExecutedSelect(devDatasource, analyst);
        var prodQuery = saveExecutedSelect(prodDatasource, analyst);
        enableZones(false);
        var token = generateToken(analyst);

        assertThat(contentOf(send(mvc.get().uri("/api/v1/datasources"), token, DEV_IP)))
                .contains("dev-orders").doesNotContain("prod-orders");
        assertThat(contentOf(send(mvc.get().uri("/api/v1/queries"), token, DEV_IP)))
                .contains(devQuery.toString()).doesNotContain(prodQuery.toString());
        var submit = "{\"datasource_id\":\"" + prodDatasource.getId() + "\",\"sql\":\"SELECT 1\"}";
        assertThat(send(mvc.post().uri("/api/v1/queries").contentType(MediaType.APPLICATION_JSON)
                .content(submit), token, DEV_IP)).hasStatus(404);
    }

    @Test
    void theCallersOwnAccessListsOnlyTheZone() {
        var analyst = saveUser("analyst@example.com", UserRoleType.ANALYST);
        grantRead(analyst, devDatasource);
        grantRead(analyst, prodDatasource);
        enableZones(false);
        var token = generateToken(analyst);

        assertThat(contentOf(send(mvc.get().uri("/api/v1/me/access"), token, DEV_IP)))
                .contains("dev-orders").doesNotContain("prod-orders");
        assertThat(send(mvc.get().uri("/api/v1/me/access/datasources/" + devDatasource.getId()),
                token, DEV_IP)).hasStatus(200);
        assertThat(send(mvc.get().uri("/api/v1/me/access/datasources/" + prodDatasource.getId()),
                token, DEV_IP)).hasStatus(404);
    }

    @Test
    void theReviewQueueOnlyListsQueriesOfTheZone() {
        var analyst = saveUser("analyst@example.com", UserRoleType.ANALYST);
        var devQuery = savePendingReview(devDatasource, analyst);
        var prodQuery = savePendingReview(prodDatasource, analyst);
        enableZones(true);

        var queue = contentOf(get("/api/v1/reviews/pending", DEV_IP));

        assertThat(queue).contains(devQuery.toString()).doesNotContain(prodQuery.toString());
    }

    @Test
    void everyPageOfAFilteredListHoldsOnlyTheZone() {
        saveDatasource("dev-billing", DatasourceEnvironment.DEVELOPMENT);
        enableZones(true);

        var first = contentOf(get("/api/v1/datasources?size=1&page=0", DEV_IP));
        var second = contentOf(get("/api/v1/datasources?size=1&page=1", DEV_IP));
        var third = contentOf(get("/api/v1/datasources?size=1&page=2", DEV_IP));

        assertThat(first + second).contains("dev-orders", "dev-billing").doesNotContain("prod-orders");
        assertThat(first).contains("\"total_elements\":2");
        assertThat(third).doesNotContain("dev-orders", "dev-billing", "prod-orders");
    }

    @Test
    void aTrustedProxyForwardsTheClientAddressAndAnyOtherPeerDoesNot() {
        enableZones(true, List.of("10.0.0.5/32"));

        assertThat(contentOf(viaPeer("10.0.0.5", DEV_IP)))
                .contains("dev-orders").doesNotContain("prod-orders");
        assertThat(contentOf(viaPeer("10.0.0.5", PROD_IP)))
                .contains("prod-orders").doesNotContain("dev-orders");
        assertThat(contentOf(viaPeer("198.51.100.9", DEV_IP)))
                .doesNotContain("dev-orders").doesNotContain("prod-orders");
    }

    @Test
    void anApiKeyIsClassifiedLikeASession() {
        var analyst = saveUser("analyst@example.com", UserRoleType.ANALYST);
        grantRead(analyst, devDatasource);
        grantRead(analyst, prodDatasource);
        var key = apiKeyService.issue(analyst.getId(), org.getId(), "ci", null).rawKey();
        enableZones(false);

        var listed = mvc.get().uri("/api/v1/datasources").header("X-API-Key", key)
                .with(request -> {
                    request.setRemoteAddr(DEV_IP);
                    return request;
                })
                .exchange();

        assertThat(listed).hasStatus(200);
        assertThat(contentOf(listed)).contains("dev-orders").doesNotContain("prod-orders");
    }

    @Test
    void callAsClassifiesByTheGivenClient() {
        enableZones(true);
        var claims = JwtClaims.forSystemRole(admin.getId(), admin.getEmail(), UserRoleType.ADMIN, org.getId());
        var fromDev = new NetworkZoneClient(DEV_IP, List.of());
        var fromProd = new NetworkZoneClient(PROD_IP, List.of());

        assertThatThrownBy(() -> networkZones.callAs(fromDev, claims,
                () -> datasourceAdminService.getForAdmin(prodDatasource.getId(), org.getId())))
                .isInstanceOf(DatasourceNotFoundException.class);
        assertThat(networkZones.callAs(fromProd, claims,
                () -> datasourceAdminService.getForAdmin(prodDatasource.getId(), org.getId())).name())
                .isEqualTo("prod-orders");
    }

    // The datasources point at nope.invalid: anything that actually ran would end FAILED.
    @Test
    void anApprovedQueryOfAnOutOfZoneDatasourceCannotBeExecuted() {
        var queryId = saveApproved(prodDatasource);
        enableZones(true);

        assertThat(get("/api/v1/queries/" + queryId, PROD_IP)).as("readable inside the zone").hasStatus(200);
        assertThat(post("/api/v1/queries/" + queryId + "/execute", DEV_IP, "{}")).hasStatus(404);
        var stored = queryRequestRepository.findById(queryId).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(QueryStatus.APPROVED);
        assertThat(stored.getExecutionStartedAt()).isNull();
    }

    @Test
    void anApprovedRequestGroupTouchingAnOutOfZoneDatasourceCannotBeExecuted() {
        var groupId = saveApprovedGroup(prodDatasource);
        enableZones(true);

        assertThat(get("/api/v1/request-groups/" + groupId, PROD_IP)).as("readable inside the zone").hasStatus(200);
        assertThat(post("/api/v1/request-groups/" + groupId + "/execute", DEV_IP, "{}")).hasStatus(404);
        assertThat(jdbcTemplate.queryForObject("SELECT status::text FROM request_groups WHERE id = ?",
                String.class, groupId)).isEqualTo("APPROVED");
        assertThat(jdbcTemplate.queryForObject("SELECT status::text FROM request_group_items WHERE group_id = ?",
                String.class, groupId)).isEqualTo("PENDING");
    }

    @Test
    void breakGlassOnAnOutOfZoneDatasourceIsRefusedBeforeAnythingIsRecorded() {
        grant(admin, prodDatasource, true);
        enableZones(true);
        var body = "{\"datasource_id\":\"" + prodDatasource.getId()
                + "\",\"sql\":\"SELECT 1\",\"justification\":\"outage\"}";

        var refused = post("/api/v1/queries/break-glass", DEV_IP, body);
        assertThat(refused).hasStatus(404);
        assertThat(contentOf(refused)).contains("DATASOURCE_NOT_FOUND");
        assertThat(get("/api/v1/datasources/" + prodDatasource.getId(), PROD_IP)).as("visible inside the zone")
                .hasStatus(200);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM query_requests WHERE datasource_id = ?",
                Integer.class, prodDatasource.getId())).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM break_glass_events WHERE datasource_id = ?",
                Integer.class, prodDatasource.getId())).isZero();
    }

    @Test
    void aReportOverEveryDatasourceIsRefusedWhenTheZoneDoesNotReachThemAll() {
        enableZones(true);
        var now = Instant.now();
        var report = "/api/v1/admin/compliance/reports/classified-access?from=" + now.minus(Duration.ofDays(30))
                + "&to=" + now;

        var refused = get(report, DEV_IP);
        assertThat(refused).hasStatus(403);
        assertThat(contentOf(refused)).contains("NETWORK_ZONE_INCOMPLETE_SCOPE");
        assertThat(get(report + "&datasourceId=" + devDatasource.getId(), DEV_IP)).hasStatus(200);
        assertThat(get("/api/v1/queries/export.csv", DEV_IP)).hasStatus(403);
        assertThat(get("/api/v1/queries/export.csv?datasource_id=" + devDatasource.getId(), DEV_IP))
                .hasStatus(200);
    }

    private void enableZones(boolean restrictAdmins) {
        enableZones(restrictAdmins, List.of());
    }

    private void enableZones(boolean restrictAdmins, List<String> trustedProxies) {
        settingsService.update(org.getId(), new NetworkZoneSettings(true, restrictAdmins, trustedProxies,
                List.of(new NetworkZoneRule("dev", List.of("172.20.0.0/16"), List.of("DEVELOPMENT")),
                        new NetworkZoneRule("prod", List.of("172.30.0.0/16"), List.of("PRODUCTION"))),
                List.of(), null, null), admin.getId(), null);
    }

    private MvcTestResult get(String uri, String clientIp) {
        return mvc.get().uri(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .with(request -> {
                    request.setRemoteAddr(clientIp);
                    return request;
                })
                .exchange();
    }

    private MvcTestResult post(String uri, String clientIp, String body) {
        return mvc.post().uri(uri).contentType(MediaType.APPLICATION_JSON).content(body)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .with(request -> {
                    request.setRemoteAddr(clientIp);
                    return request;
                })
                .exchange();
    }

    private MvcTestResult put(String uri, String clientIp, String body) {
        return mvc.put().uri(uri).contentType(MediaType.APPLICATION_JSON).content(body)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .with(request -> {
                    request.setRemoteAddr(clientIp);
                    return request;
                })
                .exchange();
    }

    private MvcTestResult delete(String uri, String clientIp) {
        return mvc.delete().uri(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .with(request -> {
                    request.setRemoteAddr(clientIp);
                    return request;
                })
                .exchange();
    }


    private MvcTestResult send(MockMvcTester.MockMvcRequestBuilder request, String token, String clientIp) {
        return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .with(r -> {
                    r.setRemoteAddr(clientIp);
                    return r;
                })
                .exchange();
    }

    private MvcTestResult viaPeer(String peer, String forwardedFor) {
        return mvc.get().uri("/api/v1/datasources")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .header("X-Forwarded-For", forwardedFor)
                .with(request -> {
                    request.setRemoteAddr(peer);
                    return request;
                })
                .exchange();
    }

    private void grantRead(UserEntity user, DatasourceEntity datasource) {
        grant(user, datasource, false);
    }

    private void grant(UserEntity user, DatasourceEntity datasource, boolean breakGlass) {
        var permission = new DatasourceUserPermissionEntity();
        permission.setId(UUID.randomUUID());
        permission.setDatasource(datasource);
        permission.setUser(user);
        permission.setCanRead(true);
        permission.setCanBreakGlass(breakGlass);
        permission.setCreatedBy(admin);
        permissionRepository.save(permission);
    }

    private UUID saveApproved(DatasourceEntity datasource) {
        var query = new QueryRequestEntity();
        query.setId(UUID.randomUUID());
        query.setDatasource(datasource);
        query.setSubmittedBy(admin);
        query.setSqlText("SELECT id FROM orders");
        query.setQueryType(QueryType.SELECT);
        query.setStatus(QueryStatus.APPROVED);
        query.setSubmissionReason(SubmissionReason.USER_SUBMITTED);
        query.setCreatedAt(Instant.now());
        query.setUpdatedAt(Instant.now());
        queryRequestRepository.save(query);
        return query.getId();
    }

    private UUID saveApprovedGroup(DatasourceEntity datasource) {
        var groupId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO request_groups (id, organization_id, name, status, submitted_by)
                VALUES (?, ?, 'prod bundle', 'APPROVED'::request_group_status, ?)
                """, groupId, org.getId(), admin.getId());
        jdbcTemplate.update("""
                INSERT INTO request_group_items (id, group_id, sequence_order, target_kind, datasource_id,
                    sql_text, query_type)
                VALUES (?, ?, 0, 'QUERY'::request_group_target_kind, ?, 'SELECT 1', 'SELECT'::query_type)
                """, UUID.randomUUID(), groupId, datasource.getId());
        return groupId;
    }

    private UUID savePendingReview(DatasourceEntity datasource, UserEntity submitter) {
        var query = new QueryRequestEntity();
        query.setId(UUID.randomUUID());
        query.setDatasource(datasource);
        query.setSubmittedBy(submitter);
        query.setSqlText("UPDATE orders SET status = 'x' WHERE id = 1");
        query.setQueryType(QueryType.UPDATE);
        query.setStatus(QueryStatus.PENDING_REVIEW);
        query.setSubmissionReason(SubmissionReason.USER_SUBMITTED);
        query.setCreatedAt(Instant.now());
        query.setUpdatedAt(Instant.now());
        queryRequestRepository.save(query);
        return query.getId();
    }

    private UUID saveFinding(DatasourceEntity datasource) {
        var id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO discovery_finding (id, organization_id, datasource_id, table_name, column_name,
                    classification, detector, confidence, first_detected_at, last_detected_at)
                VALUES (?, ?, ?, 'customers', 'email', 'PII'::data_classification,
                    'EMAIL'::discovery_detector, 90, now(), now())
                """, id, org.getId(), datasource.getId());
        return id;
    }

    private String findingStatus(UUID findingId) {
        return jdbcTemplate.queryForObject("SELECT status::text FROM discovery_finding WHERE id = ?",
                String.class, findingId);
    }

    private UUID saveDriftFinding(DatasourceEntity datasource) {
        var scanId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO schema_drift_scans (id, organization_id, pipeline_id, environment_id, datasource_id,
                    baseline, finished_at, findings_count)
                VALUES (?, ?, ?, ?, ?, 'PREVIOUS_ENVIRONMENT'::schema_drift_baseline, now(), 1)
                """, scanId, org.getId(), UUID.randomUUID(), UUID.randomUUID(), datasource.getId());
        var findingId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO schema_drift_findings (id, organization_id, scan_id, environment_id, object_path,
                    finding_kind, expected_value, actual_value)
                SELECT ?, organization_id, id, environment_id, 'public.orders.status',
                    'TYPE_MISMATCH'::schema_drift_finding_kind, 'varchar(20)', 'text'
                FROM schema_drift_scans WHERE id = ?
                """, findingId, scanId);
        return findingId;
    }

    private String driftFindingStatus(UUID findingId) {
        return jdbcTemplate.queryForObject("SELECT status::text FROM schema_drift_findings WHERE id = ?",
                String.class, findingId);
    }

    private UUID saveChangeSet() {
        var changeSetId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO schema_change_sets (id, organization_id, pipeline_id, name)
                VALUES (?, ?, ?, 'add-status-index')
                """, changeSetId, org.getId(), UUID.randomUUID());
        return changeSetId;
    }

    private UUID savePromotion(UUID changeSetId, DatasourceEntity datasource) {
        var groupId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO request_groups (id, organization_id, name, status, submitted_by)
                VALUES (?, ?, 'schema change', 'PENDING_REVIEW'::request_group_status, ?)
                """, groupId, org.getId(), admin.getId());
        var promotionId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO schema_change_set_promotions (id, organization_id, change_set_id, environment_id,
                    datasource_id, request_group_id, status, statements_checksum)
                VALUES (?, ?, ?, ?, ?, ?, 'IN_REVIEW'::schema_change_promotion_status, ?)
                """, promotionId, org.getId(), changeSetId, UUID.randomUUID(), datasource.getId(), groupId,
                "0".repeat(64));
        return promotionId;
    }

    private UUID saveBreakGlassEvent(DatasourceEntity datasource, UserEntity submitter) {
        var queryId = saveExecutedSelect(datasource, submitter);
        var id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO break_glass_events (id, query_request_id, organization_id, datasource_id,
                    submitted_by, justification)
                VALUES (?, ?, ?, ?, ?, 'outage')
                """, id, queryId, org.getId(), datasource.getId(), submitter.getId());
        return id;
    }

    private UUID savePendingAccessRequest(UserEntity requester, UUID datasourceId, UUID connectorId) {
        var id = UUID.randomUUID();
        // connector_id is a bare UUID, so a connector request needs no api_connectors row.
        jdbcTemplate.update("""
                INSERT INTO access_grant_request (id, organization_id, requester_id, datasource_id, connector_id,
                    can_read, requested_duration, status)
                VALUES (?, ?, ?, ?, ?, true, 'PT4H', 'PENDING'::access_grant_status)
                """, id, org.getId(), requester.getId(), datasourceId, connectorId);
        return id;
    }

    private UUID savePendingErasure(DatasourceEntity datasource, UserEntity requester) {
        var id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO deletion_requests (id, organization_id, datasource_id, subject_type,
                    subject_identifier, status, requested_by)
                VALUES (?, ?, ?, 'EMAIL'::lifecycle_subject_type, 'subject@example.com',
                    'PENDING_REVIEW'::erasure_status, ?)
                """, id, org.getId(), datasource.getId(), requester.getId());
        return id;
    }

    private String erasureStatus(UUID requestId) {
        return jdbcTemplate.queryForObject("SELECT status::text FROM deletion_requests WHERE id = ?",
                String.class, requestId);
    }

    private String breakGlassStatus(UUID eventId) {
        return jdbcTemplate.queryForObject("SELECT status::text FROM break_glass_events WHERE id = ?",
                String.class, eventId);
    }

    private static String groupBody(String name, UUID datasourceId) {
        return """
                {"name":"%s","items":[{"target_kind":"QUERY","datasource_id":"%s","sql_text":"SELECT 1","transactional":false}]}
                """.formatted(name, datasourceId);
    }

    private static String jsonId(String json) {
        var start = json.indexOf("\"id\":\"") + 6;
        return json.substring(start, json.indexOf('"', start));
    }

    private UUID saveExecutedSelect(DatasourceEntity datasource) {
        return saveExecutedSelect(datasource, admin);
    }

    private UUID saveExecutedSelect(DatasourceEntity datasource, UserEntity submitter) {
        var query = new QueryRequestEntity();
        query.setId(UUID.randomUUID());
        query.setDatasource(datasource);
        query.setSubmittedBy(submitter);
        query.setSqlText("SELECT id FROM orders");
        query.setQueryType(QueryType.SELECT);
        query.setStatus(QueryStatus.EXECUTED);
        query.setSubmissionReason(SubmissionReason.USER_SUBMITTED);
        query.setCreatedAt(Instant.now());
        query.setUpdatedAt(Instant.now());
        queryRequestRepository.save(query);
        resultPersistenceService.save(new QueryResultPersistenceService.SaveResultCommand(query.getId(),
                "[{\"name\":\"id\",\"type\":\"integer\"}]", "[[1]]", 1, false, null, 5));
        querySnapshotService.recordOnExecution(query.getId(), query.getSqlText());
        return query.getId();
    }

    private static String contentOf(MvcTestResult result) {
        try {
            return result.getResponse().getContentAsString();
        } catch (UnsupportedEncodingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private void cleanUp() {
        jdbcTemplate.execute("TRUNCATE query_requests, request_groups, access_grant_request CASCADE");
        // No foreign key to organizations: bare ids, removed explicitly.
        jdbcTemplate.execute("TRUNCATE schema_drift_scans, schema_change_sets, deletion_requests CASCADE");
        settingsRepository.deleteAll();
        jdbcTemplate.execute("TRUNCATE api_keys CASCADE");
        permissionRepository.deleteAll();
        datasourceRepository.deleteAll();
        userRepository.deleteAll();
        organizationRepository.deleteAll();
    }

    private DatasourceEntity saveDatasource(String name, DatasourceEnvironment environment) {
        var ds = new DatasourceEntity();
        ds.setId(UUID.randomUUID());
        ds.setOrganization(org);
        ds.setName(name);
        ds.setDbType(DbType.POSTGRESQL);
        ds.setHost("nope.invalid");
        ds.setPort(65000);
        ds.setDatabaseName("appdb");
        ds.setUsername("svc");
        ds.setPasswordEncrypted(encryptionService.encrypt("seed-password"));
        ds.setSslMode(SslMode.DISABLE);
        ds.setConnectionPoolSize(10);
        ds.setMaxRowsPerQuery(1000);
        ds.setRequireReviewReads(false);
        ds.setRequireReviewWrites(true);
        ds.setAiAnalysisEnabled(false);
        ds.setActive(true);
        ds.setEnvironment(environment);
        return datasourceRepository.save(ds);
    }

    private UserEntity saveUser(String email, UserRoleType role) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail(email);
        user.setDisplayName(role.name());
        user.setPasswordHash("hashed");
        user.setRole(role);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(org);
        return userRepository.save(user);
    }

    private String generateToken(UserEntity entity) {
        var view = new UserView(entity.getId(), entity.getEmail(), entity.getDisplayName(), entity.getRole(),
                entity.getOrganization().getId(), entity.isActive(), entity.getAuthProvider(),
                entity.getPasswordHash(), entity.getLastLoginAt(), entity.getPreferredLanguage(),
                entity.isTotpEnabled(), entity.getCreatedAt());
        return jwtService.generateAccessToken(view);
    }
}
