package com.bablsoft.accessflow.workflow.internal.web;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.RowSecurityValueType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceGroupPermissionEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceUserPermissionEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.MaskingPolicyEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.RowSecurityPolicyEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupMembershipEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceGroupPermissionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceUserPermissionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.MaskingPolicyRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.RowSecurityPolicyRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserGroupMembershipRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserGroupRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.security.api.ApiKeyService;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.context.WebApplicationContext;

import java.io.UnsupportedEncodingException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/**
 * The caller's own access end to end (#1448): real grants and policies in, and nothing about the
 * policies, other groups or other users out.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class MeAccessControllerIntegrationTest {

    private static final String OVERVIEW = "/api/v1/me/access";
    private static final Instant EXPIRY = Instant.parse("2099-01-01T00:00:00Z");

    @Autowired WebApplicationContext context;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired DatasourceUserPermissionRepository permissionRepository;
    @Autowired DatasourceGroupPermissionRepository groupPermissionRepository;
    @Autowired UserGroupRepository userGroupRepository;
    @Autowired UserGroupMembershipRepository membershipRepository;
    @Autowired MaskingPolicyRepository maskingPolicyRepository;
    @Autowired RowSecurityPolicyRepository rowSecurityPolicyRepository;
    @Autowired ApiKeyService apiKeyService;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired JwtService jwtService;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired JdbcTemplate jdbcTemplate;

    private MockMvcTester mvc;
    private final List<UUID> orgIds = new ArrayList<>();
    private final List<UUID> userIds = new ArrayList<>();
    private final List<UUID> groupIds = new ArrayList<>();
    private final List<UUID> datasourceIds = new ArrayList<>();
    private OrganizationEntity org;
    private DatasourceEntity datasource;
    private DatasourceEntity ungranted;
    private UserGroupEntity analysts;
    private UserGroupEntity finance;
    private UserEntity admin;
    private UserEntity analyst;
    private UserEntity colleague;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        var suffix = UUID.randomUUID().toString().substring(0, 8);
        org = saveOrg("Me " + suffix, "me-" + suffix);
        admin = saveUser(org, "admin-me-" + suffix + "@example.com", UserRoleType.ADMIN);
        analyst = saveUser(org, "analyst-me-" + suffix + "@example.com", UserRoleType.ANALYST);
        colleague = saveUser(org, "colleague-me-" + suffix + "@example.com", UserRoleType.ANALYST);
        datasource = saveDatasource("granted-" + suffix);
        ungranted = saveDatasource("ungranted-" + suffix);
        analysts = saveGroup("analysts-" + suffix);
        finance = saveGroup("finance-" + suffix);
    }

    @AfterEach
    void cleanup() {
        for (var id : datasourceIds) {
            jdbcTemplate.update("delete from masking_policy where datasource_id = ?", id);
            jdbcTemplate.update("delete from row_security_policy where datasource_id = ?", id);
            groupPermissionRepository.deleteAll(groupPermissionRepository.findAllByDatasource_Id(id));
            permissionRepository.deleteAll(permissionRepository.findAllByDatasource_Id(id));
        }
        for (var id : groupIds) {
            membershipRepository.deleteAll(membershipRepository.findAllByGroup_Id(id));
        }
        for (var id : userIds) {
            jdbcTemplate.update("delete from api_keys where user_id = ?", id);
        }
        for (var id : orgIds) {
            jdbcTemplate.update("delete from audit_log where organization_id = ?", id);
        }
        userGroupRepository.deleteAllById(groupIds);
        datasourceRepository.deleteAllById(datasourceIds);
        userRepository.deleteAllById(userIds);
        organizationRepository.deleteAllById(orgIds);
    }

    @Test
    void overviewListsTheCallersGrantsWithTheirSources() {
        givenDirect(analyst, datasource, EXPIRY);
        givenGroupPermission(analysts);
        givenMembership(analysts, analyst);
        givenDirect(colleague, ungranted, null);

        var result = get(OVERVIEW, analyst);

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.query_admin").isEqualTo(false);
        assertThat(result).bodyJson().extractingPath("$.datasources.length()").asNumber().isEqualTo(1);
        var row = "$.datasources[0]";
        assertThat(result).bodyJson().extractingPath(row + ".datasource_id")
                .isEqualTo(datasource.getId().toString());
        assertThat(result).bodyJson().extractingPath(row + ".db_type").isEqualTo("POSTGRESQL");
        assertThat(result).bodyJson().extractingPath(row + ".can_read").isEqualTo(true);
        assertThat(result).bodyJson().extractingPath(row + ".can_write").isEqualTo(true);
        assertThat(result).bodyJson().extractingPath(row + ".jit_requestable").isEqualTo(true);
        assertThat(result).bodyJson().doesNotHavePath(row + ".expires_at");
        assertThat(result).bodyJson().extractingPath(row + ".sources[0].kind").isEqualTo("DIRECT");
        assertThat(result).bodyJson().extractingPath(row + ".sources[0].can_write").isEqualTo(false);
        assertThat(result).bodyJson().extractingPath(row + ".sources[0].expires_at")
                .isEqualTo("2099-01-01T00:00:00Z");
        assertThat(result).bodyJson().extractingPath(row + ".sources[1].group_name")
                .isEqualTo(analysts.getName());
        assertThat(result).bodyJson().extractingPath(row + ".sources[1].can_write").isEqualTo(true);
        assertThat(body(result)).doesNotContain(ungranted.getName());
    }

    @Test
    void detailNamesMaskedColumnsAndFilteredTablesWithoutThePolicies() {
        givenDirect(analyst, datasource, null);
        givenGroupPermission(analysts);
        givenGroupPermission(finance);
        givenMembership(analysts, analyst);
        givenMembership(finance, colleague);
        var mask = givenMask("users.email");
        var rowPolicy = givenRowSecurity();

        var result = get(detail(datasource), analyst);

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.sources.length()").asNumber().isEqualTo(2);
        assertThat(result).bodyJson().extractingPath("$.jit_requestable").isEqualTo(false);
        assertThat(result).bodyJson().extractingPath("$.masked_columns[0]").isEqualTo("users.email");
        assertThat(result).bodyJson().extractingPath("$.row_filtered_tables[0]").isEqualTo("orders");
        assertThat(result).bodyJson().extractingPath("$.row_cap.value").asNumber().isEqualTo(1000);
        assertThat(result).bodyJson().extractingPath("$.allowed_tables.unrestricted").isEqualTo(true);
        assertThat(body(result)).doesNotContain(mask.toString(), rowPolicy.toString(), "PARTIAL",
                "tenant_region", "EU-SECRET", "matched_by", "policy", finance.getName(),
                finance.getId().toString(), analyst.getEmail(), colleague.getEmail());
    }

    @Test
    void aDatasourceTheCallerCannotUseIsNotFoundWhateverTheReason() {
        givenDirect(colleague, ungranted, null);
        givenDirect(analyst, datasource, null);
        datasource.setActive(false);
        datasourceRepository.save(datasource);
        var suffix = UUID.randomUUID().toString().substring(0, 8);
        var stranger = saveUser(saveOrg("Else " + suffix, "else-" + suffix),
                "stranger-" + suffix + "@example.com", UserRoleType.ANALYST);

        for (var result : List.of(get(detail(ungranted), analyst), get(detail(datasource), analyst),
                get(OVERVIEW + "/datasources/" + UUID.randomUUID(), analyst),
                get(detail(ungranted), stranger), get(detail(ungranted), admin))) {
            assertThat(result).hasStatus(404);
            assertThat(result).bodyJson().extractingPath("$.error").isEqualTo("DATASOURCE_NOT_FOUND");
        }
        assertThat(get(OVERVIEW, analyst)).bodyJson().extractingPath("$.datasources.length()")
                .asNumber().isEqualTo(0);
        assertThat(get(OVERVIEW, admin)).bodyJson().extractingPath("$.query_admin").isEqualTo(true);
    }

    @Test
    void anotherUsersIdInTheRequestIsIgnored() {
        givenDirect(colleague, datasource, null);
        var query = "?userId=" + colleague.getId() + "&user_id=" + colleague.getId();

        assertThat(get(OVERVIEW + query, analyst)).bodyJson()
                .extractingPath("$.datasources.length()").asNumber().isEqualTo(0);
        assertThat(get(detail(datasource) + query, analyst)).hasStatus(404);
    }

    @Test
    void anApiKeyAnswersForItsOwner() {
        givenDirect(analyst, datasource, null);
        givenDirect(colleague, ungranted, null);
        var key = apiKeyService.issue(analyst.getId(), org.getId(), "ci", null).rawKey();

        var result = mvc.get().uri(OVERVIEW).header("X-API-Key", key).exchange();

        assertThat(result).hasStatus(200);
        assertThat(body(result)).contains(datasource.getName()).doesNotContain(ungranted.getName());
    }

    @Test
    void itNeedsAuthenticationAndWritesNoAuditRow() {
        givenDirect(analyst, datasource, null);

        assertThat(mvc.get().uri(OVERVIEW).exchange()).hasStatus(401);
        assertThat(mvc.get().uri(detail(datasource)).exchange()).hasStatus(401);
        assertThat(get(OVERVIEW, analyst)).hasStatus(200);
        assertThat(get(detail(datasource), analyst)).hasStatus(200);
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from audit_log where organization_id = ?", Long.class, org.getId()))
                .isZero();
    }

    private MvcTestResult get(String uri, UserEntity as) {
        return mvc.get().uri(uri).header(HttpHeaders.AUTHORIZATION, "Bearer " + token(as)).exchange();
    }

    private static String detail(DatasourceEntity ds) {
        return OVERVIEW + "/datasources/" + ds.getId();
    }

    private static String body(MvcTestResult result) {
        try {
            return result.getResponse().getContentAsString();
        } catch (UnsupportedEncodingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private void givenDirect(UserEntity user, DatasourceEntity ds, Instant expiresAt) {
        var permission = new DatasourceUserPermissionEntity();
        permission.setId(UUID.randomUUID());
        permission.setDatasource(ds);
        permission.setUser(user);
        permission.setCanRead(true);
        permission.setExpiresAt(expiresAt);
        permission.setCreatedBy(admin);
        permissionRepository.save(permission);
    }

    private void givenGroupPermission(UserGroupEntity group) {
        var permission = new DatasourceGroupPermissionEntity();
        permission.setId(UUID.randomUUID());
        permission.setOrganizationId(org.getId());
        permission.setDatasource(datasource);
        permission.setGroup(group);
        permission.setCanRead(true);
        permission.setCanWrite(true);
        permission.setCreatedBy(admin);
        groupPermissionRepository.save(permission);
    }

    private void givenMembership(UserGroupEntity group, UserEntity user) {
        var membership = new UserGroupMembershipEntity();
        membership.setUser(user);
        membership.setGroup(group);
        membershipRepository.save(membership);
    }

    private UUID givenMask(String columnRef) {
        var policy = new MaskingPolicyEntity();
        policy.setId(UUID.randomUUID());
        policy.setOrganizationId(org.getId());
        policy.setDatasourceId(datasource.getId());
        policy.setColumnRef(columnRef);
        policy.setStrategy(MaskingStrategy.PARTIAL);
        return maskingPolicyRepository.save(policy).getId();
    }

    private UUID givenRowSecurity() {
        var policy = new RowSecurityPolicyEntity();
        policy.setId(UUID.randomUUID());
        policy.setOrganizationId(org.getId());
        policy.setDatasourceId(datasource.getId());
        policy.setTableName("orders");
        policy.setColumnName("tenant_region");
        policy.setOperator(RowSecurityOperator.EQUALS);
        policy.setValueType(RowSecurityValueType.LITERAL);
        policy.setValueExpression("EU-SECRET");
        return rowSecurityPolicyRepository.save(policy).getId();
    }

    private UserGroupEntity saveGroup(String name) {
        var entity = new UserGroupEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganization(org);
        entity.setName(name);
        groupIds.add(entity.getId());
        return userGroupRepository.save(entity);
    }

    private OrganizationEntity saveOrg(String name, String slug) {
        var entity = new OrganizationEntity();
        entity.setId(UUID.randomUUID());
        entity.setName(name);
        entity.setSlug(slug);
        var saved = organizationRepository.save(entity);
        orgIds.add(saved.getId());
        return saved;
    }

    private UserEntity saveUser(OrganizationEntity organization, String email, UserRoleType role) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail(email);
        user.setDisplayName(email);
        user.setPasswordHash(passwordEncoder.encode("Password123!"));
        user.setRole(role);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(organization);
        var saved = userRepository.save(user);
        userIds.add(saved.getId());
        return saved;
    }

    private DatasourceEntity saveDatasource(String name) {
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
        datasourceIds.add(ds.getId());
        return datasourceRepository.save(ds);
    }

    private String token(UserEntity entity) {
        var view = new com.bablsoft.accessflow.core.api.UserView(
                entity.getId(), entity.getEmail(), entity.getDisplayName(), entity.getRole(),
                entity.getOrganization().getId(), entity.isActive(), entity.getAuthProvider(),
                entity.getPasswordHash(), entity.getLastLoginAt(), entity.getPreferredLanguage(),
                entity.isTotpEnabled(), entity.getCreatedAt());
        return jwtService.generateAccessToken(view);
    }
}
