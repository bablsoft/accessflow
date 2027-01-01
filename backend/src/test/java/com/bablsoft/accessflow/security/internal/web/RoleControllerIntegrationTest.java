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
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/** Who may read and who may change roles, over HTTP with real tokens and the real schema. */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class RoleControllerIntegrationTest {

    private static final String ROLES = "/api/v1/admin/roles";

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

    @Test
    void aUserManagerListsTheRolesOfTheirOwnOrganizationOnly() {
        var foreignRole = saveRole(saveOrganization(), Permission.QUERY_SUBMIT_SELECT);

        var result = send(HttpMethod.GET, ROLES, userManager, null);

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

    @Test
    void aUserManagerCannotOpenCreateChangeOrDeleteARole() {
        var path = ROLES + "/" + target.getId();
        var body = "{\"name\":\"Taken over\",\"permissions\":[\"ROLE_MANAGE\"]}";

        assertThat(send(HttpMethod.GET, path, userManager, null)).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(send(HttpMethod.POST, ROLES, userManager, body)).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(send(HttpMethod.PUT, path, userManager, body)).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(send(HttpMethod.DELETE, path, userManager, null)).hasStatus(HttpStatus.FORBIDDEN);

        assertThat(jdbcTemplate.queryForList("SELECT name FROM roles WHERE organization_id = ?",
                String.class, org.getId())).contains(target.getName()).hasSize(2).doesNotContain("Taken over");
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

    private RoleEntity saveRole(OrganizationEntity organization, Permission permission) {
        var role = new RoleEntity();
        role.setId(UUID.randomUUID());
        role.setOrganization(organization);
        role.setName("Role-" + role.getId());
        role.setSystem(false);
        roleRepository.save(role);
        rolePermissionRepository.save(new RolePermissionEntity(role, permission));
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
