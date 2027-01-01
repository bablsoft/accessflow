package com.bablsoft.accessflow.security.internal.web;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupMembershipEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupMembershipSource;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserGroupMembershipRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserGroupRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import com.bablsoft.accessflow.security.internal.persistence.repo.OAuth2ConfigRepository;
import com.bablsoft.accessflow.security.internal.persistence.repo.SamlConfigRepository;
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

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static com.bablsoft.accessflow.ListOrderTestSupport.shareCreationTime;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class AdminUserGroupControllerIntegrationTest {

    @Autowired WebApplicationContext context;
    @Autowired UserRepository userRepository;
    @Autowired UserGroupRepository userGroupRepository;
    @Autowired UserGroupMembershipRepository membershipRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired OAuth2ConfigRepository oauth2ConfigRepository;
    @Autowired SamlConfigRepository samlConfigRepository;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired JwtService jwtService;
    @Autowired JdbcTemplate jdbcTemplate;

    private MockMvcTester mvc;
    private OrganizationEntity primaryOrg;
    private OrganizationEntity otherOrg;
    private UserEntity admin;
    private UserEntity analyst;
    private UserEntity reviewerUser;
    private UserEntity stranger;
    private String adminToken;
    private String analystToken;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());

        // Defensive cleanup matching AdminUserControllerIntegrationTest.
        membershipRepository.deleteAll();
        userGroupRepository.deleteAll();
        datasourceRepository.deleteAll();
        oauth2ConfigRepository.deleteAll();
        samlConfigRepository.deleteAll();
        userRepository.deleteAll();
        organizationRepository.deleteAll();

        primaryOrg = saveOrg("Primary", "primary-groups");
        otherOrg = saveOrg("Other", "other-groups");

        admin = saveUser(primaryOrg, "admin@example.com", "Admin", UserRoleType.ADMIN);
        analyst = saveUser(primaryOrg, "analyst@example.com", "Analyst", UserRoleType.ANALYST);
        reviewerUser = saveUser(primaryOrg, "rev@example.com", "Rev", UserRoleType.REVIEWER);
        stranger = saveUser(otherOrg, "stranger@example.com", "Stranger", UserRoleType.ANALYST);

        adminToken = generateToken(admin);
        analystToken = generateToken(analyst);
    }

    @Test
    void listGroupsReturnsEmptyPageWhenNoneExist() {
        var result = mvc.get().uri("/api/v1/admin/groups")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.total_elements").asNumber().isEqualTo(0);
    }

    @Test
    void listGroupsPagesNewestFirstThenByIdUnlessASortIsRequested() {
        var ids = IntStream.range(0, 7).mapToObj(i -> saveGroup("Group-" + i).getId()).toList();
        var expected = shareCreationTime(jdbcTemplate, "user_groups", "id", ids);

        assertThat(pagedGroupIds("")).containsExactlyElementsOf(
                expected.stream().map(UUID::toString).toList());
        assertThat(pagedGroupIds("&sort=name,desc")).containsExactlyElementsOf(
                ids.reversed().stream().map(UUID::toString).toList());
    }

    private List<String> pagedGroupIds(String extraQuery) {
        var ids = new ArrayList<String>();
        for (int page = 0; page < 4; page++) {
            var result = mvc.get().uri("/api/v1/admin/groups?size=2&page=" + page + extraQuery)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                    .exchange();
            assertThat(result).hasStatus(200);
            assertThat(result).bodyJson().extractingPath("$.content[*].id").asArray()
                    .allSatisfy(id -> ids.add((String) id));
        }
        return ids;
    }

    @Test
    void listGroupsRejectsNonAdmin() {
        var result = mvc.get().uri("/api/v1/admin/groups")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(result).hasStatus(403);
    }

    @Test
    void listGroupsRequiresAuth() {
        var result = mvc.get().uri("/api/v1/admin/groups").exchange();

        assertThat(result).hasStatus(401);
    }

    @Test
    void createGroupReturns201WithLocationHeader() throws Exception {
        var result = mvc.post().uri("/api/v1/admin/groups")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"name":"Billing Reviewers","description":"Reviews billing queries"}
                        """)
                .exchange();

        assertThat(result).hasStatus(201);
        assertThat(result).bodyJson().extractingPath("$.name").asString()
                .isEqualTo("Billing Reviewers");
        assertThat(result).bodyJson().extractingPath("$.member_count").asNumber().isEqualTo(0);
        assertThat(result.getResponse().getHeader(HttpHeaders.LOCATION))
                .contains("/api/v1/admin/groups/");
    }

    @Test
    void createGroupRejectsDuplicateNameCaseInsensitive() {
        saveGroup("Eng");

        var result = mvc.post().uri("/api/v1/admin/groups")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"name":"ENG"}
                        """)
                .exchange();

        assertThat(result).hasStatus(409);
        assertThat(result).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("USER_GROUP_NAME_ALREADY_EXISTS");
    }

    @Test
    void createGroupValidatesName() {
        var result = mvc.post().uri("/api/v1/admin/groups")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"name":""}
                        """)
                .exchange();

        assertThat(result).hasStatus(400);
        assertThat(result).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("VALIDATION_ERROR");
    }

    @Test
    void getGroupReturnsCurrentMemberCount() {
        var group = saveGroup("Reviewers");
        saveMembership(group, reviewerUser, UserGroupMembershipSource.MANUAL);

        var result = mvc.get().uri("/api/v1/admin/groups/" + group.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.name").asString().isEqualTo("Reviewers");
        assertThat(result).bodyJson().extractingPath("$.member_count").asNumber().isEqualTo(1);
    }

    @Test
    void getGroupFromOtherOrgReturns404() {
        var foreignGroup = saveGroupForOrg(otherOrg, "Foreign");

        var result = mvc.get().uri("/api/v1/admin/groups/" + foreignGroup.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(result).hasStatus(404);
        assertThat(result).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("USER_GROUP_NOT_FOUND");
    }

    @Test
    void updateGroupAppliesNameAndDescription() {
        var group = saveGroup("Old");

        var result = mvc.put().uri("/api/v1/admin/groups/" + group.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"name":"New","description":"updated"}
                        """)
                .exchange();

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.name").asString().isEqualTo("New");
        assertThat(result).bodyJson().extractingPath("$.description").asString()
                .isEqualTo("updated");
    }

    @Test
    void updateGroupKeepsTheDescriptionWhenNullOrOmittedAndClearsItWhenEmpty() {
        var group = saveGroup("Eng");
        group.setDescription("Reviews prod-billing");
        userGroupRepository.save(group);

        assertThat(putGroup(group, "{\"name\":\"Eng 2\",\"description\":null}")).hasStatus(200);
        assertThat(storedDescription(group)).isEqualTo("Reviews prod-billing");
        assertThat(putGroup(group, "{\"name\":\"Eng 3\"}")).hasStatus(200);
        assertThat(storedDescription(group)).isEqualTo("Reviews prod-billing");
        assertThat(putGroup(group, "{\"description\":\"\"}")).hasStatus(200);
        assertThat(storedDescription(group)).isNull();
    }

    @Test
    void updateGroupRejectsConflictingRename() {
        saveGroup("Other");
        var group = saveGroup("Eng");

        var result = mvc.put().uri("/api/v1/admin/groups/" + group.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"name":"Other"}
                        """)
                .exchange();

        assertThat(result).hasStatus(409);
    }

    @Test
    void deleteGroupReturns204() {
        var group = saveGroup("Doomed");

        var result = mvc.delete().uri("/api/v1/admin/groups/" + group.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(result).hasStatus(204);
        assertThat(userGroupRepository.findById(group.getId())).isEmpty();
    }

    @Test
    void deleteGroupFromOtherOrgReturns404() {
        var foreign = saveGroupForOrg(otherOrg, "Foreign");

        var result = mvc.delete().uri("/api/v1/admin/groups/" + foreign.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(result).hasStatus(404);
    }

    @Test
    void addMemberReturns201AndPersistsMembership() {
        var group = saveGroup("Reviewers");

        var result = mvc.post().uri("/api/v1/admin/groups/" + group.getId() + "/members")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"user_id":"%s"}
                        """.formatted(reviewerUser.getId()))
                .exchange();

        assertThat(result).hasStatus(201);
        assertThat(result).bodyJson().extractingPath("$.email").asString()
                .isEqualTo("rev@example.com");
        assertThat(result).bodyJson().extractingPath("$.source").asString().isEqualTo("MANUAL");
        assertThat(membershipRepository.existsByUser_IdAndGroup_Id(reviewerUser.getId(),
                group.getId())).isTrue();
    }

    @Test
    void addMemberRejectsUserFromOtherOrg() {
        var group = saveGroup("Reviewers");

        var result = mvc.post().uri("/api/v1/admin/groups/" + group.getId() + "/members")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"user_id":"%s"}
                        """.formatted(stranger.getId()))
                .exchange();

        assertThat(result).hasStatus(404);
        assertThat(result).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("USER_NOT_FOUND");
    }

    @Test
    void addMemberRejectsMissingUserId() {
        var group = saveGroup("Reviewers");

        var result = mvc.post().uri("/api/v1/admin/groups/" + group.getId() + "/members")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")
                .exchange();

        assertThat(result).hasStatus(400);
    }

    @Test
    void listMembersReturnsAll() {
        var group = saveGroup("Reviewers");
        saveMembership(group, reviewerUser, UserGroupMembershipSource.MANUAL);
        saveMembership(group, analyst, UserGroupMembershipSource.IDP);

        var result = mvc.get().uri("/api/v1/admin/groups/" + group.getId() + "/members")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.members[*].email").asArray()
                .containsExactlyInAnyOrder("rev@example.com", "analyst@example.com");
        assertThat(result).bodyJson().extractingPath("$.members[*].source").asArray()
                .containsExactlyInAnyOrder("MANUAL", "IDP");
        assertThat(result).bodyJson().extractingPath("$.members[*].principal_type").asArray()
                .containsExactly("HUMAN", "HUMAN");
    }

    @Test
    void removeMemberReturns204() {
        var group = saveGroup("Reviewers");
        saveMembership(group, reviewerUser, UserGroupMembershipSource.MANUAL);

        var result = mvc.delete()
                .uri("/api/v1/admin/groups/" + group.getId() + "/members/" + reviewerUser.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(result).hasStatus(204);
        assertThat(membershipRepository.existsByUser_IdAndGroup_Id(reviewerUser.getId(),
                group.getId())).isFalse();
    }

    @Test
    void removeMemberWhenAbsentReturns404() {
        var group = saveGroup("Reviewers");

        var result = mvc.delete()
                .uri("/api/v1/admin/groups/" + group.getId() + "/members/" + reviewerUser.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(result).hasStatus(404);
        assertThat(result).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("USER_GROUP_MEMBERSHIP_NOT_FOUND");
    }

    @Test
    void createGroupCarriesTheDefaultFlagAndAuditsIt() {
        var created = mvc.post().uri("/api/v1/admin/groups")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"name":"Everyone","default_for_new_users":true}
                        """)
                .exchange();

        assertThat(created).hasStatus(201);
        assertThat(created).bodyJson().extractingPath("$.default_for_new_users").asBoolean().isTrue();
        assertThat(auditedDefaultFlags("USER_GROUP_CREATED")).containsExactly("true");
        // Marking a group adds nobody who already exists.
        assertThat(membershipRepository.count()).isZero();
    }

    @Test
    void createGroupWithoutTheDefaultFlagIsNotADefaultGroup() {
        var created = mvc.post().uri("/api/v1/admin/groups")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"name":"Some"}
                        """)
                .exchange();

        assertThat(created).hasStatus(201);
        assertThat(created).bodyJson().extractingPath("$.default_for_new_users").asBoolean().isFalse();
    }

    @Test
    void updateGroupSwitchesTheDefaultFlagWithoutTouchingMembers() {
        var group = saveGroup("Everyone");
        saveMembership(group, analyst, UserGroupMembershipSource.MANUAL);

        assertThat(putGroup(group, "{\"default_for_new_users\":true}")).hasStatus(200)
                .bodyJson().extractingPath("$.default_for_new_users").asBoolean().isTrue();
        assertThat(putGroup(group, "{\"name\":\"All\"}")).hasStatus(200)
                .bodyJson().extractingPath("$.default_for_new_users").asBoolean().isTrue();
        assertThat(putGroup(group, "{\"default_for_new_users\":false}")).hasStatus(200)
                .bodyJson().extractingPath("$.default_for_new_users").asBoolean().isFalse();

        assertThat(auditedDefaultFlags("USER_GROUP_UPDATED"))
                .containsExactlyInAnyOrder("true", "true", "false");
        assertThat(membershipRepository.findAllByGroup_Id(group.getId())).hasSize(1);
    }

    @Test
    void updateGroupRefusesToMarkAScimManagedGroup() {
        var group = saveGroup("From IdP");
        group.setScimExternalId("ext-1");
        userGroupRepository.save(group);

        var result = putGroup(group, "{\"name\":\"Renamed\",\"default_for_new_users\":true}");

        assertThat(result).hasStatus(409);
        assertThat(result).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("USER_GROUP_DEFAULT_SCIM_MANAGED");
        var stored = userGroupRepository.findById(group.getId()).orElseThrow();
        assertThat(stored.isDefaultForNewUsers()).isFalse();
        assertThat(stored.getName()).isEqualTo("From IdP");
    }

    private MvcTestResult putGroup(UserGroupEntity group, String body) {
        return mvc.put().uri("/api/v1/admin/groups/" + group.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();
    }

    private String storedDescription(UserGroupEntity group) {
        return userGroupRepository.findById(group.getId()).orElseThrow().getDescription();
    }

    private List<String> auditedDefaultFlags(String action) {
        return jdbcTemplate.queryForList("""
                select metadata ->> 'default_for_new_users' from audit_log
                 where organization_id = ? and action = ?
                """, String.class, primaryOrg.getId(), action);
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

    private UserGroupEntity saveGroup(String name) {
        return saveGroupForOrg(primaryOrg, name);
    }

    private UserGroupEntity saveGroupForOrg(OrganizationEntity org, String name) {
        var entity = new UserGroupEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganization(org);
        entity.setName(name);
        entity.setCreatedAt(Instant.now());
        entity.setUpdatedAt(Instant.now());
        return userGroupRepository.save(entity);
    }

    private void saveMembership(UserGroupEntity group, UserEntity user,
                                UserGroupMembershipSource source) {
        var entity = new UserGroupMembershipEntity();
        entity.setId(new UserGroupMembershipEntity.Id(user.getId(), group.getId()));
        entity.setUser(user);
        entity.setGroup(group);
        entity.setSource(source);
        entity.setJoinedAt(Instant.now());
        membershipRepository.save(entity);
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
