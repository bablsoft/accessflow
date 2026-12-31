package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CreateExternalUserCommand;
import com.bablsoft.accessflow.core.api.CreateUserCommand;
import com.bablsoft.accessflow.core.api.CreateUserGroupCommand;
import com.bablsoft.accessflow.core.api.ExternalUserDirectoryService;
import com.bablsoft.accessflow.core.api.UpdateUserGroupCommand;
import com.bablsoft.accessflow.core.api.UserAdminService;
import com.bablsoft.accessflow.core.api.UserGroupMembershipSourceType;
import com.bablsoft.accessflow.core.api.UserGroupService;
import com.bablsoft.accessflow.core.api.UserProvisioningService;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Default groups (#1490) over the real schema, on each path that creates a user. */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class DefaultGroupsForNewUsersIntegrationTest {

    @Autowired UserAdminService userAdminService;
    @Autowired UserProvisioningService userProvisioningService;
    @Autowired ExternalUserDirectoryService externalUserDirectoryService;
    @Autowired UserGroupService userGroupService;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired JdbcTemplate jdbcTemplate;

    private UUID orgId;
    private UUID defaultGroupId;
    private UUID plainGroupId;

    @BeforeEach
    void setUp() {
        orgId = saveOrganization();
        defaultGroupId = createGroup(orgId, "Everyone", true);
        plainGroupId = createGroup(orgId, "Reviewers", false);
    }

    @AfterEach
    void removeOwnRows() {
        for (var table : List.of("user_groups", "users")) {
            jdbcTemplate.update("delete from " + table + " where organization_id = ?", orgId);
        }
        jdbcTemplate.update("delete from organizations where id = ?", orgId);
    }

    @Test
    void aPersonCreatedByAnAdminJoinsTheDefaultGroupAndTheMembershipIsAudited() {
        var userId = userAdminService.createHumanUser(command()).id();

        assertJoinedOnlyTheDefaultGroup(userId);
        Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(defaultMembershipAudit()).singleElement().satisfies(row -> {
                    assertThat(row.get("resource_id")).isEqualTo(defaultGroupId);
                    assertThat(row.get("actor_id")).isNull();
                    assertThat(row.get("user_id")).isEqualTo(userId.toString());
                    assertThat(row.get("trigger")).isEqualTo("default_group");
                }));
    }

    @Test
    void aFirstSsoSignInJoinsTheDefaultGroupAndALaterOneAddsNothing() {
        var email = email();
        var userId = signIn(email);
        assertJoinedOnlyTheDefaultGroup(userId);

        // The admin removed them, and another group became a default since: neither is applied again.
        userGroupService.removeMember(defaultGroupId, userId, orgId);
        userGroupService.updateGroup(plainGroupId, orgId, new UpdateUserGroupCommand(null, null, null, true));

        assertThat(signIn(email)).isEqualTo(userId);
        assertThat(userGroupService.findGroupIdsForUser(userId)).isEmpty();
    }

    @Test
    void aScimCreateJoinsTheDefaultGroupWhetherOrNotTheUserIsActive() {
        assertJoinedOnlyTheDefaultGroup(createOverScim(true));
        assertJoinedOnlyTheDefaultGroup(createOverScim(false));
    }

    @Test
    void createUserJoinsNoGroup() {
        var userId = userAdminService.createUser(command()).id();

        assertThat(userGroupService.findGroupIdsForUser(userId)).isEmpty();
    }

    @Test
    void aDefaultGroupScimClaimedLaterIsSkippedAndCanStillBeRenamed() {
        userGroupService.updateGroup(defaultGroupId, orgId,
                new UpdateUserGroupCommand(null, null, "ext-" + UUID.randomUUID()));
        var renamed = userGroupService.updateGroup(defaultGroupId, orgId,
                new UpdateUserGroupCommand("Everyone (IdP)", null, null, true));

        assertThat(renamed.defaultForNewUsers()).isTrue();
        assertThat(userGroupService.findGroupIdsForUser(userAdminService.createHumanUser(command()).id()))
                .isEmpty();
    }

    @Test
    void markingAndUnmarkingAGroupChangesNoExistingMembership() {
        var member = userAdminService.createHumanUser(command()).id();

        userGroupService.updateGroup(plainGroupId, orgId, new UpdateUserGroupCommand(null, null, null, true));
        userGroupService.updateGroup(defaultGroupId, orgId, new UpdateUserGroupCommand(null, null, null, false));

        assertJoinedOnlyTheDefaultGroup(member);
    }

    @Test
    void idpAndScimSyncLeaveTheDefaultMembershipInPlace() {
        var userId = createOverScim(true);

        userGroupService.replaceMembersBySource(plainGroupId, orgId, List.of(userId),
                UserGroupMembershipSourceType.SCIM);
        userGroupService.replaceMembersBySource(plainGroupId, orgId, List.of(),
                UserGroupMembershipSourceType.SCIM);
        userGroupService.replaceMembersBySource(defaultGroupId, orgId, List.of(),
                UserGroupMembershipSourceType.SCIM);
        userGroupService.syncIdpMemberships(userId, orgId, List.of());

        assertJoinedOnlyTheDefaultGroup(userId);
    }

    @Test
    void anotherOrganizationsDefaultGroupIsNeverJoined() {
        var ownOrgId = orgId;
        var otherOrgId = saveOrganization();
        try {
            createGroup(otherOrgId, "Everyone", true);

            assertJoinedOnlyTheDefaultGroup(userAdminService.createHumanUser(command()).id());
        } finally {
            orgId = otherOrgId;
            removeOwnRows();
            orgId = ownOrgId;
        }
    }

    private void assertJoinedOnlyTheDefaultGroup(UUID userId) {
        assertThat(userGroupService.findGroupIdsForUser(userId)).containsExactly(defaultGroupId);
        assertThat(userGroupService.listMembers(defaultGroupId, orgId))
                .filteredOn(member -> member.userId().equals(userId))
                .singleElement()
                .satisfies(member -> assertThat(member.source()).isEqualTo(UserGroupMembershipSourceType.MANUAL));
    }

    private List<Map<String, Object>> defaultMembershipAudit() {
        return jdbcTemplate.queryForList("""
                select resource_id, actor_id, metadata ->> 'user_id' as user_id,
                       metadata ->> 'trigger' as trigger
                  from audit_log
                 where organization_id = ? and action = 'USER_GROUP_MEMBER_ADDED'
                """, orgId);
    }

    private UUID signIn(String email) {
        return userProvisioningService.findOrProvision(orgId, email, "SSO user", AuthProviderType.OAUTH2,
                UserRoleType.ANALYST).id();
    }

    private UUID createOverScim(boolean active) {
        return externalUserDirectoryService.createExternal(new CreateExternalUserCommand(orgId, email(),
                "SCIM user", "ext-" + UUID.randomUUID(), UserRoleType.ANALYST, active)).id();
    }

    private CreateUserCommand command() {
        return new CreateUserCommand(orgId, email(), "New user", "hash", UserRoleType.ANALYST, false);
    }

    private UUID createGroup(UUID organizationId, String name, boolean defaultForNewUsers) {
        return userGroupService.createGroup(new CreateUserGroupCommand(organizationId, name, null, null,
                defaultForNewUsers)).id();
    }

    private UUID saveOrganization() {
        var organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName("Default groups");
        organization.setSlug("default-groups-" + organization.getId());
        return organizationRepository.save(organization).getId();
    }

    private static String email() {
        return "default-groups-" + UUID.randomUUID() + "@example.com";
    }
}
