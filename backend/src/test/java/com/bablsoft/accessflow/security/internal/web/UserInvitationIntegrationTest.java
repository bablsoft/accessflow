package com.bablsoft.accessflow.security.internal.web;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CreateUserGroupCommand;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.PrincipalType;
import com.bablsoft.accessflow.core.api.SystemSmtpSendingConfig;
import com.bablsoft.accessflow.core.api.SystemSmtpService;
import com.bablsoft.accessflow.core.api.UserGroupMembershipSourceType;
import com.bablsoft.accessflow.core.api.UserGroupService;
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
import com.bablsoft.accessflow.security.api.UserInvitationStatusType;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import com.bablsoft.accessflow.security.internal.persistence.entity.UserInvitationEntity;
import com.bablsoft.accessflow.security.internal.persistence.repo.UserInvitationRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/** Invitations (#1491) over HTTP and the real schema; only the mail server is a mock. */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class UserInvitationIntegrationTest {

    private static final String INVITATIONS = "/api/v1/admin/users/invitations";
    private static final Pattern ACCEPT_LINK = Pattern.compile("/invite/([A-Za-z0-9_-]+)");

    @Autowired WebApplicationContext context;
    @Autowired JwtService jwtService;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired RoleRepository roleRepository;
    @Autowired RolePermissionRepository rolePermissionRepository;
    @Autowired UserInvitationRepository invitationRepository;
    @Autowired UserGroupService userGroupService;
    // The only TransactionTemplate bean belongs to the audit data source.
    @Autowired PlatformTransactionManager transactionManager;
    @MockitoBean SystemSmtpService systemSmtpService;

    private final List<UUID> organizationIds = new ArrayList<>();
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private MockMvcTester mvc;
    private OrganizationEntity org;
    private UserEntity admin;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        org = saveOrganization();
        admin = saveUser(org, UserRoleType.ADMIN, null);
        when(systemSmtpService.resolveSendingConfig(any())).thenAnswer(call -> Optional.of(
                new SystemSmtpSendingConfig(call.getArgument(0), "h", 587, "u", "p", true, "f@x.com", "F")));
    }

    /** Only this test's organizations: the database is shared. */
    @AfterEach
    void cleanup() {
        executor.close();
        for (var id : organizationIds) {
            jdbcTemplate.update("DELETE FROM user_invitations WHERE organization_id = ?", id);
            jdbcTemplate.update("DELETE FROM user_groups WHERE organization_id = ?", id);
            jdbcTemplate.update("DELETE FROM users WHERE organization_id = ?", id);
            jdbcTemplate.update("DELETE FROM role_permissions WHERE role_id IN "
                    + "(SELECT id FROM roles WHERE organization_id = ?)", id);
            jdbcTemplate.update("DELETE FROM roles WHERE organization_id = ?", id);
            jdbcTemplate.update("DELETE FROM organizations WHERE id = ?", id);
        }
    }

    @Test
    void theAcceptedUserJoinsTheInvitedGroupsThatStillExistAndTheDefaultOnes() {
        var plain = saveGroup(org, "Billing", false);
        var invitedAndDefault = saveGroup(org, "Everyone", true);
        var onlyDefault = saveGroup(org, "Newcomers", true);
        var deleted = saveGroup(org, "Short-lived", false);
        var email = email();
        assertThat(invite(admin, email, List.of(plain, invitedAndDefault, deleted))).hasStatus(201)
                .bodyJson().extractingPath("$.groups[*].name").asArray()
                .containsExactly("Billing", "Everyone", "Short-lived");
        var token = emailedToken(email);
        userGroupService.deleteGroup(deleted, org.getId());

        assertThat(accept(token)).hasStatus(201);

        var userId = userRepository.findByEmail(email).orElseThrow().getId();
        assertThat(userGroupService.findGroupIdsForUser(userId))
                .containsExactlyInAnyOrder(plain, invitedAndDefault, onlyDefault);
        assertThat(List.of(plain, invitedAndDefault)).allSatisfy(group ->
                assertThat(userGroupService.listMembers(group, org.getId())).singleElement().satisfies(member ->
                        assertThat(member.source()).isEqualTo(UserGroupMembershipSourceType.MANUAL)));
        assertThat(list("status", "ACCEPTED")).bodyJson().extractingPath("$.content[0].groups[*].name").asArray()
                .containsExactly("Billing", "Everyone");
        var acceptedGroups = jdbcTemplate.queryForObject("""
                select metadata ->> 'group_ids' from audit_log
                where organization_id = ? and action = 'USER_INVITATION_ACCEPTED'
                """, String.class, org.getId());
        assertThat(acceptedGroups).contains(plain.toString(), invitedAndDefault.toString())
                .doesNotContain(deleted.toString(), onlyDefault.toString());
    }

    @Test
    void theGroupIdsRoundTripInOrder() {
        var ids = new UUID[]{UUID.randomUUID(), UUID.randomUUID()};
        var id = saveInvitation(email(), UserInvitationStatusType.PENDING, inOneDay(), ids);
        var without = saveInvitation(email(), UserInvitationStatusType.PENDING, inOneDay());

        assertThat(invitationRepository.findById(id).orElseThrow().getGroupIds()).containsExactly(ids);
        assertThat(invitationRepository.findById(without).orElseThrow().getGroupIds()).isEmpty();
    }

    @Test
    void onlyAGroupManagerInvitesIntoGroups() {
        var groupId = saveGroup(org, "Billing", false);
        var peopleManager = saveUser(org, null, saveRole(Permission.USER_MANAGE));

        assertThat(invite(peopleManager, email(), List.of(groupId))).hasStatus(403)
                .bodyJson().extractingPath("$.error").isEqualTo("INVITATION_GROUPS_FORBIDDEN");
        verify(systemSmtpService, never()).sendSystemEmail(any(), any(), any(), any());
        assertThat(invite(peopleManager, email(), List.of())).hasStatus(201)
                .bodyJson().extractingPath("$.groups").asArray().isEmpty();
    }

    @Test
    void aGroupOfAnotherOrganizationIsNotFound() {
        var foreign = saveGroup(saveOrganization(), "Theirs", false);

        assertThat(invite(admin, email(), List.of(foreign))).hasStatus(404)
                .bodyJson().extractingPath("$.error").isEqualTo("USER_GROUP_NOT_FOUND");
    }

    @Test
    void theRequestIsValidated() {
        var tooMany = Stream.generate(UUID::randomUUID).limit(21).toList();
        assertThat(invite(admin, email(), tooMany)).hasStatus(400);
        assertThat(invite(admin, email(), Collections.singletonList(null))).hasStatus(400);
        assertThat(list("q", "a".repeat(256))).hasStatus(400)
                .bodyJson().extractingPath("$.error").isEqualTo("VALIDATION_ERROR");
        assertThat(list("status", "SENT")).hasStatus(400)
                .bodyJson().extractingPath("$.error").isEqualTo("VALIDATION_ERROR");
        assertThat(list("q", "a".repeat(255))).hasStatusOk();
    }

    @Test
    void aMemberOfTheOrganizationIsRefusedInAnyLetterCase() {
        var inactive = saveUser(org, UserRoleType.ANALYST, null);
        jdbcTemplate.update("UPDATE users SET is_active = false WHERE id = ?", inactive.getId());
        var bot = saveUser(org, UserRoleType.READONLY, null);
        jdbcTemplate.update("UPDATE users SET principal_type = ?::principal_type WHERE id = ?",
                PrincipalType.SERVICE_ACCOUNT.name(), bot.getId());

        for (var member : List.of(admin, inactive, bot)) {
            assertThat(invite(admin, member.getEmail().toUpperCase(), List.of())).hasStatus(409)
                    .bodyJson().extractingPath("$.error").isEqualTo("INVITATION_EMAIL_ALREADY_MEMBER");
        }
        verify(systemSmtpService, never()).sendSystemEmail(any(), any(), any(), any());
    }

    @Test
    void anEmailOfAnotherOrganizationIsInvitedLikeAnyOther() {
        var stranger = saveUser(saveOrganization(), UserRoleType.ANALYST, null);

        assertThat(invite(admin, stranger.getEmail(), List.of())).hasStatus(201)
                .bodyJson().extractingPath("$.status").isEqualTo("PENDING");
        verify(systemSmtpService).sendSystemEmail(any(), anyString(), anyString(), anyString());
    }

    @Test
    void anExpiredInvitationIsReissuedAndALiveOneIsNot() {
        var email = email();
        var billing = saveGroup(org, "Billing", false);
        var id = saveInvitation(email, UserInvitationStatusType.PENDING, Instant.now().minusSeconds(1),
                UUID.randomUUID());

        assertThat(invite(admin, email.toUpperCase(), List.of(billing))).hasStatus(201).bodyJson()
                .satisfies(json -> {
                    assertThat(json).extractingPath("$.id").isEqualTo(id.toString());
                    assertThat(json).extractingPath("$.status").isEqualTo("PENDING");
                    assertThat(json).extractingPath("$.groups[*].id").asArray().containsExactly(billing.toString());
                });
        assertThat(invite(admin, email, List.of())).hasStatus(409)
                .bodyJson().extractingPath("$.error").isEqualTo("DUPLICATE_PENDING_INVITATION");
        assertThat(accept(emailedToken(email.toUpperCase()))).hasStatus(201);
    }

    /** Otherwise the resend, still sending its email, would write the old role and groups back. */
    @Test
    void aReissueWaitsForAResendInProgress() throws Exception {
        var email = email();
        var billing = saveGroup(org, "Billing", false);
        var id = saveInvitation(email, UserInvitationStatusType.PENDING, Instant.now().minusSeconds(1), billing);
        var sending = new CountDownLatch(1);
        var sent = new CountDownLatch(1);
        doAnswer(call -> {
            sending.countDown();
            sent.await(20, TimeUnit.SECONDS);
            return null;
        }).when(systemSmtpService).sendSystemEmail(any(), eq(email), anyString(), anyString());
        var token = bearer(admin);

        Future<MvcTestResult> resend = executor.submit(() -> mvc.post().uri(INVITATIONS + "/" + id + "/resend")
                .header(HttpHeaders.AUTHORIZATION, token).exchange());
        assertThat(sending.await(20, TimeUnit.SECONDS)).isTrue();
        Future<MvcTestResult> reissue = executor.submit(() -> invite(admin, email, List.of()));
        assertWaits(reissue);
        sent.countDown();

        assertThat(resend.get(20, TimeUnit.SECONDS)).hasStatusOk();
        assertThat(reissue.get(20, TimeUnit.SECONDS)).hasStatus(409)
                .bodyJson().extractingPath("$.error").isEqualTo("DUPLICATE_PENDING_INVITATION");
    }

    @Test
    void anAcceptanceWaitsForARevocationInProgress() throws Exception {
        var email = email();
        assertThat(invite(admin, email, List.of())).hasStatus(201);
        var token = emailedToken(email);

        var acceptance = whileUncommitted(() -> setStatus(email, "REVOKED"), () -> accept(token));

        assertThat(acceptance.get(20, TimeUnit.SECONDS)).hasStatus(422)
                .bodyJson().extractingPath("$.error").isEqualTo("INVITATION_REVOKED");
        assertThat(userRepository.findByEmail(email)).isEmpty();
    }

    @Test
    void anInvitationWaitsForAnAcceptanceInProgressAndSeesTheNewMember() throws Exception {
        var email = email();
        saveInvitation(email, UserInvitationStatusType.PENDING, inOneDay());

        var invitation = whileUncommitted(() -> {
            setStatus(email, "ACCEPTED");
            var user = saveUser(org, UserRoleType.ANALYST, null);
            userRepository.flush();
            jdbcTemplate.update("UPDATE users SET email = ? WHERE id = ?", email, user.getId());
        }, () -> invite(admin, email, List.of()));

        assertThat(invitation.get(20, TimeUnit.SECONDS)).hasStatus(409)
                .bodyJson().extractingPath("$.error").isEqualTo("INVITATION_EMAIL_ALREADY_MEMBER");
    }

    @Test
    void theStatusFilterHasTheMeaningTheListReports() {
        var live = saveInvitation(email(), UserInvitationStatusType.PENDING, inOneDay());
        var past = saveInvitation(email(), UserInvitationStatusType.PENDING, Instant.now().minusSeconds(1));
        var storedExpired = saveInvitation(email(), UserInvitationStatusType.EXPIRED, inOneDay());
        var accepted = saveInvitation(email(), UserInvitationStatusType.ACCEPTED, Instant.now().minusSeconds(1));
        var revoked = saveInvitation(email(), UserInvitationStatusType.REVOKED, Instant.now().minusSeconds(1));

        assertThat(listedIds("status", "PENDING")).containsExactly(live);
        assertThat(listedIds("status", "EXPIRED")).containsExactlyInAnyOrder(past, storedExpired);
        assertThat(listedIds("status", "ACCEPTED")).containsExactly(accepted);
        assertThat(listedIds("status", "REVOKED")).containsExactly(revoked);
        assertThat(listedIds("q", "")).hasSize(5);
        assertThat(list("status", "EXPIRED")).bodyJson().extractingPath("$.content[*].status").asArray()
                .containsExactly("EXPIRED", "EXPIRED");
    }

    @Test
    void theTextFilterMatchesTheEmailLiterallyInAnyLetterCase() {
        var percent = saveInvitation("Al%ice-" + email(), UserInvitationStatusType.PENDING, inOneDay());
        var plain = saveInvitation("alice-" + email(), UserInvitationStatusType.PENDING, inOneDay());

        assertThat(listedIds("q", " AL%I ")).containsExactly(percent);
        assertThat(listedIds("q", "ALICE")).containsExactly(plain);
        assertThat(listedIds("q", "ice-")).containsExactlyInAnyOrder(percent, plain);
    }

    @Test
    void thePublicPreviewDoesNotShowTheGroups() {
        var email = email();
        assertThat(invite(admin, email, List.of(saveGroup(org, "Secret project", false)))).hasStatus(201);

        assertThat(mvc.get().uri("/api/v1/auth/invitations/" + emailedToken(email))).hasStatusOk().bodyJson()
                .extractingPath("$").asMap()
                .containsOnlyKeys("email", "role", "role_name", "organization_name", "expires_at");
    }

    /** Starts the request while the change is made but not committed, and checks that it waits for it. */
    private Future<MvcTestResult> whileUncommitted(Runnable change, Callable<MvcTestResult> request) {
        return new TransactionTemplate(transactionManager).execute(transaction -> {
            change.run();
            var running = executor.submit(request);
            assertWaits(running);
            return running;
        });
    }

    private static void assertWaits(Future<?> request) {
        assertThatThrownBy(() -> request.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);
    }

    private void setStatus(String email, String status) {
        jdbcTemplate.update("UPDATE user_invitations SET status = CAST(? AS user_invitation_status) "
                + "WHERE email = ?", status, email);
    }

    private MvcTestResult invite(UserEntity caller, String email, List<UUID> groupIds) {
        var ids = groupIds.stream().map(id -> id == null ? "null" : "\"" + id + "\"")
                .collect(Collectors.joining(","));
        return mvc.post().uri(INVITATIONS).header(HttpHeaders.AUTHORIZATION, bearer(caller))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"%s\",\"role\":\"ANALYST\",\"group_ids\":[%s]}".formatted(email, ids))
                .exchange();
    }

    private MvcTestResult accept(String token) {
        return mvc.post().uri("/api/v1/auth/invitations/" + token + "/accept")
                .contentType(MediaType.APPLICATION_JSON).content("{\"password\":\"Invitee-Pwd!123\"}").exchange();
    }

    private MvcTestResult list(String parameter, String value) {
        return mvc.get().uri(INVITATIONS).param(parameter, value)
                .header(HttpHeaders.AUTHORIZATION, bearer(admin)).exchange();
    }

    private List<UUID> listedIds(String parameter, String value) {
        var ids = new ArrayList<UUID>();
        assertThat(list(parameter, value)).hasStatusOk().bodyJson().extractingPath("$.content[*].id").asArray()
                .satisfies(values -> List.of(values).forEach(id -> ids.add(UUID.fromString(id.toString()))));
        return ids;
    }

    /** The token in the last invitation emailed to the address. */
    private String emailedToken(String email) {
        var html = ArgumentCaptor.forClass(String.class);
        verify(systemSmtpService, atLeastOnce()).sendSystemEmail(any(),
                eq(email), anyString(), html.capture());
        var link = ACCEPT_LINK.matcher(html.getValue());
        assertThat(link.find()).isTrue();
        return link.group(1);
    }

    private UUID saveInvitation(String email, UserInvitationStatusType status, Instant expiresAt,
                                UUID... groupIds) {
        var invitation = new UserInvitationEntity();
        invitation.setId(UUID.randomUUID());
        invitation.setOrganizationId(org.getId());
        invitation.setEmail(email);
        invitation.setRole(UserRoleType.ANALYST);
        invitation.setTokenHash("hash-" + invitation.getId());
        invitation.setStatus(status);
        invitation.setExpiresAt(expiresAt);
        invitation.setInvitedByUserId(admin.getId());
        invitation.setGroupIds(groupIds);
        return invitationRepository.save(invitation).getId();
    }

    private UUID saveGroup(OrganizationEntity organization, String name, boolean defaultForNewUsers) {
        return userGroupService.createGroup(new CreateUserGroupCommand(organization.getId(), name, null, null,
                defaultForNewUsers)).id();
    }

    private OrganizationEntity saveOrganization() {
        var organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName("Invitations");
        organization.setSlug("invitations-" + organization.getId());
        organizationRepository.save(organization);
        organizationIds.add(organization.getId());
        return organization;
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

    private UserEntity saveUser(OrganizationEntity organization, UserRoleType systemRole, RoleEntity customRole) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setOrganization(organization);
        user.setEmail(email());
        user.setDisplayName("User");
        user.setPasswordHash("x");
        user.setRole(systemRole);
        user.setRoleRef(customRole);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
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

    private static Instant inOneDay() {
        return Instant.now().plus(Duration.ofDays(1));
    }

    private static String email() {
        return "invitee-" + UUID.randomUUID() + "@example.com";
    }
}
