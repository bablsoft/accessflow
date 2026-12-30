package com.bablsoft.accessflow.security.internal.web;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceUserPermissionEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.QueryRequestEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.RoleEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.RolePermissionEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceUserPermissionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.QueryRequestRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.RolePermissionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.RoleRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserGroupRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import com.bablsoft.accessflow.security.internal.persistence.entity.UserInvitationEntity;
import com.bablsoft.accessflow.security.internal.persistence.repo.UserInvitationRepository;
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
import org.springframework.web.context.WebApplicationContext;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/**
 * {@code sort} over HTTP and real PostgreSQL on the lists whose entity holds, or joins, a column the
 * caller cannot read: the order of the rows must not tell them what is in it.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class ListSortIntegrationTest {

    /** What the three rows hold, oldest first: neither direction of this order is the default one. */
    private static final List<String> SECRETS = List.of("c", "a", "b");
    private static final Instant OLDEST = Instant.parse("2026-01-01T00:00:00Z");

    enum Listing {
        QUERIES("/api/v1/queries", "id", "sqlText", "submittedBy.passwordHash", "datasource.passwordEncrypted"),
        REVIEW_QUEUE("/api/v1/reviews/pending", "id", "submittedBy.passwordHash", "datasource.passwordEncrypted"),
        DATASOURCES("/api/v1/datasources", "id", "passwordEncrypted", "jdbcUrlOverride"),
        DATASOURCE_HEALTH("/api/v1/admin/datasource-health", "datasource_id", "passwordEncrypted"),
        USERS("/api/v1/admin/users", "id", "passwordHash", "totpSecretEncrypted"),
        INVITATIONS("/api/v1/admin/users/invitations", "id", "tokenHash"),
        GROUPS("/api/v1/admin/groups", "id", "scimExternalId");

        private final String path;
        private final String idField;
        private final List<String> unreadable;

        Listing(String path, String idField, String... unreadable) {
            this.path = path;
            this.idField = idField;
            this.unreadable = List.of(unreadable);
        }
    }

    @Autowired WebApplicationContext context;
    @Autowired JwtService jwtService;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired UserGroupRepository groupRepository;
    @Autowired UserInvitationRepository invitationRepository;
    @Autowired RoleRepository roleRepository;
    @Autowired RolePermissionRepository rolePermissionRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired DatasourceUserPermissionRepository datasourcePermissionRepository;
    @Autowired QueryRequestRepository queryRequestRepository;

    private MockMvcTester mvc;
    private OrganizationEntity org;
    private UserEntity admin;
    private UserEntity analyst;
    /** Lists every query of the organization, but opens only their own. */
    private UserEntity steward;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Org-" + org.getId());
        org.setSlug("org-" + org.getId());
        organizationRepository.save(org);
        admin = saveUser(UserRoleType.ADMIN, null, "x", Instant.now());
        analyst = saveUser(UserRoleType.ANALYST, null, "x", Instant.now());
        steward = saveUser(null, saveRole(Permission.QUERY_ADMIN), "x", Instant.now());
    }

    /** Only this test's organization: the database is shared. */
    @AfterEach
    void cleanup() {
        var id = org.getId();
        jdbcTemplate.update("DELETE FROM query_requests WHERE datasource_id IN "
                + "(SELECT id FROM datasources WHERE organization_id = ?)", id);
        jdbcTemplate.update("DELETE FROM datasource_user_permissions WHERE datasource_id IN "
                + "(SELECT id FROM datasources WHERE organization_id = ?)", id);
        jdbcTemplate.update("DELETE FROM datasources WHERE organization_id = ?", id);
        jdbcTemplate.update("DELETE FROM user_invitations WHERE organization_id = ?", id);
        jdbcTemplate.update("DELETE FROM user_groups WHERE organization_id = ?", id);
        jdbcTemplate.update("DELETE FROM users WHERE organization_id = ?", id);
        jdbcTemplate.update("DELETE FROM role_permissions WHERE role_id IN "
                + "(SELECT id FROM roles WHERE organization_id = ?)", id);
        jdbcTemplate.update("DELETE FROM roles WHERE organization_id = ?", id);
        jdbcTemplate.update("DELETE FROM organizations WHERE id = ?", id);
    }

    @ParameterizedTest
    @EnumSource(Listing.class)
    void aPropertyTheCallerCannotReadDoesNotOrderTheRows(Listing listing) {
        var rows = saveRows(listing);

        assertThat(listed(listing, rows)).containsExactlyElementsOf(rows.reversed());
        for (var property : listing.unreadable) {
            for (var direction : List.of("asc", "desc")) {
                assertThat(listed(listing, rows, property + "," + direction)).as("%s,%s", property, direction)
                        .containsExactlyElementsOf(rows.reversed());
            }
        }
    }

    @ParameterizedTest
    @EnumSource(Listing.class)
    void theCreationTimeStillOrdersTheRows(Listing listing) {
        var rows = saveRows(listing);

        assertThat(listed(listing, rows, "createdAt,asc")).containsExactlyElementsOf(rows);
        assertThat(listed(listing, rows, "createdAt,desc")).containsExactlyElementsOf(rows.reversed());
        assertThat(listed(listing, rows, listing.unreadable.getFirst() + ",asc", "createdAt,asc"))
                .as("only the unreadable property is dropped").containsExactlyElementsOf(rows);
    }

    /** The case the allow-list is for: these rows are listed, but none of them can be opened. */
    @Test
    void theStewardListsQueriesTheyCannotOpen() {
        for (var id : saveRows(Listing.QUERIES)) {
            assertThat(mvc.get().uri("/api/v1/queries/" + id).header(HttpHeaders.AUTHORIZATION, bearer(steward)))
                    .hasStatus(404);
        }
    }

    @Test
    void anUnknownPropertyIsIgnoredToo() {
        var rows = saveRows(Listing.QUERIES);

        assertThat(listed(Listing.QUERIES, rows, "nope,asc")).containsExactlyElementsOf(rows.reversed());
    }

    @Test
    void theIdOrdersQueriesAndBreaksTies() {
        var rows = new ArrayList<UUID>();
        for (var secret : SECRETS) {
            rows.add(saveQuery(secret, OLDEST));
        }
        // PostgreSQL compares UUIDs byte by byte, UUID.compareTo does not.
        var byId = rows.stream().map(UUID::toString).sorted().map(UUID::fromString).toList();

        assertThat(listed(Listing.QUERIES, rows)).containsExactlyElementsOf(byId);
        assertThat(listed(Listing.QUERIES, rows, "createdAt,asc")).containsExactlyElementsOf(byId);
        assertThat(listed(Listing.QUERIES, rows, "id,desc")).containsExactlyElementsOf(byId.reversed());
    }

    /** The given rows in the order the list returns them; the list may hold others, such as the callers. */
    private List<UUID> listed(Listing listing, List<UUID> rows, String... sort) {
        var request = mvc.get().uri(listing.path).header(HttpHeaders.AUTHORIZATION, bearer(caller(listing)));
        if (sort.length > 0) {
            request = request.param("sort", sort);
        }
        var ids = new ArrayList<UUID>();
        assertThat(request.exchange()).hasStatusOk().bodyJson()
                .extractingPath("$.content[*]." + listing.idField).asArray()
                .satisfies(values -> List.of(values).forEach(id -> ids.add(UUID.fromString(id.toString()))));
        ids.retainAll(rows);
        return ids;
    }

    private UserEntity caller(Listing listing) {
        return switch (listing) {
            case QUERIES -> steward;
            case DATASOURCES -> analyst;
            case REVIEW_QUEUE, DATASOURCE_HEALTH, USERS, INVITATIONS, GROUPS -> admin;
        };
    }

    /** One row per secret, oldest first. */
    private List<UUID> saveRows(Listing listing) {
        var ids = new ArrayList<UUID>();
        for (var secret : SECRETS) {
            var createdAt = OLDEST.plus(Duration.ofDays(ids.size()));
            ids.add(switch (listing) {
                case QUERIES, REVIEW_QUEUE -> saveQuery(secret, createdAt);
                case DATASOURCES, DATASOURCE_HEALTH -> saveGrantedDatasource(secret, createdAt);
                case USERS -> saveUser(UserRoleType.ANALYST, null, secret, createdAt).getId();
                case INVITATIONS -> saveInvitation(secret, createdAt);
                case GROUPS -> saveGroup(secret, createdAt);
            });
        }
        return ids;
    }

    /** Awaits review on a datasource without a plan, so a {@code REVIEW_OVERRIDE} holder has it queued. */
    private UUID saveQuery(String secret, Instant createdAt) {
        var query = new QueryRequestEntity();
        query.setId(UUID.randomUUID());
        query.setDatasource(saveDatasource(secret, createdAt));
        query.setSubmittedBy(saveUser(UserRoleType.ANALYST, null, secret, createdAt));
        query.setSqlText("SELECT " + secret);
        query.setQueryType(QueryType.SELECT);
        query.setStatus(QueryStatus.PENDING_REVIEW);
        query.setCreatedAt(createdAt);
        return queryRequestRepository.save(query).getId();
    }

    private UUID saveGrantedDatasource(String secret, Instant createdAt) {
        var datasource = saveDatasource(secret, createdAt);
        var permission = new DatasourceUserPermissionEntity();
        permission.setId(UUID.randomUUID());
        permission.setDatasource(datasource);
        permission.setUser(analyst);
        permission.setCreatedBy(admin);
        permission.setCanRead(true);
        datasourcePermissionRepository.save(permission);
        return datasource.getId();
    }

    private DatasourceEntity saveDatasource(String secret, Instant createdAt) {
        var ds = new DatasourceEntity();
        ds.setId(UUID.randomUUID());
        ds.setOrganization(org);
        ds.setName("DS-" + ds.getId());
        ds.setDbType(DbType.POSTGRESQL);
        ds.setHost("nope.invalid");
        ds.setPort(65000);
        ds.setDatabaseName("appdb");
        ds.setUsername("svc");
        ds.setPasswordEncrypted(secret);
        ds.setJdbcUrlOverride("jdbc:postgresql://nope.invalid/" + secret);
        ds.setSslMode(SslMode.DISABLE);
        ds.setConnectionPoolSize(1);
        ds.setMaxRowsPerQuery(1);
        ds.setActive(true);
        ds.setCreatedAt(createdAt);
        return datasourceRepository.save(ds);
    }

    private UUID saveInvitation(String secret, Instant createdAt) {
        var invitation = new UserInvitationEntity();
        invitation.setId(UUID.randomUUID());
        invitation.setOrganizationId(org.getId());
        invitation.setEmail(invitation.getId() + "@example.com");
        invitation.setRole(UserRoleType.ANALYST);
        invitation.setTokenHash(secret + invitation.getId());
        invitation.setExpiresAt(Instant.now().plus(Duration.ofDays(1)));
        invitation.setInvitedByUserId(admin.getId());
        invitation.setCreatedAt(createdAt);
        return invitationRepository.save(invitation).getId();
    }

    private UUID saveGroup(String secret, Instant createdAt) {
        var group = new UserGroupEntity();
        group.setId(UUID.randomUUID());
        group.setOrganization(org);
        group.setName("Group-" + group.getId());
        group.setScimExternalId(secret + group.getId());
        group.setCreatedAt(createdAt);
        return groupRepository.save(group).getId();
    }

    private RoleEntity saveRole(Permission permission) {
        var role = new RoleEntity();
        role.setId(UUID.randomUUID());
        role.setOrganization(org);
        role.setName("Role-" + role.getId());
        role.setSystem(false);
        roleRepository.save(role);
        rolePermissionRepository.save(new RolePermissionEntity(role, permission));
        return role;
    }

    private UserEntity saveUser(UserRoleType systemRole, RoleEntity customRole, String secret, Instant createdAt) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setOrganization(org);
        user.setEmail(user.getId() + "@example.com");
        user.setDisplayName("User");
        user.setPasswordHash(secret);
        user.setTotpSecretEncrypted(secret);
        user.setRole(systemRole);
        user.setRoleRef(customRole);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setCreatedAt(createdAt);
        // Not the merged copy save() returns: its role is a lazy proxy, and the token needs the name.
        userRepository.save(user);
        return user;
    }

    private String bearer(UserEntity user) {
        return "Bearer " + jwtService.generateAccessToken(new UserView(user.getId(), user.getEmail(),
                user.getDisplayName(), user.getRole(), user.getRoleRef() == null ? null : user.getRoleRef().getId(),
                user.roleName(), user.getOrganization().getId(), true, AuthProviderType.LOCAL,
                user.getPasswordHash(), null, null, false, false, user.getCreatedAt()));
    }
}
