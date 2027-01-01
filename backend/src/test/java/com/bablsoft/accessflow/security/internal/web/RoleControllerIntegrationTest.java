package com.bablsoft.accessflow.security.internal.web;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.RoleEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.RolePermissionEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.RolePermissionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.RoleRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.FieldSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.context.WebApplicationContext;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/** Who may read and who may change roles, over HTTP with real tokens and the real schema. */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class RoleControllerIntegrationTest {

    private static final String ROLES = "/api/v1/admin/roles";
    private static final String OPTIONS = ROLES + "/options";

    /** Each guards a screen that refers to a role by name. */
    static final Set<Permission> OPTION_READERS = EnumSet.of(
            Permission.REVIEW_PLAN_MANAGE,
            Permission.ROUTING_POLICY_MANAGE,
            Permission.MASKING_POLICY_MANAGE,
            Permission.ROW_SECURITY_MANAGE,
            Permission.ROW_LIMIT_POLICY_MANAGE,
            Permission.EXPORT_POLICY_MANAGE,
            Permission.DATA_BUDGET_MANAGE,
            Permission.API_CONNECTOR_MANAGE);

    @Autowired WebApplicationContext context;
    @Autowired JwtService jwtService;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired RoleRepository roleRepository;
    @Autowired RolePermissionRepository rolePermissionRepository;

    private final List<UUID> organizationIds = new ArrayList<>();
    private MockMvcTester mvc;
    private OrganizationEntity org;
    private RoleEntity target;
    private UserEntity userManager;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        org = saveOrganization();
        target = saveRole(org, Permission.QUERY_SUBMIT_SELECT);
        userManager = saveUser(org, saveRole(org, Permission.USER_MANAGE));
    }

    /** Only this test's organizations: the database is shared. */
    @AfterEach
    void cleanup() {
        for (var id : organizationIds) {
            jdbcTemplate.update("DELETE FROM users WHERE organization_id = ?", id);
            jdbcTemplate.update("DELETE FROM role_permissions WHERE role_id IN "
                    + "(SELECT id FROM roles WHERE organization_id = ?)", id);
            jdbcTemplate.update("DELETE FROM roles WHERE organization_id = ?", id);
            jdbcTemplate.update("DELETE FROM organizations WHERE id = ?", id);
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"USER_MANAGE", "SERVICE_ACCOUNT_MANAGE"})
    void aCallerWhoAssignsRolesListsThoseOfTheirOwnOrganizationOnly(Permission permission) {
        var foreignRole = saveRole(saveOrganization(), Permission.QUERY_SUBMIT_SELECT);

        var result = send(HttpMethod.GET, ROLES, saveUser(org, saveRole(org, permission)), null);

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.roles[*].name").asArray()
                .contains("ADMIN", "REVIEWER", "ANALYST", "READONLY", "AUDITOR", target.getName())
                .doesNotContain(foreignRole.getName());
    }

    @Test
    void theAssignedUserCountOfASystemRoleLeavesOutOtherOrganizations() {
        var analyst = roleRepository.findByNameAndSystemTrue(UserRoleType.ANALYST.name()).orElseThrow();
        saveUser(org, analyst);
        var otherOrg = saveOrganization();
        saveUser(otherOrg, analyst);
        saveUser(otherOrg, analyst);

        var result = send(HttpMethod.GET, ROLES, userManager, null);

        assertThat(result).hasStatusOk().bodyJson()
                .extractingPath("$.roles[?(@.name == 'ANALYST')].assigned_user_count").asArray()
                .containsExactly(1);
    }

    @ParameterizedTest
    @FieldSource("OPTION_READERS")
    void aSettingsManagerListsOnlyTheNamesOfTheRolesOfTheirOwnOrganization(Permission permission) {
        var foreignRole = saveRole(saveOrganization(), Permission.QUERY_SUBMIT_SELECT);
        var caller = saveUser(org, saveRole(org, permission));

        var result = send(HttpMethod.GET, OPTIONS, caller, null);

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.roles[*].name").asArray()
                .contains("ADMIN", "REVIEWER", "ANALYST", "READONLY", "AUDITOR")
                .doesNotContain(foreignRole.getName());
        assertThat(result).bodyJson().extractingPath("$.roles[?(@.name == '" + target.getName() + "')]")
                .asArray().containsExactly(Map.of("id", target.getId().toString(), "name", target.getName(),
                        "system", false));
        assertThat(send(HttpMethod.GET, ROLES, caller, null)).hasStatus(HttpStatus.FORBIDDEN);
        assertCannotOpenOrChangeRoles(caller);
    }

    @Test
    void everyOtherPermissionTogetherCannotListTheRoleNames() {
        var others = EnumSet.allOf(Permission.class);
        others.removeAll(OPTION_READERS);
        var caller = saveUser(org, saveRole(org, others.toArray(Permission[]::new)));

        assertThat(send(HttpMethod.GET, OPTIONS, caller, null)).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(mvc.get().uri(OPTIONS).exchange()).hasStatus(HttpStatus.UNAUTHORIZED);
    }

    @ParameterizedTest
    @EnumSource(names = {"USER_MANAGE", "SERVICE_ACCOUNT_MANAGE"})
    void aCallerWhoAssignsRolesCannotOpenCreateChangeOrDeleteOne(Permission permission) {
        assertCannotOpenOrChangeRoles(saveUser(org, saveRole(org, permission)));
    }

    private void assertCannotOpenOrChangeRoles(UserEntity caller) {
        var path = ROLES + "/" + target.getId();
        var body = "{\"name\":\"Taken over\",\"permissions\":[\"ROLE_MANAGE\"]}";
        var names = roleNames();

        assertThat(send(HttpMethod.GET, path, caller, null)).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(send(HttpMethod.POST, ROLES, caller, body)).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(send(HttpMethod.PUT, path, caller, body)).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(send(HttpMethod.DELETE, path, caller, null)).hasStatus(HttpStatus.FORBIDDEN);

        assertThat(roleNames()).contains(target.getName()).containsExactlyInAnyOrderElementsOf(names);
        assertThat(jdbcTemplate.queryForList("SELECT permission FROM role_permissions WHERE role_id = ?",
                String.class, target.getId())).containsExactly("QUERY_SUBMIT_SELECT");
    }

    @Test
    void aUserManagerCannotReadThePermissionCatalog() {
        assertThat(send(HttpMethod.GET, "/api/v1/admin/permissions", userManager, null))
                .hasStatus(HttpStatus.FORBIDDEN);
    }

    @Test
    void aRoleManagerWithoutUserManageStillReadsAndChangesRoles() {
        var roleManager = saveUser(org, saveRole(org, Permission.ROLE_MANAGE));
        var path = ROLES + "/" + target.getId();

        assertThat(send(HttpMethod.GET, ROLES, roleManager, null)).hasStatusOk();
        assertThat(send(HttpMethod.GET, path, roleManager, null)).hasStatusOk();
        assertThat(send(HttpMethod.DELETE, path, roleManager, null)).hasStatus(HttpStatus.NO_CONTENT);
    }

    @Test
    void aCallerWithNeitherPermissionCannotListRoles() {
        var groupManager = saveUser(org, saveRole(org, Permission.GROUP_MANAGE));

        assertThat(send(HttpMethod.GET, ROLES, groupManager, null)).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(mvc.get().uri(ROLES).exchange()).hasStatus(HttpStatus.UNAUTHORIZED);
    }

    private List<String> roleNames() {
        return jdbcTemplate.queryForList("SELECT name FROM roles WHERE organization_id = ?",
                String.class, org.getId());
    }

    private MvcTestResult send(HttpMethod method, String path, UserEntity caller, String body) {
        var request = mvc.method(method).uri(path).header(HttpHeaders.AUTHORIZATION, bearer(caller));
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return request.exchange();
    }

    private OrganizationEntity saveOrganization() {
        var organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName("Roles");
        organization.setSlug("roles-" + organization.getId());
        organizationRepository.save(organization);
        organizationIds.add(organization.getId());
        return organization;
    }

    private RoleEntity saveRole(OrganizationEntity organization, Permission... permissions) {
        var role = new RoleEntity();
        role.setId(UUID.randomUUID());
        role.setOrganization(organization);
        role.setName("Role-" + role.getId());
        role.setSystem(false);
        roleRepository.save(role);
        for (var permission : permissions) {
            rolePermissionRepository.save(new RolePermissionEntity(role, permission));
        }
        return role;
    }

    private UserEntity saveUser(OrganizationEntity organization, RoleEntity role) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setOrganization(organization);
        user.setEmail("roles-" + user.getId() + "@example.com");
        user.setDisplayName("User");
        user.setPasswordHash("x");
        user.setRole(role.isSystem() ? UserRoleType.valueOf(role.getName()) : null);
        user.setRoleRef(role);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        // Not the merged copy save() returns: its role is a lazy proxy, and the token needs the name.
        userRepository.save(user);
        return user;
    }

    private String bearer(UserEntity user) {
        return "Bearer " + jwtService.generateAccessToken(new UserView(user.getId(), user.getEmail(),
                user.getDisplayName(), user.getRole(), user.getRoleRef().getId(), user.roleName(),
                user.getOrganization().getId(), true, AuthProviderType.LOCAL, user.getPasswordHash(),
                null, null, false, false, user.getCreatedAt()));
    }
}
