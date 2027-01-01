package com.bablsoft.accessflow.security.internal.web;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CreateUserGroupCommand;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.SystemSmtpDeliveryException;
import com.bablsoft.accessflow.core.api.SystemSmtpSendingConfig;
import com.bablsoft.accessflow.core.api.SystemSmtpService;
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
import com.bablsoft.accessflow.security.api.BulkInviteCommand;
import com.bablsoft.accessflow.security.api.BulkInviteRow;
import com.bablsoft.accessflow.security.api.BulkInviteRowResult;
import com.bablsoft.accessflow.security.api.BulkInviteRowStatus;
import com.bablsoft.accessflow.security.api.BulkUserInvitationService;
import com.bablsoft.accessflow.security.api.UserInvitationStatusType;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import com.bablsoft.accessflow.security.internal.persistence.entity.UserInvitationEntity;
import com.bablsoft.accessflow.security.internal.persistence.repo.UserInvitationRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/** Bulk invitations (#1492) over HTTP and the real schema; only the mail server is a mock. */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class BulkUserInvitationIntegrationTest {

    private static final String INVITATIONS = "/api/v1/admin/users/invitations";

    @Autowired WebApplicationContext context;
    @Autowired JwtService jwtService;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired RoleRepository roleRepository;
    @Autowired RolePermissionRepository rolePermissionRepository;
    @Autowired UserInvitationRepository invitationRepository;
    @Autowired UserGroupService userGroupService;
    @Autowired BulkUserInvitationService bulkInvitationService;
    // The only TransactionTemplate bean belongs to the audit data source.
    @Autowired PlatformTransactionManager transactionManager;
    @MockitoBean SystemSmtpService systemSmtpService;

    private final List<UUID> organizationIds = new ArrayList<>();
    private MockMvcTester mvc;
    private OrganizationEntity org;
    private UserEntity admin;
    private UUID roleId;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        org = saveOrganization();
        admin = saveUser(org, UserRoleType.ADMIN, null);
        roleId = saveRole(Permission.QUERY_SUBMIT_SELECT).getId();
        when(systemSmtpService.resolveSendingConfig(any())).thenAnswer(call -> Optional.of(
                new SystemSmtpSendingConfig(call.getArgument(0), "h", 587, "u", "p", true, "f@x.com", "F")));
    }

    /** Only this test's organizations: the database is shared. */
    @AfterEach
    void cleanup() {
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
    void aFullBatchInvitesEveryoneElseAndCanBeSentAgain() {
        var pending = email();
        var pendingId = saveInvitation(org, admin, pending, UserInvitationStatusType.PENDING);
        var emails = new ArrayList<>(List.of("not-an-email", admin.getEmail().toUpperCase(), pending));
        IntStream.range(0, 97).forEach(i -> emails.add(email()));

        var first = bulkInvite(admin, emails);

        assertThat(first).hasStatusOk();
        assertThat(texts(first, "$.results[*].email")).containsExactlyElementsOf(emails);
        var statuses = texts(first, "$.results[*].status");
        assertThat(statuses.subList(0, 3)).containsExactly("INVALID", "ALREADY_MEMBER", "ALREADY_INVITED");
        assertThat(statuses.subList(3, 100)).containsOnly("INVITED");
        assertThat(first).bodyJson().extractingPath("$.results[2].invitation_id").isEqualTo(pendingId.toString());
        assertThat(first).bodyJson().extractingPath("$.results[0]").asMap()
                .containsOnlyKeys("email", "status", "error_code", "error");
        assertThat(invitationCount(org)).isEqualTo(98);
        verify(systemSmtpService, times(97)).sendSystemEmail(any(), anyString(), anyString(), anyString());
        assertThat(auditedEmails()).hasSize(97).doesNotContainNull();

        clearInvocations(systemSmtpService);
        var again = bulkInvite(admin, emails.subList(3, 100));

        assertThat(texts(again, "$.results[*].status")).hasSize(97).containsOnly("ALREADY_INVITED");
        assertThat(texts(again, "$.results[*].invitation_id"))
                .containsExactlyElementsOf(texts(first, "$.results[3:100].invitation_id"));
        verify(systemSmtpService, never()).sendSystemEmail(any(), any(), any(), any());
        assertThat(invitationCount(org)).isEqualTo(98);
    }

    @Test
    void aRowWhoseEmailFailsLeavesNothingBehindAndItsNeighboursStay() {
        var emails = List.of(email(), email(), email());
        doThrow(new SystemSmtpDeliveryException("refused", null)).when(systemSmtpService)
                .sendSystemEmail(any(), eq(emails.get(1)), anyString(), anyString());

        var result = bulkInvite(admin, emails);

        assertThat(texts(result, "$.results[*].status")).containsExactly("INVITED", "FAILED", "INVITED");
        assertThat(result).bodyJson().extractingPath("$.results[1].error_code").isEqualTo("EMAIL_DELIVERY_FAILED");
        assertThat(jdbcTemplate.queryForList("select email from user_invitations where organization_id = ?",
                String.class, org.getId())).containsExactlyInAnyOrder(emails.get(0), emails.get(2));
    }

    @Test
    void aRowCommitsOnItsOwnEvenInsideATransactionOfTheCaller() {
        var refused = email();
        var delivered = email();
        doThrow(new SystemSmtpDeliveryException("refused", null)).when(systemSmtpService)
                .sendSystemEmail(any(), eq(refused), anyString(), anyString());
        var command = new BulkInviteCommand(roleId, null, List.of(new BulkInviteRow(refused, null, null, null),
                new BulkInviteRow(delivered, null, null, null)), false);

        var results = new TransactionTemplate(transactionManager).execute(transaction ->
                bulkInvitationService.invite(command, org.getId(), admin.getId(), Locale.ENGLISH,
                        invitation -> { }));

        assertThat(results).extracting(BulkInviteRowResult::status)
                .containsExactly(BulkInviteRowStatus.FAILED, BulkInviteRowStatus.INVITED);
        assertThat(invitationCount(org)).isEqualTo(1);
    }

    /** PostgreSQL takes no NUL in text. Only the row that has one may fail, also as the last of many. */
    @Test
    void aRowTheDatabaseRefusesFailsAloneAndTheOthersAreAudited() {
        var emails = List.of(email(), email(), email());
        var body = """
                {"role_id":"%s","invitations":[
                  {"email":"%s"},{"email":"%s","display_name":"B\\u0000ob"},{"email":"%s"}]}
                """.formatted(roleId, emails.get(0), emails.get(1), emails.get(2));

        var result = post(admin, "/bulk", body);

        assertThat(texts(result, "$.results[*].status")).containsExactly("INVITED", "FAILED", "INVITED");
        assertThat(result).bodyJson().extractingPath("$.results[1].error_code").isEqualTo("INVITATION_NOT_SAVED");
        verify(systemSmtpService, never()).sendSystemEmail(any(), eq(emails.get(1)), anyString(), anyString());
        assertThat(auditedEmails()).containsExactlyInAnyOrder(emails.get(0), emails.get(2));
    }

    @Test
    void anInvitationIsAuditedEvenWhenALaterRowEndsTheCall() {
        var emails = List.of(email(), email());
        doThrow(new IllegalStateException("bug")).when(systemSmtpService)
                .sendSystemEmail(any(), eq(emails.get(1)), anyString(), anyString());

        assertThat(bulkInvite(admin, emails)).hasStatus(500);

        assertThat(invitationCount(org)).isEqualTo(1);
        assertThat(auditedEmails()).containsExactly(emails.get(0));
    }

    private List<String> auditedEmails() {
        return jdbcTemplate.queryForList("""
                select metadata ->> 'email' from audit_log where organization_id = ? and action = 'USER_INVITED'
                and metadata ->> 'bulk' = 'true'
                """, String.class, org.getId());
    }

    /** The old link must keep working when the new one was never delivered. */
    @Test
    void aResendThatFailsKeepsTheInvitationAsItWas() {
        var email = email();
        var id = saveInvitation(org, admin, email, UserInvitationStatusType.PENDING);
        doThrow(new SystemSmtpDeliveryException("refused", null)).when(systemSmtpService)
                .sendSystemEmail(any(), eq(email), anyString(), anyString());

        assertThat(texts(bulkAction(admin, "RESEND", List.of(id)), "$.results[*].status"))
                .containsExactly("FAILED");
        assertThat(invitationRepository.findById(id).orElseThrow().getTokenHash()).isEqualTo("hash-" + id);
    }

    @Test
    void anUnknownOrForeignRoleOrGroupIsInvalidOnItsRow() {
        var stranger = saveOrganization();
        var foreignGroup = userGroupService.createGroup(
                new CreateUserGroupCommand(stranger.getId(), "Theirs", null, null, false)).id();
        var body = """
                {"role_id":"%s","invitations":[
                  {"email":"%s","role_id":"%s"},
                  {"email":"%s","group_ids":["%s"]},
                  {"email":"%s"}]}
                """.formatted(roleId, email(), UUID.randomUUID(), email(), foreignGroup, email());

        var result = post(admin, "/bulk", body);

        assertThat(texts(result, "$.results[*].status")).containsExactly("INVALID", "INVALID", "INVITED");
        assertThat(texts(result, "$.results[*].error_code"))
                .containsExactly("ROLE_NOT_FOUND", "USER_GROUP_NOT_FOUND");
    }

    @Test
    void anEmailOfAnotherOrganizationIsInvitedLikeAnyOther() {
        var stranger = saveUser(saveOrganization(), UserRoleType.ANALYST, null);

        assertThat(bulkInvite(admin, List.of(stranger.getEmail()))).hasStatusOk().bodyJson()
                .extractingPath("$.results[0]").asMap().containsOnlyKeys("email", "status", "invitation_id")
                .containsEntry("status", "INVITED");
    }

    @Test
    void onlyAGroupManagerInvitesIntoGroups() {
        var groupId = userGroupService.createGroup(
                new CreateUserGroupCommand(org.getId(), "Billing", null, null, false)).id();
        var peopleManager = saveUser(org, null, saveRole(Permission.USER_MANAGE));
        var inBatch = "{\"role_id\":\"%s\",\"group_ids\":[\"%s\"],\"invitations\":[{\"email\":\"%s\"}]}"
                .formatted(roleId, groupId, email());
        var inRow = "{\"role_id\":\"%s\",\"invitations\":[{\"email\":\"%s\"},{\"email\":\"%s\",\"group_ids\":[\"%s\"]}]}"
                .formatted(roleId, email(), email(), groupId);

        for (var body : List.of(inBatch, inRow)) {
            assertThat(post(peopleManager, "/bulk", body)).hasStatus(403)
                    .bodyJson().extractingPath("$.error").isEqualTo("INVITATION_GROUPS_FORBIDDEN");
        }
        assertThat(invitationCount(org)).isZero();
        verify(systemSmtpService, never()).sendSystemEmail(any(), any(), any(), any());
        assertThat(texts(bulkInvite(peopleManager, List.of(email())), "$.results[*].status"))
                .containsExactly("INVITED");
        assertThat(post(admin, "/bulk", inBatch)).hasStatusOk();
        assertThat(jdbcTemplate.queryForObject("select count(*) from user_invitations where organization_id = ? "
                + "and group_ids = ARRAY[?]::uuid[]", Integer.class, org.getId(), groupId)).isEqualTo(1);
    }

    @Test
    void bothEndpointsNeedThePermissionToManageUsers() {
        var analyst = saveUser(org, UserRoleType.ANALYST, null);

        assertThat(bulkInvite(analyst, List.of(email()))).hasStatus(403);
        assertThat(bulkAction(analyst, "REVOKE", List.of(UUID.randomUUID()))).hasStatus(403);
    }

    @Test
    void withoutSmtpNothingIsSentButARevocationWorks() {
        when(systemSmtpService.resolveSendingConfig(any())).thenReturn(Optional.empty());
        var id = saveInvitation(org, admin, email(), UserInvitationStatusType.PENDING);

        for (var result : List.of(bulkInvite(admin, List.of(email())), bulkAction(admin, "RESEND", List.of(id)))) {
            assertThat(result).hasStatus(422).bodyJson().extractingPath("$.error")
                    .isEqualTo("SYSTEM_SMTP_NOT_CONFIGURED_FOR_INVITE");
        }
        assertThat(texts(bulkAction(admin, "REVOKE", List.of(id)), "$.results[*].status"))
                .containsExactly("SUCCESS");
    }

    @Test
    void theRequestsAreValidated() {
        var tooManyEmails = IntStream.range(0, 101).mapToObj(i -> email()).toList();
        var tooManyIds = IntStream.range(0, 101).mapToObj(i -> UUID.randomUUID()).toList();
        var tooManyGroups = IntStream.range(0, 21).mapToObj(i -> UUID.randomUUID()).toList();
        for (var result : List.of(
                bulkInvite(admin, List.of()),
                bulkInvite(admin, tooManyEmails),
                post(admin, "/bulk", "{\"invitations\":[{\"email\":\"%s\"}]}".formatted(email())),
                post(admin, "/bulk", "{\"role_id\":\"%s\",\"invitations\":[null]}".formatted(roleId)),
                post(admin, "/bulk", "{\"role_id\":\"%s\",\"invitations\":[{\"email\":\"%s\",\"display_name\":\"%s\"}]}"
                        .formatted(roleId, email(), "n".repeat(256))),
                post(admin, "/bulk", "{\"role_id\":\"%s\",\"invitations\":[{\"email\":\"%s\",\"group_ids\":%s}]}"
                        .formatted(roleId, email(), json(tooManyGroups))),
                post(admin, "/bulk", "{\"role_id\":\"%s\",\"group_ids\":%s,\"invitations\":[{\"email\":\"%s\"}]}"
                        .formatted(roleId, json(tooManyGroups), email())),
                bulkAction(admin, "RESEND", List.of()),
                bulkAction(admin, "RESEND", tooManyIds),
                bulkAction(admin, "RESEND", Collections.singletonList(null)),
                bulkAction(admin, "DELETE", List.of(UUID.randomUUID())),
                post(admin, "/bulk-action", "{\"invitation_ids\":[\"%s\"]}".formatted(UUID.randomUUID())))) {
            assertThat(result).hasStatus(400).bodyJson().extractingPath("$.error").isEqualTo("VALIDATION_ERROR");
        }
        assertThat(invitationCount(org)).isZero();
    }

    @Test
    void aBulkActionAnswersPerInvitationAndLeavesAForeignOneAlone() {
        var stranger = saveOrganization();
        var foreign = saveInvitation(stranger, saveUser(stranger, UserRoleType.ADMIN, null), email(),
                UserInvitationStatusType.PENDING);
        var live = saveInvitation(org, admin, email(), UserInvitationStatusType.PENDING);
        var accepted = saveInvitation(org, admin, email(), UserInvitationStatusType.ACCEPTED);
        var revoked = saveInvitation(org, admin, email(), UserInvitationStatusType.REVOKED);
        var ids = List.of(foreign, live, accepted, revoked, live, UUID.randomUUID());

        var resent = bulkAction(admin, "RESEND", ids);

        assertThat(texts(resent, "$.results[*].status"))
                .containsExactly("NOT_FOUND", "SUCCESS", "INVALID_STATE", "INVALID_STATE", "NOT_FOUND");
        assertThat(texts(resent, "$.results[*].error_code")).containsExactly("INVITATION_NOT_FOUND",
                "INVITATION_ALREADY_ACCEPTED", "INVITATION_REVOKED", "INVITATION_NOT_FOUND");
        verify(systemSmtpService).sendSystemEmail(any(), anyString(), anyString(), anyString());

        var withdrawn = bulkAction(admin, "REVOKE", ids);

        assertThat(texts(withdrawn, "$.results[*].status"))
                .containsExactly("NOT_FOUND", "SUCCESS", "INVALID_STATE", "SUCCESS", "NOT_FOUND");
        assertThat(invitationRepository.findById(live).orElseThrow().getStatus())
                .isEqualTo(UserInvitationStatusType.REVOKED);
        assertThat(invitationRepository.findById(foreign).orElseThrow()).satisfies(invitation -> {
            assertThat(invitation.getStatus()).isEqualTo(UserInvitationStatusType.PENDING);
            assertThat(invitation.getTokenHash()).isEqualTo("hash-" + foreign);
        });
        assertThat(jdbcTemplate.queryForList("""
                select action::text from audit_log where organization_id = ? and metadata ->> 'bulk' = 'true'
                """, String.class, org.getId())).containsExactlyInAnyOrder("USER_INVITATION_RESENT",
                "USER_INVITATION_REVOKED", "USER_INVITATION_REVOKED");
    }

    /** Neither finds a row to lock, so the unique index decides, before the second email goes out. */
    @Test
    void ofTwoFirstInvitationsAtOnceOneWinsAndOneEmailIsSent() throws Exception {
        var email = email();
        var sending = new CountDownLatch(1);
        var sent = new CountDownLatch(1);
        doAnswer(call -> {
            sending.countDown();
            sent.await(20, TimeUnit.SECONDS);
            return null;
        }).when(systemSmtpService).sendSystemEmail(any(), eq(email), anyString(), anyString());

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var winner = executor.submit(() -> bulkInvite(admin, List.of(email)));
            try {
                assertThat(sending.await(20, TimeUnit.SECONDS)).isTrue();
                var neighbour = email();
                var loser = executor.submit(() -> bulkInvite(admin, List.of(email.toUpperCase(), neighbour)));
                assertThatThrownBy(() -> loser.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);
                sent.countDown();

                assertThat(texts(winner.get(20, TimeUnit.SECONDS), "$.results[*].status"))
                        .containsExactly("INVITED");
                var lost = loser.get(20, TimeUnit.SECONDS);
                assertThat(texts(lost, "$.results[*].status")).containsExactly("ALREADY_INVITED", "INVITED");
                assertThat(lost).bodyJson().extractingPath("$.results[0]").asMap()
                        .doesNotContainKey("invitation_id");
            } finally {
                sent.countDown();
            }
        }
        assertThat(invitationCount(org)).isEqualTo(2);
        verify(systemSmtpService, never()).sendSystemEmail(any(), eq(email.toUpperCase()), any(), any());
    }

    private MvcTestResult bulkInvite(UserEntity caller, List<String> emails) {
        var rows = emails.stream().map("{\"email\":\"%s\"}"::formatted).collect(Collectors.joining(","));
        return post(caller, "/bulk", "{\"role_id\":\"%s\",\"invitations\":[%s]}".formatted(roleId, rows));
    }

    private MvcTestResult bulkAction(UserEntity caller, String action, List<UUID> ids) {
        return post(caller, "/bulk-action", "{\"invitation_ids\":%s,\"action\":\"%s\"}".formatted(json(ids), action));
    }

    private MvcTestResult post(UserEntity caller, String path, String body) {
        return mvc.post().uri(INVITATIONS + path).header(HttpHeaders.AUTHORIZATION, bearer(caller))
                .contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private static String json(List<UUID> ids) {
        return ids.stream().map(id -> id == null ? "null" : "\"" + id + "\"")
                .collect(Collectors.joining(",", "[", "]"));
    }

    private static List<String> texts(MvcTestResult result, String path) {
        var texts = new ArrayList<String>();
        assertThat(result).hasStatusOk().bodyJson().extractingPath(path).asArray()
                .satisfies(values -> List.of(values).forEach(value -> texts.add(value.toString())));
        return texts;
    }

    private int invitationCount(OrganizationEntity organization) {
        return jdbcTemplate.queryForObject("select count(*) from user_invitations where organization_id = ?",
                Integer.class, organization.getId());
    }

    private UUID saveInvitation(OrganizationEntity organization, UserEntity inviter, String email,
                                UserInvitationStatusType status) {
        var invitation = new UserInvitationEntity();
        invitation.setId(UUID.randomUUID());
        invitation.setOrganizationId(organization.getId());
        invitation.setEmail(email);
        invitation.setRole(UserRoleType.ANALYST);
        invitation.setTokenHash("hash-" + invitation.getId());
        invitation.setStatus(status);
        invitation.setExpiresAt(Instant.now().plus(Duration.ofDays(1)));
        invitation.setInvitedByUserId(inviter.getId());
        return invitationRepository.save(invitation).getId();
    }

    private OrganizationEntity saveOrganization() {
        var organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName("Bulk invitations");
        organization.setSlug("bulk-invitations-" + organization.getId());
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

    private static String email() {
        return "bulk-" + UUID.randomUUID() + "@example.com";
    }
}
