package com.bablsoft.accessflow.security.internal.web;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CreateUserGroupCommand;
import com.bablsoft.accessflow.core.api.PrincipalType;
import com.bablsoft.accessflow.core.api.UserGroupMembershipSourceType;
import com.bablsoft.accessflow.core.api.UserGroupService;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import com.bablsoft.accessflow.security.internal.persistence.repo.OAuth2ConfigRepository;
import com.bablsoft.accessflow.security.internal.persistence.repo.SamlConfigRepository;
import com.bablsoft.accessflow.security.internal.token.RefreshTokenStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.web.context.WebApplicationContext;

import java.time.Duration;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class AdminUserControllerIntegrationTest {

    @Autowired WebApplicationContext context;
    @Autowired UserRepository userRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired OAuth2ConfigRepository oauth2ConfigRepository;
    @Autowired SamlConfigRepository samlConfigRepository;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired JwtService jwtService;
    @Autowired RefreshTokenStore refreshTokenStore;
    @Autowired UserGroupService userGroupService;

    private MockMvcTester mvc;
    private OrganizationEntity primaryOrg;
    private OrganizationEntity otherOrg;
    private UserEntity admin;
    private UserEntity analyst;
    private String adminToken;
    private String analystToken;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());

        // Defensive cleanup: other integration tests in this shared Spring context may leave
        // FK-bearing rows behind that would block organizationRepository.deleteAll().
        datasourceRepository.deleteAll();
        oauth2ConfigRepository.deleteAll();
        samlConfigRepository.deleteAll();
        userRepository.deleteAll();
        organizationRepository.deleteAll();

        primaryOrg = saveOrg("Primary", "primary");
        otherOrg = saveOrg("Other", "other");

        admin = saveUser(primaryOrg, "admin@example.com", "Admin", UserRoleType.ADMIN);
        analyst = saveUser(primaryOrg, "analyst@example.com", "Analyst", UserRoleType.ANALYST);
        saveUser(otherOrg, "stranger@example.com", "Stranger", UserRoleType.ANALYST);

        adminToken = generateToken(admin);
        analystToken = generateToken(analyst);
    }

    @Test
    void listUsersReturnsOnlyCallerOrgUsers() {
        var result = mvc.get().uri("/api/v1/admin/users")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.content[*].email").asArray()
                .containsExactlyInAnyOrder("admin@example.com", "analyst@example.com");
        assertThat(result).bodyJson().extractingPath("$.total_elements").asNumber().isEqualTo(2);
    }

    @Test
    void listUsersCarriesPrincipalTypeAndFiltersByIt() {
        var bot = saveUser(primaryOrg, "bot@example.com", "Bot", UserRoleType.READONLY);
        bot.setPrincipalType(PrincipalType.SERVICE_ACCOUNT);
        userRepository.save(bot);

        var all = mvc.get().uri("/api/v1/admin/users")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();
        assertThat(all).hasStatus(200);
        assertThat(all).bodyJson().extractingPath("$.content[?(@.email=='bot@example.com')].principal_type")
                .asArray().containsExactly("SERVICE_ACCOUNT");
        assertThat(all).bodyJson().extractingPath("$.content[?(@.email=='admin@example.com')].principal_type")
                .asArray().containsExactly("HUMAN");

        var bots = mvc.get().uri("/api/v1/admin/users?principal_type=SERVICE_ACCOUNT")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();
        assertThat(bots).hasStatus(200);
        assertThat(bots).bodyJson().extractingPath("$.content[*].email").asArray()
                .containsExactly("bot@example.com");

        var humans = mvc.get().uri("/api/v1/admin/users?principal_type=HUMAN")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();
        assertThat(humans).bodyJson().extractingPath("$.content[*].email").asArray()
                .containsExactlyInAnyOrder("admin@example.com", "analyst@example.com");
    }

    @Test
    void listUsersWithUnknownPrincipalTypeReturns400() {
        var result = mvc.get().uri("/api/v1/admin/users?principal_type=ROBOT")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(result).hasStatus(400);
        assertThat(result).bodyJson().extractingPath("$.error").isEqualTo("VALIDATION_ERROR");
    }

    @Test
    void listUsersWithoutAdminRoleReturns403() {
        var result = mvc.get().uri("/api/v1/admin/users")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(result).hasStatus(403);
    }

    @Test
    void listUsersWithoutTokenReturns401() {
        var result = mvc.get().uri("/api/v1/admin/users").exchange();

        assertThat(result).hasStatus(401);
    }

    @Test
    void createUserReturns201WithoutPasswordHash() throws Exception {
        var result = mvc.post().uri("/api/v1/admin/users")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email":"new@example.com","password":"Password123!",
                         "display_name":"New User","role":"REVIEWER"}
                        """)
                .exchange();

        assertThat(result).hasStatus(201);
        assertThat(result).bodyJson().extractingPath("$.email").asString().isEqualTo("new@example.com");
        assertThat(result).bodyJson().extractingPath("$.role").asString().isEqualTo("REVIEWER");
        assertThat(result).bodyJson().extractingPath("$.auth_provider").asString().isEqualTo("LOCAL");
        assertThat(result.getResponse().getContentAsString()).doesNotContain("passwordHash");
        assertThat(result.getResponse().getHeader(HttpHeaders.LOCATION)).contains("/api/v1/admin/users/");

        var saved = userRepository.findByEmail("new@example.com").orElseThrow();
        assertThat(passwordEncoder.matches("Password123!", saved.getPasswordHash())).isTrue();
    }

    @Test
    void createUserJoinsTheDefaultGroups() {
        var groupId = userGroupService.createGroup(new CreateUserGroupCommand(
                primaryOrg.getId(), "Everyone", null, null, true)).id();
        try {
            var result = mvc.post().uri("/api/v1/admin/users")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                            {"email":"joiner@example.com","password":"Password123!",
                             "display_name":"Joiner","role":"ANALYST"}
                            """)
                    .exchange();

            assertThat(result).hasStatus(201);
            assertThat(userGroupService.listMembers(groupId, primaryOrg.getId())).singleElement()
                    .satisfies(member -> {
                        assertThat(member.userEmail()).isEqualTo("joiner@example.com");
                        assertThat(member.source()).isEqualTo(UserGroupMembershipSourceType.MANUAL);
                    });
        } finally {
            // The cleanup in setUp() deletes organizations without their groups.
            userGroupService.deleteGroup(groupId, primaryOrg.getId());
        }
    }

    @Test
    void createUserWithDuplicateEmailReturns409() {
        var result = mvc.post().uri("/api/v1/admin/users")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email":"analyst@example.com","password":"Password123!",
                         "display_name":"Dup","role":"ANALYST"}
                        """)
                .exchange();

        assertThat(result).hasStatus(409);
        assertThat(result).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("EMAIL_ALREADY_EXISTS");
    }

    @Test
    void createUserWithInvalidBodyReturns400() {
        var result = mvc.post().uri("/api/v1/admin/users")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email":"not-an-email","password":"short","role":"ANALYST"}
                        """)
                .exchange();

        assertThat(result).hasStatus(400);
        assertThat(result).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("VALIDATION_ERROR");
    }

    @Test
    void updateUserAppliesRoleAndActiveChange() {
        var result = mvc.put().uri("/api/v1/admin/users/" + analyst.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"role":"REVIEWER","active":false}
                        """)
                .exchange();

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.role").asString().isEqualTo("REVIEWER");
        assertThat(result).bodyJson().extractingPath("$.active").asBoolean().isFalse();
    }

    static Stream<String> invalidAttributeBodies() {
        return Stream.of(
                "{\"attributes\":{\"" + "k".repeat(129) + "\":\"EU\"}}",
                "{\"attributes\":{\"region\":\"" + "v".repeat(513) + "\"}}",
                "{\"attributes\":{\"   \":\"EU\"}}",
                "{\"attributes\":{\"region\":null}}");
    }

    @ParameterizedTest
    @MethodSource("invalidAttributeBodies")
    void updateUserWithInvalidAttributesReturns400(String body) {
        var result = mvc.put().uri("/api/v1/admin/users/" + analyst.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();

        assertThat(result).hasStatus(400);
        assertThat(result).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("VALIDATION_ERROR");
    }

    @Test
    void updateUserBlocksSelfDemotionFromAdmin() {
        var result = mvc.put().uri("/api/v1/admin/users/" + admin.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"role":"ANALYST"}
                        """)
                .exchange();

        assertThat(result).hasStatus(422);
        assertThat(result).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("ILLEGAL_USER_OPERATION");
    }

    @Test
    void updateUserNotInOrgReturns404() {
        var stranger = userRepository.findByEmail("stranger@example.com").orElseThrow();
        var result = mvc.put().uri("/api/v1/admin/users/" + stranger.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"role":"REVIEWER"}
                        """)
                .exchange();

        assertThat(result).hasStatus(404);
    }

    @Test
    void deactivateUserReturns204AndRevokesRefreshTokens() {
        refreshTokenStore.store("rt-analyst", analyst.getId().toString(), 3600);

        var result = mvc.delete().uri("/api/v1/admin/users/" + analyst.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(result).hasStatus(204);
        var reloaded = userRepository.findById(analyst.getId()).orElseThrow();
        assertThat(reloaded.isActive()).isFalse();
        // Revocation now runs in an async UserDeactivatedEvent listener (AFTER_COMMIT).
        await().atMost(Duration.ofSeconds(5)).untilAsserted(
                () -> assertThat(refreshTokenStore.isRevoked("rt-analyst")).isTrue());
    }

    @Test
    void deactivateSelfReturns422() {
        var result = mvc.delete().uri("/api/v1/admin/users/" + admin.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(result).hasStatus(422);
    }

    @Test
    void deactivateUserFromOtherOrgReturns404() {
        var stranger = userRepository.findByEmail("stranger@example.com").orElseThrow();
        var result = mvc.delete().uri("/api/v1/admin/users/" + stranger.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(result).hasStatus(404);
    }

    @Test
    void updateServiceAccountReturns409PointingAtTheServiceAccountSurface() {
        var bot = saveServiceAccount();

        var result = mvc.put().uri("/api/v1/admin/users/" + bot.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"role":"ADMIN","active":false}
                        """)
                .exchange();

        assertThat(result).hasStatus(409);
        assertThat(result).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("USER_IS_SERVICE_ACCOUNT");
        assertThat(result).bodyJson().extractingPath("$.service_account_path").asString()
                .isEqualTo("/api/v1/admin/service-accounts/" + bot.getId());
        var reloaded = userRepository.findById(bot.getId()).orElseThrow();
        assertThat(reloaded.getRole()).isEqualTo(UserRoleType.READONLY);
        assertThat(reloaded.isActive()).isTrue();
    }

    @Test
    void deactivateServiceAccountReturns409AndLeavesItActive() {
        var bot = saveServiceAccount();

        var result = mvc.delete().uri("/api/v1/admin/users/" + bot.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(result).hasStatus(409);
        assertThat(result).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("USER_IS_SERVICE_ACCOUNT");
        assertThat(userRepository.findById(bot.getId()).orElseThrow().isActive()).isTrue();
    }

    private UserEntity saveServiceAccount() {
        var bot = saveUser(primaryOrg, "bot@example.com", "Bot", UserRoleType.READONLY);
        bot.setPrincipalType(PrincipalType.SERVICE_ACCOUNT);
        return userRepository.save(bot);
    }

    private OrganizationEntity saveOrg(String name, String slug) {
        var org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName(name);
        org.setSlug(slug);
        return organizationRepository.save(org);
    }

    private UserEntity saveUser(OrganizationEntity org, String email, String displayName,
                                UserRoleType role) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail(email);
        user.setDisplayName(displayName);
        user.setPasswordHash(passwordEncoder.encode("Password123!"));
        user.setRole(role);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(org);
        return userRepository.save(user);
    }

    private String generateToken(UserEntity entity) {
        var view = new com.bablsoft.accessflow.core.api.UserView(
                entity.getId(),
                entity.getEmail(),
                entity.getDisplayName(),
                entity.getRole(),
                entity.getOrganization().getId(),
                entity.isActive(),
                entity.getAuthProvider(),
                entity.getPasswordHash(),
                entity.getLastLoginAt(),
                entity.getPreferredLanguage(),
                entity.isTotpEnabled(),
                entity.getCreatedAt()
        );
        return jwtService.generateAccessToken(view);
    }
}
