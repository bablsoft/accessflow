package com.bablsoft.accessflow.security.internal.web;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorUserPermissionEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorUserPermissionRepository;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.DatasourceView;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PrincipalType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceGroupPermissionEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceUserPermissionEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupMembershipEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceGroupPermissionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceUserPermissionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserGroupMembershipRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserGroupRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.deploygov.api.DeploymentPipelineAdminService;
import com.bablsoft.accessflow.deploygov.api.PipelineProvider;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentPipelineEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentPipelineRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.context.WebApplicationContext;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/**
 * The {@code q} filter of the five name-searchable lists (#1476) over HTTP and real PostgreSQL: the
 * matching rule, the length limit, and that it never returns a row the caller could not list anyway.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class ListTextFilterIntegrationTest {

    private static final List<String> NAMES =
            List.of("Orders-Prod", "orders 100%", "orders_eu", "orders\\legacy", "Payroll");

    enum Listing {
        DATASOURCES("/api/v1/datasources", "name"),
        CONNECTORS("/api/v1/api-connectors", "name"),
        PIPELINES("/api/v1/deployment-pipelines", "name"),
        GROUPS("/api/v1/admin/groups", "name"),
        USERS("/api/v1/admin/users", "display_name");

        private final String path;
        private final String field;

        Listing(String path, String field) {
            this.path = path;
            this.field = field;
        }
    }

    @Autowired WebApplicationContext context;
    @Autowired JwtService jwtService;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired UserGroupRepository groupRepository;
    @Autowired UserGroupMembershipRepository membershipRepository;
    @Autowired DatasourceAdminService datasourceAdminService;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired DatasourceUserPermissionRepository datasourcePermissionRepository;
    @Autowired DatasourceGroupPermissionRepository datasourceGroupPermissionRepository;
    @Autowired ApiConnectorRepository connectorRepository;
    @Autowired ApiConnectorUserPermissionRepository connectorPermissionRepository;
    @Autowired DeploymentPipelineAdminService pipelineAdminService;
    @Autowired DeploymentPipelineRepository pipelineRepository;

    private MockMvcTester mvc;
    private OrganizationEntity org;
    private OrganizationEntity otherOrg;
    private UserEntity admin;
    private UserEntity analyst;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        org = saveOrg();
        otherOrg = saveOrg();
        admin = saveUser(org, "Admin", UserRoleType.ADMIN);
        analyst = saveUser(org, "Analyst", UserRoleType.ANALYST);
    }

    /** Only this test's organizations: the database is shared, and other tests delete users wholesale. */
    @AfterEach
    void cleanup() {
        for (var id : List.of(org.getId(), otherOrg.getId())) {
            jdbcTemplate.update("DELETE FROM api_connectors WHERE organization_id = ?", id);
            jdbcTemplate.update("DELETE FROM deployment_pipelines WHERE organization_id = ?", id);
            jdbcTemplate.update("DELETE FROM datasource_user_permissions WHERE datasource_id IN "
                    + "(SELECT id FROM datasources WHERE organization_id = ?)", id);
            jdbcTemplate.update("DELETE FROM datasource_group_permissions WHERE organization_id = ?", id);
            jdbcTemplate.update("DELETE FROM datasources WHERE organization_id = ?", id);
            jdbcTemplate.update("DELETE FROM user_groups WHERE organization_id = ?", id);
            jdbcTemplate.update("DELETE FROM users WHERE organization_id = ?", id);
            jdbcTemplate.update("DELETE FROM organizations WHERE id = ?", id);
        }
    }

    @ParameterizedTest
    @EnumSource(Listing.class)
    void theTextIsTrimmedCaseInsensitiveAndLiteral(Listing listing) {
        NAMES.forEach(name -> save(listing, org, name));

        assertThat(found(listing, admin, "  ORDERS ")).containsExactlyInAnyOrder(
                "Orders-Prod", "orders 100%", "orders_eu", "orders\\legacy");
        assertThat(found(listing, admin, "%")).containsExactly("orders 100%");
        assertThat(found(listing, admin, "_")).containsExactly("orders_eu");
        assertThat(found(listing, admin, "\\")).containsExactly("orders\\legacy");
        assertThat(found(listing, admin, "nothing")).isEmpty();
    }

    /** Java and PostgreSQL lower these capitals differently, so only one of them may do it. */
    @ParameterizedTest
    @EnumSource(Listing.class)
    void aRowIsFoundByItsOwnNameWhateverTheLetters(Listing listing) {
        for (var name : List.of("İstanbul", "ΟΔΟΣ", "Заказы", "Բանկ", "Équipe")) {
            save(listing, org, name);
            assertThat(found(listing, admin, name)).containsExactly(name);
        }
        assertThat(found(listing, admin, "заказы")).containsExactly("Заказы");
    }

    @ParameterizedTest
    @EnumSource(Listing.class)
    void aNulCharacterDoesNotFailTheQuery(Listing listing) {
        save(listing, org, "Orders");

        assertThat(found(listing, admin, "ord\0ers")).containsExactly("Orders");
    }

    @ParameterizedTest
    @EnumSource(Listing.class)
    void blankTextReturnsWhatNoTextReturns(Listing listing) {
        NAMES.forEach(name -> save(listing, org, name));

        assertThat(found(listing, admin, null)).containsAll(NAMES);
        assertThat(found(listing, admin, "   ")).isEqualTo(found(listing, admin, null));
    }

    @ParameterizedTest
    @EnumSource(Listing.class)
    void theFilterCombinesWithPagingAndSort(Listing listing) {
        List.of("Orders B", "Orders D", "Payroll", "Orders A", "Orders C").forEach(name -> save(listing, org, name));
        var sort = listing == Listing.USERS ? "displayName,desc" : "name,desc";

        var page = mvc.get().uri(listing.path).param("q", "payr").param("size", "1").param("sort", sort)
                .header(HttpHeaders.AUTHORIZATION, bearer(admin)).exchange();
        assertThat(page).hasStatusOk().bodyJson().extractingPath("$.total_elements").isEqualTo(1);

        page = mvc.get().uri(listing.path).param("q", "orders").param("size", "3").param("page", "1").param("sort", sort)
                .header(HttpHeaders.AUTHORIZATION, bearer(admin)).exchange();
        assertThat(page).hasStatusOk().bodyJson().extractingPath("$.total_elements").isEqualTo(4);
        assertThat(page).bodyJson().extractingPath("$.content[*]." + listing.field).asArray().containsExactly("Orders A");
    }

    @ParameterizedTest
    @EnumSource(Listing.class)
    void aRowOfAnotherOrganizationIsNeverReturned(Listing listing) {
        save(listing, org, "Orders-Mine");
        save(listing, otherOrg, "Orders-Theirs");

        assertThat(found(listing, admin, "orders")).containsExactly("Orders-Mine");
        assertThat(found(listing, admin, "theirs")).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(Listing.class)
    void textOverOneHundredCharactersIsRefused(Listing listing) {
        assertThat(list(listing, admin, "a".repeat(100))).hasStatusOk();

        var refused = list(listing, admin, "a".repeat(101));
        assertThat(refused).hasStatus(400).bodyJson().extractingPath("$.error").isEqualTo("VALIDATION_ERROR");
    }

    @ParameterizedTest
    @EnumSource(value = Listing.class, names = {"PIPELINES", "GROUPS", "USERS"})
    void theListPermissionIsStillRequired(Listing listing) {
        assertThat(list(listing, analyst, "orders")).hasStatus(403);
    }

    @Test
    void usersMatchByEmailTooAndCombineWithThePrincipalType() {
        var bot = saveUser(org, "Nightly job", UserRoleType.READONLY);
        bot.setEmail("orders-bot-" + bot.getId() + "@example.com");
        bot.setPrincipalType(PrincipalType.SERVICE_ACCOUNT);
        userRepository.save(bot);
        saveUser(org, "Orders owner", UserRoleType.ANALYST);

        assertThat(found(Listing.USERS, admin, "ORDERS")).containsExactlyInAnyOrder("Nightly job", "Orders owner");
        assertThat(mvc.get().uri("/api/v1/admin/users").param("q", "orders").param("principal_type", "SERVICE_ACCOUNT")
                .header(HttpHeaders.AUTHORIZATION, bearer(admin)))
                .hasStatusOk().bodyJson().extractingPath("$.content[*].display_name").asArray()
                .containsExactly("Nightly job");
    }

    @Test
    void aNonAdminFindsOnlyDatasourcesWithALiveGrant() {
        var direct = saveDatasource(org, "Orders-Direct");
        var viaGroup = saveDatasource(org, "orders_group");
        var expired = saveDatasource(org, "Orders-Expired");
        saveDatasource(org, "Orders-Ungranted");
        grant(direct, null);
        grant(expired, Instant.now().minus(Duration.ofHours(1)));
        grantToGroup(viaGroup);

        assertThat(found(Listing.DATASOURCES, analyst, "orders")).containsExactlyInAnyOrder("Orders-Direct", "orders_group");
        assertThat(found(Listing.DATASOURCES, analyst, "_")).containsExactly("orders_group");
        assertThat(found(Listing.DATASOURCES, analyst, "expired")).isEmpty();
        assertThat(found(Listing.DATASOURCES, analyst, "ungranted")).isEmpty();
        assertThat(found(Listing.DATASOURCES, analyst, null))
                .containsExactlyInAnyOrder("Orders-Direct", "orders_group");
    }

    /** The narrowed lists a network zone reads: the text never widens the given datasources. */
    @Test
    void theTextNarrowsAListAlreadyKeptToGivenDatasources() {
        var inZone = saveDatasource(org, "Orders-Dev");
        var other = saveDatasource(org, "Payroll-Dev");
        var outOfZone = saveDatasource(org, "Orders-Prod");
        List.of(inZone, other, outOfZone).forEach(ds -> grant(ds, null));
        var ids = Set.of(inZone.getId(), other.getId());
        var page = PageRequest.of(0, 20);

        assertThat(datasourceAdminService.listForAdmin(org.getId(), ids, "orders", page).content())
                .extracting(DatasourceView::name).containsExactly("Orders-Dev");
        assertThat(datasourceAdminService.listForUser(org.getId(), analyst.getId(), ids, "orders", page).content())
                .extracting(DatasourceView::name).containsExactly("Orders-Dev");
        assertThat(datasourceAdminService.listForUser(org.getId(), analyst.getId(), ids, null, page).totalElements())
                .isEqualTo(2);
    }

    /** Callers without a text filter hold no transaction, and a datasource view reads a lazy collection. */
    @Test
    void theListsWithoutATextFilterWorkOutsideATransaction() {
        grant(saveDatasource(org, "Orders-Dev"), null);
        savePipeline(org, "Orders-Pipeline");
        var page = PageRequest.of(0, 20);

        assertThat(datasourceAdminService.listForAdmin(org.getId(), null, page).content()).hasSize(1);
        assertThat(datasourceAdminService.listForUser(org.getId(), analyst.getId(), null, page).content()).hasSize(1);
        assertThat(pipelineAdminService.list(org.getId(), page).content()).hasSize(1);
    }

    @Test
    void aNonAdminFindsOnlyConnectorsWithALiveGrant() {
        grant(saveConnector(org, "Orders-Granted"), null);
        grant(saveConnector(org, "Orders-Expired"), Instant.now().minus(Duration.ofHours(1)));
        grant(saveConnector(org, "Payroll"), null);
        saveConnector(org, "Orders-Ungranted");

        assertThat(found(Listing.CONNECTORS, analyst, " ORDERS ")).containsExactly("Orders-Granted");
        assertThat(found(Listing.CONNECTORS, analyst, "%")).isEmpty();
        assertThat(found(Listing.CONNECTORS, analyst, " ")).containsExactlyInAnyOrder("Orders-Granted", "Payroll");
    }

    private MvcTestResult list(Listing listing, UserEntity caller, String q) {
        var request = mvc.get().uri(listing.path).header(HttpHeaders.AUTHORIZATION, bearer(caller));
        return (q == null ? request : request.param("q", q)).exchange();
    }

    private List<Object> found(Listing listing, UserEntity caller, String q) {
        var result = list(listing, caller, q);
        assertThat(result).hasStatusOk();
        var names = new ArrayList<Object>();
        assertThat(result).bodyJson().extractingPath("$.content[*]." + listing.field).asArray()
                .satisfies(values -> names.addAll(List.of(values)));
        assertThat(result).bodyJson().extractingPath("$.total_elements").isEqualTo(names.size());
        return names;
    }

    private void save(Listing listing, OrganizationEntity owner, String name) {
        switch (listing) {
            case DATASOURCES -> saveDatasource(owner, name);
            case CONNECTORS -> saveConnector(owner, name);
            case PIPELINES -> savePipeline(owner, name);
            case GROUPS -> saveGroup(owner, name);
            case USERS -> saveUser(owner, name, UserRoleType.ANALYST);
        }
    }

    private OrganizationEntity saveOrg() {
        var entity = new OrganizationEntity();
        entity.setId(UUID.randomUUID());
        entity.setName("Org-" + entity.getId());
        entity.setSlug("org-" + entity.getId());
        return organizationRepository.save(entity);
    }

    private UserEntity saveUser(OrganizationEntity owner, String displayName, UserRoleType role) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setOrganization(owner);
        user.setEmail(user.getId() + "@example.com");
        user.setDisplayName(displayName);
        user.setPasswordHash("x");
        user.setRole(role);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        return userRepository.save(user);
    }

    private UserGroupEntity saveGroup(OrganizationEntity owner, String name) {
        var group = new UserGroupEntity();
        group.setId(UUID.randomUUID());
        group.setOrganization(owner);
        group.setName(name);
        return groupRepository.save(group);
    }

    private DatasourceEntity saveDatasource(OrganizationEntity owner, String name) {
        var ds = new DatasourceEntity();
        ds.setId(UUID.randomUUID());
        ds.setOrganization(owner);
        ds.setName(name);
        ds.setDbType(DbType.POSTGRESQL);
        ds.setHost("nope.invalid");
        ds.setPort(65000);
        ds.setDatabaseName("appdb");
        ds.setUsername("svc");
        ds.setPasswordEncrypted("ENC(x)");
        ds.setSslMode(SslMode.DISABLE);
        ds.setConnectionPoolSize(1);
        ds.setMaxRowsPerQuery(1);
        ds.setActive(true);
        return datasourceRepository.save(ds);
    }

    private ApiConnectorEntity saveConnector(OrganizationEntity owner, String name) {
        var connector = new ApiConnectorEntity();
        connector.setId(UUID.randomUUID());
        connector.setOrganizationId(owner.getId());
        connector.setName(name);
        connector.setProtocol(ApiProtocol.REST);
        connector.setBaseUrl("https://api.test");
        connector.setActive(true);
        return connectorRepository.save(connector);
    }

    private void savePipeline(OrganizationEntity owner, String name) {
        var pipeline = new DeploymentPipelineEntity();
        pipeline.setId(UUID.randomUUID());
        pipeline.setOrganizationId(owner.getId());
        pipeline.setName(name);
        pipeline.setProvider(PipelineProvider.GENERIC);
        pipelineRepository.save(pipeline);
    }

    private void grant(DatasourceEntity datasource, Instant expiresAt) {
        var permission = new DatasourceUserPermissionEntity();
        permission.setId(UUID.randomUUID());
        permission.setDatasource(datasource);
        permission.setUser(analyst);
        permission.setCreatedBy(admin);
        permission.setCanRead(true);
        permission.setExpiresAt(expiresAt);
        datasourcePermissionRepository.save(permission);
    }

    private void grantToGroup(DatasourceEntity datasource) {
        var group = saveGroup(org, "Analysts");
        var membership = new UserGroupMembershipEntity();
        membership.setId(new UserGroupMembershipEntity.Id(analyst.getId(), group.getId()));
        membership.setUser(analyst);
        membership.setGroup(group);
        membershipRepository.save(membership);
        var permission = new DatasourceGroupPermissionEntity();
        permission.setId(UUID.randomUUID());
        permission.setOrganizationId(org.getId());
        permission.setDatasource(datasource);
        permission.setGroup(group);
        permission.setCreatedBy(admin);
        permission.setCanRead(true);
        datasourceGroupPermissionRepository.save(permission);
    }

    private void grant(ApiConnectorEntity connector, Instant expiresAt) {
        var permission = new ApiConnectorUserPermissionEntity();
        permission.setId(UUID.randomUUID());
        permission.setConnectorId(connector.getId());
        permission.setUserId(analyst.getId());
        permission.setCreatedBy(admin.getId());
        permission.setCanRead(true);
        permission.setExpiresAt(expiresAt);
        connectorPermissionRepository.save(permission);
    }

    private String bearer(UserEntity user) {
        return "Bearer " + jwtService.generateAccessToken(new UserView(user.getId(), user.getEmail(),
                user.getDisplayName(), user.getRole(), user.getOrganization().getId(), user.isActive(),
                user.getAuthProvider(), user.getPasswordHash(), user.getLastLoginAt(), user.getPreferredLanguage(),
                user.isTotpEnabled(), user.getCreatedAt()));
    }
}
