package com.bablsoft.accessflow.security.internal.web;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.PrincipalType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.RoleEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.RolePermissionEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.RolePermissionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.RoleRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserGroupRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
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
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/** Who may fill a user or group select, over HTTP with real tokens and the real schema. */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class PrincipalOptionsIntegrationTest {

    private static final String USERS = "/api/v1/admin/users";
    private static final String USER_OPTIONS = USERS + "/options";
    private static final String GROUPS = "/api/v1/admin/groups";
    private static final String GROUP_OPTIONS = GROUPS + "/options";

    /** Each guards a screen that picks a user. */
    static final Set<Permission> USER_OPTION_READERS = EnumSet.of(
            Permission.DATASOURCE_PERMISSION_MANAGE,
            Permission.MASKING_POLICY_MANAGE,
            Permission.ROW_SECURITY_MANAGE,
            Permission.ROW_LIMIT_POLICY_MANAGE,
            Permission.EXPORT_POLICY_MANAGE,
            Permission.DATA_BUDGET_MANAGE,
            Permission.API_CONNECTOR_MANAGE,
            Permission.DEPLOYMENT_PIPELINE_MANAGE,
            Permission.GROUP_MANAGE,
            Permission.SERVICE_ACCOUNT_MANAGE);

    /** Each guards a screen that picks a group. */
    static final Set<Permission> GROUP_OPTION_READERS = EnumSet.of(
            Permission.DATASOURCE_PERMISSION_MANAGE,
            Permission.ROUTING_POLICY_MANAGE,
            Permission.MASKING_POLICY_MANAGE,
            Permission.ROW_SECURITY_MANAGE,
            Permission.ROW_LIMIT_POLICY_MANAGE,
            Permission.EXPORT_POLICY_MANAGE,
            Permission.DATA_BUDGET_MANAGE,
            Permission.API_CONNECTOR_MANAGE,
            Permission.DEPLOYMENT_PIPELINE_MANAGE);

    @Autowired WebApplicationContext context;
    @Autowired JwtService jwtService;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired UserGroupRepository userGroupRepository;
    @Autowired RoleRepository roleRepository;
    @Autowired RolePermissionRepository rolePermissionRepository;

    private final List<UUID> organizationIds = new ArrayList<>();
    private MockMvcTester mvc;
    private OrganizationEntity org;
    private OrganizationEntity otherOrg;
    private RoleEntity plainRole;
    private UserEntity target;
    private UserGroupEntity targetGroup;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        org = saveOrganization();
        otherOrg = saveOrganization();
        plainRole = saveRole(Permission.QUERY_SUBMIT_SELECT);
        target = saveUser(org, plainRole, "Jane Smith", true, PrincipalType.HUMAN);
        targetGroup = saveGroup(org, "Billing");
    }

    /** Only this test's organizations: the database is shared. */
    @AfterEach
    void cleanup() {
        for (var id : organizationIds) {
            jdbcTemplate.update("DELETE FROM user_group_memberships WHERE group_id IN "
                    + "(SELECT id FROM user_groups WHERE organization_id = ?)", id);
            jdbcTemplate.update("DELETE FROM user_groups WHERE organization_id = ?", id);
            jdbcTemplate.update("DELETE FROM users WHERE organization_id = ?", id);
        }
        for (var id : organizationIds) {
            jdbcTemplate.update("DELETE FROM role_permissions WHERE role_id IN "
                    + "(SELECT id FROM roles WHERE organization_id = ?)", id);
            jdbcTemplate.update("DELETE FROM roles WHERE organization_id = ?", id);
            jdbcTemplate.update("DELETE FROM organizations WHERE id = ?", id);
        }
    }

    @ParameterizedTest
    @FieldSource("USER_OPTION_READERS")
    void aSettingsManagerListsTheActiveUsersOfTheirOwnOrganizationOnly(Permission permission) {
        var foreigner = saveUser(otherOrg, plainRole, "Foreigner", true, PrincipalType.HUMAN);
        var inactive = saveUser(org, plainRole, "Gone", false, PrincipalType.HUMAN);
        var caller = saveCaller(permission);

        var result = send(HttpMethod.GET, USER_OPTIONS, caller, null);

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.users[*].id").asArray()
                .containsExactlyInAnyOrder(target.getId().toString(), caller.getId().toString())
                .doesNotContain(foreigner.getId().toString(), inactive.getId().toString());
        assertThat(result).bodyJson().extractingPath("$.users[?(@.id == '" + target.getId() + "')]")
                .asArray().containsExactly(Map.of("id", target.getId().toString(), "email", target.getEmail(),
                        "display_name", "Jane Smith", "principal_type", "HUMAN"));
        assertThat(send(HttpMethod.GET, USERS, caller, null)).hasStatus(HttpStatus.FORBIDDEN);
        assertCannotChangeUsers(caller);
    }

    @ParameterizedTest
    @FieldSource("GROUP_OPTION_READERS")
    void aSettingsManagerListsTheGroupsOfTheirOwnOrganizationOnly(Permission permission) {
        saveGroup(otherOrg, "Foreign");
        var caller = saveCaller(permission);

        var result = send(HttpMethod.GET, GROUP_OPTIONS, caller, null);

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.groups").asArray()
                .containsExactly(Map.of("id", targetGroup.getId().toString(), "name", "Billing"));
        assertThat(send(HttpMethod.GET, GROUPS, caller, null)).hasStatus(HttpStatus.FORBIDDEN);
        assertCannotOpenOrChangeGroups(caller);
    }

    @Test
    void everyOtherPermissionTogetherCannotListTheOptions() {
        assertThat(send(HttpMethod.GET, USER_OPTIONS, saveCallerWithout(USER_OPTION_READERS), null))
                .hasStatus(HttpStatus.FORBIDDEN);
        assertThat(send(HttpMethod.GET, GROUP_OPTIONS, saveCallerWithout(GROUP_OPTION_READERS), null))
                .hasStatus(HttpStatus.FORBIDDEN);
        assertThat(mvc.get().uri(USER_OPTIONS).exchange()).hasStatus(HttpStatus.UNAUTHORIZED);
        assertThat(mvc.get().uri(GROUP_OPTIONS).exchange()).hasStatus(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void theUserOptionsAreCompleteAndOrderedByNameOrEmail() {
        IntStream.range(0, 120).forEach(i ->
                saveUser(org, plainRole, "Member %03d".formatted(i), true, PrincipalType.HUMAN));
        var bot = saveUser(org, plainRole, "alpha bot", true, PrincipalType.SERVICE_ACCOUNT);
        var unnamed = saveUser(org, plainRole, null, true, PrincipalType.HUMAN);
        var blank = saveUser(org, plainRole, "", true, PrincipalType.HUMAN);
        var caller = saveCaller(Permission.MASKING_POLICY_MANAGE);

        var result = send(HttpMethod.GET, USER_OPTIONS, caller, null);

        // Emails start with "options-", so an unnamed user sorts after "Member" and before "Zoe".
        assertThat(result).bodyJson().extractingPath("$.users[*].id").asArray().hasSize(125)
                .startsWith(bot.getId().toString(), target.getId().toString())
                .endsWith(caller.getId().toString());
        assertThat(result).bodyJson().extractingPath("$.users[122,123].id").asArray()
                .containsExactlyInAnyOrder(unnamed.getId().toString(), blank.getId().toString());
        assertThat(result).bodyJson().extractingPath("$.users[0].principal_type").isEqualTo("SERVICE_ACCOUNT");
    }

    @Test
    void theGroupOptionsAreOrderedByNameIgnoringCase() {
        saveGroup(org, "apples");
        saveGroup(org, "Cherries");

        var result = send(HttpMethod.GET, GROUP_OPTIONS, saveCaller(Permission.ROUTING_POLICY_MANAGE), null);

        assertThat(result).bodyJson().extractingPath("$.groups[*].name").asArray()
                .containsExactly("apples", "Billing", "Cherries");
    }

    private void assertCannotChangeUsers(UserEntity caller) {
        var path = USERS + "/" + target.getId();
        var before = userRows();

        assertThat(send(HttpMethod.GET, path + "/attributes", caller, null)).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(send(HttpMethod.POST, USERS, caller, """
                {"email":"new@example.com","password":"Password-123!","display_name":"New","role":"ADMIN"}
                """)).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(send(HttpMethod.PUT, path, caller, "{\"display_name\":\"Taken over\",\"role\":\"ADMIN\"}"))
                .hasStatus(HttpStatus.FORBIDDEN);
        assertThat(send(HttpMethod.DELETE, path, caller, null)).hasStatus(HttpStatus.FORBIDDEN);

        assertThat(userRows()).isEqualTo(before);
    }

    private void assertCannotOpenOrChangeGroups(UserEntity caller) {
        var path = GROUPS + "/" + targetGroup.getId();
        var member = "{\"user_id\":\"" + caller.getId() + "\"}";

        assertThat(send(HttpMethod.GET, path, caller, null)).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(send(HttpMethod.GET, path + "/members", caller, null)).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(send(HttpMethod.POST, GROUPS, caller, "{\"name\":\"New\"}")).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(send(HttpMethod.PUT, path, caller, "{\"name\":\"Taken over\"}")).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(send(HttpMethod.DELETE, path, caller, null)).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(send(HttpMethod.POST, path + "/members", caller, member)).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(send(HttpMethod.DELETE, path + "/members/" + target.getId(), caller, null))
                .hasStatus(HttpStatus.FORBIDDEN);

        assertThat(jdbcTemplate.queryForList("SELECT name FROM user_groups WHERE organization_id = ?",
                String.class, org.getId())).containsExactly("Billing");
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM user_group_memberships WHERE group_id = ?",
                Long.class, targetGroup.getId())).isZero();
    }

    private List<Map<String, Object>> userRows() {
        return jdbcTemplate.queryForList("SELECT id, display_name, role_id, is_active FROM users "
                + "WHERE organization_id = ? ORDER BY id", org.getId());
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
        organization.setName("Options");
        organization.setSlug("options-" + organization.getId());
        organizationRepository.save(organization);
        organizationIds.add(organization.getId());
        return organization;
    }

    private RoleEntity saveRole(Permission... permissions) {
        var role = new RoleEntity();
        role.setId(UUID.randomUUID());
        role.setOrganization(org);
        role.setName("Role-" + role.getId());
        role.setSystem(false);
        roleRepository.save(role);
        for (var permission : permissions) {
            rolePermissionRepository.save(new RolePermissionEntity(role, permission));
        }
        return role;
    }

    private UserGroupEntity saveGroup(OrganizationEntity organization, String name) {
        var group = new UserGroupEntity();
        group.setId(UUID.randomUUID());
        group.setOrganization(organization);
        group.setName(name);
        userGroupRepository.save(group);
        return group;
    }

    private UserEntity saveCaller(Permission... permissions) {
        return saveUser(org, saveRole(permissions), "Zoe", true, PrincipalType.HUMAN);
    }

    private UserEntity saveCallerWithout(Set<Permission> excluded) {
        var others = EnumSet.allOf(Permission.class);
        others.removeAll(excluded);
        return saveCaller(others.toArray(Permission[]::new));
    }

    private UserEntity saveUser(OrganizationEntity organization, RoleEntity role, String displayName,
                                boolean active, PrincipalType principalType) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setOrganization(organization);
        user.setEmail("options-" + user.getId() + "@example.com");
        user.setDisplayName(displayName);
        user.setPasswordHash("x");
        user.setRoleRef(role);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(active);
        user.setPrincipalType(principalType);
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
