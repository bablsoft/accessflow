package com.bablsoft.accessflow.attestation;

import com.bablsoft.accessflow.apigov.api.ApiConnectorAdminService;
import com.bablsoft.accessflow.apigov.api.ApiOperation;
import com.bablsoft.accessflow.apigov.api.GrantApiConnectorPermissionCommand;
import com.bablsoft.accessflow.attestation.api.AttestationCampaignView;
import com.bablsoft.accessflow.core.api.SystemRolePermissions;
import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.attestation.api.AttestationCampaignAdminService;
import com.bablsoft.accessflow.attestation.api.AttestationCampaignScope;
import com.bablsoft.accessflow.attestation.api.AttestationCampaignStatus;
import com.bablsoft.accessflow.attestation.api.AttestationEvidenceExportService;
import com.bablsoft.accessflow.attestation.api.AttestationItemDecision;
import com.bablsoft.accessflow.attestation.api.AttestationItemView;
import com.bablsoft.accessflow.attestation.api.AttestationLifecycleService;
import com.bablsoft.accessflow.attestation.api.AttestationPendingDefault;
import com.bablsoft.accessflow.attestation.api.AttestationReviewService;
import com.bablsoft.accessflow.attestation.api.AttestationReviewService.ReviewerContext;
import com.bablsoft.accessflow.attestation.api.CreateAttestationCampaignCommand;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CreatePermissionCommand;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceUserPermissionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static com.bablsoft.accessflow.ListOrderTestSupport.readAllPages;
import static com.bablsoft.accessflow.ListOrderTestSupport.shareCreationTime;
import static com.bablsoft.accessflow.ListOrderTestSupport.sortByKey;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class AttestationLifecycleIntegrationTest {

    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired DatasourceUserPermissionRepository permissionRepository;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired DatasourceAdminService datasourceAdminService;
    @Autowired AttestationCampaignAdminService adminService;
    @Autowired AttestationLifecycleService lifecycleService;
    @Autowired AttestationReviewService reviewService;
    @Autowired AttestationEvidenceExportService evidenceExportService;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired ApiConnectorAdminService apiConnectorAdminService;
    @Autowired ObjectMapper objectMapper;

    private OrganizationEntity organization;
    private UserEntity admin;
    private UserEntity subjectA;
    private UserEntity subjectB;
    private DatasourceEntity datasource;

    @BeforeEach
    void setUp() {
        cleanup();
        organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName("Primary");
        organization.setSlug("primary-" + UUID.randomUUID());
        organizationRepository.save(organization);

        admin = user("admin", UserRoleType.ADMIN);
        subjectA = user("subjectA", UserRoleType.ANALYST);
        subjectB = user("subjectB", UserRoleType.ANALYST);

        datasource = new DatasourceEntity();
        datasource.setId(UUID.randomUUID());
        datasource.setOrganization(organization);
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
        datasource.setRequireReviewWrites(false);
        datasource.setAiAnalysisEnabled(false);
        datasource.setActive(true);
        datasourceRepository.save(datasource);

        grant(subjectA);
        grant(subjectB);
    }

    @AfterEach
    void cleanup() {
        if (organization != null) {
            // Connector grants and schemas cascade with their connector.
            jdbcTemplate.update("DELETE FROM api_connectors WHERE organization_id = ?",
                    organization.getId());
            // Group grants reference users through created_by, so they go before deleteAll.
            jdbcTemplate.update("DELETE FROM datasource_group_permissions WHERE organization_id = ?",
                    organization.getId());
            jdbcTemplate.update("DELETE FROM user_groups WHERE organization_id = ?",
                    organization.getId());
        }
        jdbcTemplate.update("DELETE FROM attestation_item");
        jdbcTemplate.update("DELETE FROM attestation_campaign");
        jdbcTemplate.update("DELETE FROM user_notifications");
        jdbcTemplate.update("DELETE FROM audit_log");
        permissionRepository.deleteAll();
        datasourceRepository.deleteAll();
        userRepository.deleteAll();
        organizationRepository.deleteAll();
    }

    private UserEntity user(String name, UserRoleType role) {
        var u = new UserEntity();
        u.setId(UUID.randomUUID());
        u.setEmail(name + "-" + UUID.randomUUID() + "@example.com");
        u.setDisplayName(name);
        u.setPasswordHash("hash");
        u.setRole(role);
        u.setAuthProvider(AuthProviderType.LOCAL);
        u.setActive(true);
        u.setOrganization(organization);
        return userRepository.save(u);
    }

    private void grant(UserEntity subject) {
        datasourceAdminService.grantPermission(datasource.getId(), organization.getId(),
                admin.getId(), new CreatePermissionCommand(subject.getId(), true, false, false,
                        false, null, null, List.of("public"), null, null, null, null, null, List.of(), null, null));
    }

    private UUID connectorWithCatalog(String... operationIds) {
        var connectorId = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO api_connectors (id, organization_id, name, protocol, base_url) "
                + "VALUES (?, ?, ?, 'REST'::api_protocol, 'https://api.example.com')",
                connectorId, organization.getId(), "Billing-" + connectorId);
        var ops = java.util.Arrays.stream(operationIds)
                .map(id -> new ApiOperation(id, "GET", "/" + id, null, false, null, null))
                .toList();
        jdbcTemplate.update("INSERT INTO api_schemas (id, connector_id, schema_type, parsed_operations, "
                + "created_at) VALUES (?, ?, 'OPENAPI'::api_schema_type, ?::jsonb, now())",
                UUID.randomUUID(), connectorId, objectMapper.writeValueAsString(ops));
        return connectorId;
    }

    @Test
    void connectorCampaignFlagsRemovedOperationsAndRevokesTheConnectorGrant() {
        var connectorId = connectorWithCatalog("getInvoice", "listInvoices");
        apiConnectorAdminService.grantPermission(connectorId, organization.getId(), admin.getId(),
                new GrantApiConnectorPermissionCommand(subjectA.getId(), true, false, false, true,
                        null, List.of("getInvoice", "legacyExport"), List.of()));
        apiConnectorAdminService.grantPermission(connectorId, organization.getId(), admin.getId(),
                new GrantApiConnectorPermissionCommand(subjectB.getId(), true, true, false, false,
                        null, List.of(), List.of()));
        var now = Instant.now();
        var campaign = adminService.create(new CreateAttestationCampaignCommand(
                organization.getId(), admin.getId(), "API review", null,
                AttestationCampaignScope.CONNECTOR, null, AttestationPendingDefault.KEEP, now,
                now.plus(7, ChronoUnit.DAYS), connectorId));
        assertThat(campaign.connectorId()).isEqualTo(connectorId);

        var opened = adminService.openNow(campaign.id(), organization.getId());
        assertThat(opened.totalItems()).isEqualTo(2);
        assertThat(opened.connectorName()).startsWith("Billing-");

        var items = adminService.listItems(campaign.id(), organization.getId(),
                PageRequest.of(0, 50)).content();
        var itemA = items.stream().filter(i -> i.subjectUserId().equals(subjectA.getId()))
                .findFirst().orElseThrow();
        var itemB = items.stream().filter(i -> i.subjectUserId().equals(subjectB.getId()))
                .findFirst().orElseThrow();
        assertThat(itemA.isConnectorItem()).isTrue();
        assertThat(itemA.datasourceId()).isNull();
        assertThat(itemA.canOverrideVariables()).isTrue();
        assertThat(itemA.allowedOperations()).containsExactly("getInvoice", "legacyExport");
        assertThat(itemA.removedOperations()).containsExactly("legacyExport");
        // An empty allow-list means every operation, so it can never name a removed one.
        assertThat(itemB.removedOperations()).isEmpty();

        // No plan on the connector → org admins attest it.
        var reviewer = new ReviewerContext(admin.getId(), organization.getId(), "ADMIN",
                SystemRolePermissions.of(UserRoleType.ADMIN));
        var worklist = reviewService.listPendingForReviewer(reviewer, PageRequest.of(0, 50))
                .content();
        assertThat(worklist).extracting(AttestationItemView::id)
                .contains(itemA.id(), itemB.id());
        reviewService.revoke(itemA.id(), reviewer, "uses a removed operation");
        reviewService.certify(itemB.id(), reviewer, "still needed");

        assertThat(apiConnectorAdminService.listPermissions(connectorId, organization.getId()))
                .extracting(p -> p.userId()).containsExactly(subjectB.getId());

        var csv = new String(evidenceExportService.export(campaign.id(), organization.getId())
                .content(), StandardCharsets.UTF_8);
        assertThat(csv).contains("removed_operations").contains("getInvoice;legacyExport");
    }

    /**
     * A connector grant gone out-of-band, and a connector deleted mid-campaign, must not stop a
     * REVOKE-default close: apigov's revoke throws inside its own transaction, so the attestation
     * side checks for the grant first instead of catching that throw.
     */
    @Test
    void revokeDefaultCloseSurvivesAnAbsentGrantAndADeletedConnector() {
        var goneGrantConnector = connectorWithCatalog("getInvoice");
        var deletedConnector = connectorWithCatalog("getInvoice");
        var grant = apiConnectorAdminService.grantPermission(goneGrantConnector, organization.getId(),
                admin.getId(), new GrantApiConnectorPermissionCommand(subjectA.getId(), true, false,
                        false, false, null, List.of(), List.of()));
        apiConnectorAdminService.grantPermission(deletedConnector, organization.getId(),
                admin.getId(), new GrantApiConnectorPermissionCommand(subjectB.getId(), true, false,
                        false, false, null, List.of(), List.of()));
        var now = Instant.now();
        var campaign = adminService.create(new CreateAttestationCampaignCommand(
                organization.getId(), admin.getId(), "All APIs", null,
                AttestationCampaignScope.ORGANIZATION_CONNECTORS, null,
                AttestationPendingDefault.REVOKE, now, now.plus(7, ChronoUnit.DAYS), null));
        assertThat(adminService.openNow(campaign.id(), organization.getId()).totalItems())
                .isEqualTo(2);

        apiConnectorAdminService.revokePermission(goneGrantConnector, organization.getId(),
                grant.id());
        jdbcTemplate.update("DELETE FROM api_connectors WHERE id = ?", deletedConnector);

        assertThat(lifecycleService.closeCampaign(campaign.id())).isTrue();
        var closed = adminService.get(campaign.id(), organization.getId());
        assertThat(closed.status()).isEqualTo(AttestationCampaignStatus.CLOSED);
        assertThat(closed.revokedItems()).isEqualTo(2);
    }

    @Test
    void connectorCampaignOpensEmptyWhenItsConnectorWasDeleted() {
        var connectorId = connectorWithCatalog("getInvoice");
        apiConnectorAdminService.grantPermission(connectorId, organization.getId(), admin.getId(),
                new GrantApiConnectorPermissionCommand(subjectA.getId(), true, false, false, false,
                        null, List.of(), List.of()));
        var now = Instant.now();
        var campaign = adminService.create(new CreateAttestationCampaignCommand(
                organization.getId(), admin.getId(), "Gone", null,
                AttestationCampaignScope.CONNECTOR, null, AttestationPendingDefault.KEEP, now,
                now.plus(7, ChronoUnit.DAYS), connectorId));
        jdbcTemplate.update("DELETE FROM api_connectors WHERE id = ?", connectorId);

        assertThat(lifecycleService.openCampaign(campaign.id())).isTrue();
        var opened = adminService.get(campaign.id(), organization.getId());
        assertThat(opened.status()).isEqualTo(AttestationCampaignStatus.OPEN);
        assertThat(opened.totalItems()).isZero();
        assertThat(opened.connectorName()).isEqualTo(connectorId.toString());
    }

    @Test
    void campaignsPageNewestFirstThenById() {
        var ids = IntStream.range(0, 7).mapToObj(i -> scheduledCampaign("Campaign " + i)).toList();
        var expected = shareCreationTime(jdbcTemplate, "attestation_campaign", "id", ids);

        assertThat(readAllPages(page -> adminService.list(organization.getId(), null, page),
                AttestationCampaignView::id)).containsExactlyElementsOf(expected);
        assertThat(readAllPages(page -> adminService.list(organization.getId(),
                AttestationCampaignStatus.SCHEDULED, page), AttestationCampaignView::id))
                .containsExactlyElementsOf(expected);
    }

    @Test
    void campaignItemsPageNeverUsedFirstThenLongestIdleThenById() {
        var campaignId = scheduledCampaign("Items");
        var expected = new ArrayList<UUID>();
        for (int i = 0; i < 5; i++) {
            expected.add(UUID.randomUUID());
        }
        sortByKey(expected);
        var longestIdle = UUID.randomUUID();
        var recentlyUsed = UUID.randomUUID();
        insertItem(campaignId, recentlyUsed, Instant.parse("2026-06-01T00:00:00Z"));
        insertItem(campaignId, longestIdle, Instant.parse("2026-01-01T00:00:00Z"));
        expected.reversed().forEach(id -> insertItem(campaignId, id, null));
        expected.add(longestIdle);
        expected.add(recentlyUsed);

        assertThat(readAllPages(page -> adminService.listItems(campaignId, organization.getId(), page),
                AttestationItemView::id)).containsExactlyElementsOf(expected);
    }

    private UUID scheduledCampaign(String name) {
        return adminService.create(new CreateAttestationCampaignCommand(
                organization.getId(), admin.getId(), name, null,
                AttestationCampaignScope.ORGANIZATION, null, AttestationPendingDefault.KEEP,
                Instant.now(), Instant.now().plus(1, ChronoUnit.DAYS))).id();
    }

    private void insertItem(UUID campaignId, UUID itemId, Instant usageLastUsedAt) {
        jdbcTemplate.update("INSERT INTO attestation_item (id, campaign_id, organization_id, permission_id, "
                + "datasource_id, subject_user_id, subject_user_email, permission_snapshot, "
                + "usage_last_used_at) VALUES (?, ?, ?, ?, ?, ?, 'x@example.com', '{}'::jsonb, ?)",
                itemId, campaignId, organization.getId(), UUID.randomUUID(), datasource.getId(),
                subjectA.getId(), usageLastUsedAt == null ? null : Timestamp.from(usageLastUsedAt));
    }

    @Test
    void attestationItemRejectsARowNamingBothOrNeitherTarget() {
        var campaign = adminService.create(new CreateAttestationCampaignCommand(
                organization.getId(), admin.getId(), "Constraint", null,
                AttestationCampaignScope.ORGANIZATION, null, AttestationPendingDefault.KEEP,
                Instant.now(), Instant.now().plus(1, ChronoUnit.DAYS)));
        var insert = "INSERT INTO attestation_item (id, campaign_id, organization_id, permission_id, "
                + "datasource_id, connector_id, subject_user_id, subject_user_email, "
                + "permission_snapshot) VALUES (?, ?, ?, ?, ?, ?, ?, 'x@example.com', '{}'::jsonb)";
        assertThatThrownBy(() -> jdbcTemplate.update(insert, UUID.randomUUID(), campaign.id(),
                organization.getId(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                subjectA.getId())).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbcTemplate.update(insert, UUID.randomUUID(), campaign.id(),
                organization.getId(), UUID.randomUUID(), null, null, subjectA.getId()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void openSnapshotsGrantsReviewerCertifiesAndRevokesThenEvidenceExports() {
        var now = Instant.now();
        var campaign = adminService.create(new CreateAttestationCampaignCommand(
                organization.getId(), admin.getId(), "Quarterly review", "Q3",
                AttestationCampaignScope.DATASOURCE, datasource.getId(),
                AttestationPendingDefault.KEEP, now, now.plus(7, ChronoUnit.DAYS)));

        // Open → two items snapshotted, one per granted subject
        var opened = adminService.openNow(campaign.id(), organization.getId());
        assertThat(opened.status()).isEqualTo(AttestationCampaignStatus.OPEN);
        assertThat(opened.totalItems()).isEqualTo(2);

        var items = adminService.listItems(campaign.id(), organization.getId(),
                PageRequest.of(0, 50)).content();
        assertThat(items).hasSize(2);
        var itemA = items.stream().filter(i -> i.subjectUserId().equals(subjectA.getId()))
                .findFirst().orElseThrow();
        var itemB = items.stream().filter(i -> i.subjectUserId().equals(subjectB.getId()))
                .findFirst().orElseThrow();

        var reviewer = new ReviewerContext(admin.getId(), organization.getId(), "ADMIN",
                SystemRolePermissions.of(UserRoleType.ADMIN));
        reviewService.certify(itemA.id(), reviewer, "still needed");
        reviewService.revoke(itemB.id(), reviewer, "no longer needed");

        // Revoked grant is gone; certified grant remains
        assertThat(permissionRepository.findByUser_IdAndDatasource_Id(subjectB.getId(),
                datasource.getId())).isEmpty();
        assertThat(permissionRepository.findByUser_IdAndDatasource_Id(subjectA.getId(),
                datasource.getId())).isPresent();

        // Close the campaign (no PENDING items remain)
        assertThat(lifecycleService.closeCampaign(campaign.id())).isTrue();
        var closed = adminService.get(campaign.id(), organization.getId());
        assertThat(closed.status()).isEqualTo(AttestationCampaignStatus.CLOSED);
        assertThat(closed.certifiedItems()).isEqualTo(1);
        assertThat(closed.revokedItems()).isEqualTo(1);

        // Evidence export contains both subjects and their decisions
        var export = evidenceExportService.export(campaign.id(), organization.getId());
        var csv = new String(export.content(), StandardCharsets.UTF_8);
        assertThat(export.rowCount()).isEqualTo(2);
        assertThat(csv).contains(subjectA.getEmail()).contains(subjectB.getEmail())
                .contains(AttestationItemDecision.CERTIFIED.name())
                .contains(AttestationItemDecision.REVOKED.name());

        // System audit for OPEN + CLOSE was written
        Integer openedAudits = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM audit_log WHERE action = 'ATTESTATION_CAMPAIGN_OPENED'",
                Integer.class);
        Integer closedAudits = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM audit_log WHERE action = 'ATTESTATION_CAMPAIGN_CLOSED'",
                Integer.class);
        assertThat(openedAudits).isEqualTo(1);
        assertThat(closedAudits).isEqualTo(1);
    }

    @Test
    void openRecordsTheRowLimitEnforcementAppliesAndIgnoresExpiredGroupGrants() {
        setDirectRowLimit(subjectA, 500);
        setDirectRowLimit(subjectB, 5_000);
        // subjectA: a live group grant lower than the direct one sets the limit.
        groupGrant("analysts", subjectA, 100, null);
        // subjectB: an expired group grant contributes nothing, so the datasource cap clamps 5000.
        groupGrant("former", subjectB, 50, Instant.now().minus(1, ChronoUnit.DAYS));

        var now = Instant.now();
        var campaign = adminService.create(new CreateAttestationCampaignCommand(
                organization.getId(), admin.getId(), "Row limit review", null,
                AttestationCampaignScope.DATASOURCE, datasource.getId(),
                AttestationPendingDefault.KEEP, now, now.plus(7, ChronoUnit.DAYS)));
        adminService.openNow(campaign.id(), organization.getId());

        var items = adminService.listItems(campaign.id(), organization.getId(),
                PageRequest.of(0, 50)).content();
        var itemA = items.stream().filter(i -> i.subjectUserId().equals(subjectA.getId()))
                .findFirst().orElseThrow();
        var itemB = items.stream().filter(i -> i.subjectUserId().equals(subjectB.getId()))
                .findFirst().orElseThrow();
        assertThat(itemA.rowLimitOverride()).isEqualTo(500);
        assertThat(itemA.effectiveRowLimit()).isEqualTo(100);
        assertThat(itemA.rowLimitSource()).isEqualTo("group:analysts");
        assertThat(itemB.rowLimitOverride()).isEqualTo(5_000);
        assertThat(itemB.effectiveRowLimit()).isEqualTo(1_000);
        assertThat(itemB.rowLimitSource()).isEqualTo("datasource_cap");

        var csv = new String(evidenceExportService.export(campaign.id(), organization.getId())
                .content(), StandardCharsets.UTF_8);
        assertThat(csv).contains("row_limit_override,effective_row_limit,row_limit_source")
                .contains("500,100,group:analysts")
                .contains("5000,1000,datasource_cap");
    }

    private void setDirectRowLimit(UserEntity subject, int rowLimit) {
        jdbcTemplate.update("UPDATE datasource_user_permissions SET row_limit_override = ? "
                + "WHERE user_id = ? AND datasource_id = ?", rowLimit, subject.getId(),
                datasource.getId());
    }

    private void groupGrant(String name, UserEntity member, int rowLimit, Instant expiresAt) {
        var groupId = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO user_groups (id, organization_id, name) VALUES (?, ?, ?)",
                groupId, organization.getId(), name);
        jdbcTemplate.update("INSERT INTO user_group_memberships (user_id, group_id) VALUES (?, ?)",
                member.getId(), groupId);
        jdbcTemplate.update("INSERT INTO datasource_group_permissions (id, organization_id, "
                + "datasource_id, group_id, can_read, row_limit_override, expires_at, created_by) "
                + "VALUES (?, ?, ?, ?, TRUE, ?, ?, ?)", UUID.randomUUID(), organization.getId(),
                datasource.getId(), groupId, rowLimit,
                expiresAt == null ? null : java.sql.Timestamp.from(expiresAt), admin.getId());
    }

    @Test
    void worklistListsPendingItemsForEligibleAdminReviewer() {
        var now = Instant.now();
        var campaign = adminService.create(new CreateAttestationCampaignCommand(
                organization.getId(), admin.getId(), "Worklist review", null,
                AttestationCampaignScope.DATASOURCE, datasource.getId(),
                AttestationPendingDefault.KEEP, now, now.plus(7, ChronoUnit.DAYS)));
        adminService.openNow(campaign.id(), organization.getId());

        // The reviewer worklist (cross-join query + eligibility + self-review filter) must surface
        // both PENDING items to the admin reviewer, who is not the subject of either grant and is
        // eligible by admin-fallback (the datasource has no scoped reviewers).
        var reviewer = new ReviewerContext(admin.getId(), organization.getId(), "ADMIN",
                SystemRolePermissions.of(UserRoleType.ADMIN));
        var worklist = reviewService.listPendingForReviewer(reviewer, PageRequest.of(0, 50));

        assertThat(worklist.content())
                .extracting(AttestationItemView::subjectUserEmail)
                .containsExactlyInAnyOrder(subjectA.getEmail(), subjectB.getEmail());
    }

    @Test
    void closeWithRevokeDefaultRevokesUnattestedGrants() {
        var now = Instant.now();
        var campaign = adminService.create(new CreateAttestationCampaignCommand(
                organization.getId(), admin.getId(), "Strict review", null,
                AttestationCampaignScope.DATASOURCE, datasource.getId(),
                AttestationPendingDefault.REVOKE, now, now.plus(7, ChronoUnit.DAYS)));
        adminService.openNow(campaign.id(), organization.getId());

        // Close without any reviewer action → both PENDING items auto-revoked
        assertThat(lifecycleService.closeCampaign(campaign.id())).isTrue();

        assertThat(permissionRepository.findByUser_IdAndDatasource_Id(subjectA.getId(),
                datasource.getId())).isEmpty();
        assertThat(permissionRepository.findByUser_IdAndDatasource_Id(subjectB.getId(),
                datasource.getId())).isEmpty();
        var view = adminService.get(campaign.id(), organization.getId());
        assertThat(view.revokedItems()).isEqualTo(2);
    }

    @Test
    void closeWithRevokeDefaultSucceedsWhenAGrantWasDeletedMidCampaign() {
        var now = Instant.now();
        var campaign = adminService.create(new CreateAttestationCampaignCommand(
                organization.getId(), admin.getId(), "Out-of-band revoke", null,
                AttestationCampaignScope.DATASOURCE, datasource.getId(),
                AttestationPendingDefault.REVOKE, now, now.plus(7, ChronoUnit.DAYS)));
        adminService.openNow(campaign.id(), organization.getId());

        // An admin revokes subject A's grant out-of-band while the campaign is open
        var grantA = permissionRepository.findByUser_IdAndDatasource_Id(subjectA.getId(),
                datasource.getId()).orElseThrow();
        datasourceAdminService.revokePermission(datasource.getId(), organization.getId(),
                grantA.getId());

        // The close must still commit: the absent grant must not poison the shared transaction
        assertThat(lifecycleService.closeCampaign(campaign.id())).isTrue();

        var view = adminService.get(campaign.id(), organization.getId());
        assertThat(view.status()).isEqualTo(AttestationCampaignStatus.CLOSED);
        assertThat(view.revokedItems()).isEqualTo(2);
        assertThat(adminService.listItems(campaign.id(), organization.getId(),
                PageRequest.of(0, 50)).content())
                .extracting(AttestationItemView::decision)
                .containsOnly(AttestationItemDecision.REVOKED);
        assertThat(permissionRepository.findByUser_IdAndDatasource_Id(subjectB.getId(),
                datasource.getId())).isEmpty();
    }
}
