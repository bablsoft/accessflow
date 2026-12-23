package com.bablsoft.accessflow.requestgroups;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.apigov.api.ApiConnectorAdminService;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.SystemRolePermissions;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.ReviewPlanApproverEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.ReviewPlanEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ReviewPlanApproverRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ReviewPlanRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.requestgroups.api.CreateRequestGroupCommand;
import com.bablsoft.accessflow.requestgroups.api.GroupReviewService;
import com.bablsoft.accessflow.requestgroups.api.GroupReviewService.PendingGroupReview;
import com.bablsoft.accessflow.requestgroups.api.GroupReviewService.ReviewerContext;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupItemInput;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupItemView;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupListFilter;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupPermissionException;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupService;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupStatus;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupTargetKind;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupView;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.Locale;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * API connectors are hard-deleted while request groups keep the bare id, so every read has to
 * survive a member whose connector is gone. Needs the real services and transactions: a
 * {@code @Transactional} lookup that throws marks the caller's transaction rollback-only even when
 * the exception is caught, which mocks cannot show.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class RequestGroupDeletedConnectorIntegrationTest {

    @Autowired RequestGroupService requestGroupService;
    @Autowired GroupReviewService groupReviewService;
    @Autowired ApiConnectorAdminService connectorAdminService;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired ReviewPlanRepository reviewPlanRepository;
    @Autowired ReviewPlanApproverRepository reviewPlanApproverRepository;
    @Autowired ApiConnectorRepository connectorRepository;
    @Autowired JdbcTemplate jdbcTemplate;

    private OrganizationEntity organization;
    private UserEntity submitter;
    private ReviewerContext reviewer;
    private ApiConnectorEntity kept;
    private ApiConnectorEntity deleted;

    @BeforeEach
    void setUp() {
        organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName("Primary");
        organization.setSlug("primary-" + UUID.randomUUID());
        organizationRepository.save(organization);

        submitter = user(UserRoleType.ADMIN);
        reviewer = new ReviewerContext(user(UserRoleType.REVIEWER).getId(), organization.getId(),
                "REVIEWER", SystemRolePermissions.of(UserRoleType.REVIEWER));
        var plan = reviewerPlan();
        kept = connector("kept", plan);
        deleted = connector("deleted", plan);
    }

    @Test
    void aGroupIsStillReadableByGet() {
        var groupId = draft(kept, deleted);
        deleteConnector();

        assertMembersReadable(view(groupId));
    }

    @Test
    void aGroupIsStillReadableByGetDetail() {
        var groupId = draft(kept, deleted);
        deleteConnector();

        assertMembersReadable(requestGroupService.getDetail(groupId, submitterContext(), true));
    }

    @Test
    void aGroupDoesNotBreakItsListPage() {
        var affected = draft(kept, deleted);
        var unaffected = draft(kept);
        deleteConnector();

        var page = requestGroupService.list(
                new RequestGroupListFilter(organization.getId(), null, null), PageRequest.of(0, 20));

        assertThat(page.content()).extracting(RequestGroupView::id)
                .containsExactlyInAnyOrder(affected, unaffected);
        assertMembersReadable(page.content().stream()
                .filter(group -> group.id().equals(affected)).findFirst().orElseThrow());
    }

    /** The other members' approvers keep the group in their queue, can open it and can decide it. */
    @Test
    void theRemainingApproversCanStillReviewTheGroup() {
        var affected = pendingReview(kept, deleted);
        var unaffected = pendingReview(kept);
        deleteConnector();

        assertThat(groupReviewService.listPending(reviewer, null, PageRequest.of(0, 20)).content())
                .extracting(PendingGroupReview::requestGroupId)
                .containsExactlyInAnyOrder(affected, unaffected);
        var detail = requestGroupService.getDetail(affected, reviewer, false);
        assertMembersReadable(detail);
        assertThat(detail.reviewProgress().stages().getFirst().pendingApprovers()).singleElement()
                .satisfies(approver -> assertThat(approver.role()).isEqualTo("REVIEWER"));

        groupReviewService.approve(affected, reviewer, "ok");

        assertThat(view(affected).status()).isEqualTo(RequestGroupStatus.APPROVED);
    }

    /** With its only connector gone a group names no approver, so only an override may decide it. */
    @Test
    void aGroupLeftWithoutApproversIsHiddenFromReviewersButNotFromAnOverrideHolder() {
        var orphaned = pendingReview(deleted);
        var unaffected = pendingReview(kept);
        deleteConnector();

        assertThat(groupReviewService.listPending(reviewer, null, PageRequest.of(0, 20)).content())
                .extracting(PendingGroupReview::requestGroupId).containsExactly(unaffected);
        assertThatThrownBy(() -> groupReviewService.approve(orphaned, reviewer, "ok"))
                .isInstanceOf(RequestGroupPermissionException.class);

        var admin = new ReviewerContext(user(UserRoleType.ADMIN).getId(), organization.getId(),
                "ADMIN", SystemRolePermissions.of(UserRoleType.ADMIN));
        groupReviewService.reject(orphaned, admin, "connector gone");

        assertThat(view(orphaned).status()).isEqualTo(RequestGroupStatus.REJECTED);
    }

    private void assertMembersReadable(RequestGroupView view) {
        assertThat(view.items()).extracting(RequestGroupItemView::apiConnectorId)
                .containsExactly(kept.getId(), deleted.getId());
        assertThat(view.items()).extracting(RequestGroupItemView::apiConnectorName)
                .containsExactly(kept.getName(), null);
    }

    private void deleteConnector() {
        connectorAdminService.delete(deleted.getId(), organization.getId());
    }

    private RequestGroupView view(UUID groupId) {
        return requestGroupService.get(groupId, organization.getId(), submitter.getId(), true);
    }

    private ReviewerContext submitterContext() {
        return new ReviewerContext(submitter.getId(), organization.getId(), "ADMIN",
                SystemRolePermissions.of(UserRoleType.ADMIN));
    }

    private UUID draft(ApiConnectorEntity... connectors) {
        var members = new ArrayList<RequestGroupItemInput>();
        for (var connector : connectors) {
            members.add(member(members.size(), connector));
        }
        return requestGroupService.createDraft(new CreateRequestGroupCommand(organization.getId(),
                submitter.getId(), true, "bundle-" + UUID.randomUUID(), null, false, members)).id();
    }

    /** Skips the asynchronous AI step, which these tests are not about. */
    private UUID pendingReview(ApiConnectorEntity... connectors) {
        var groupId = draft(connectors);
        jdbcTemplate.update("UPDATE request_groups SET status = 'PENDING_REVIEW', "
                + "required_approvals = 1 WHERE id = ?", groupId);
        return groupId;
    }

    private static RequestGroupItemInput member(int order, ApiConnectorEntity connector) {
        return new RequestGroupItemInput(RequestGroupTargetKind.API_CALL, order, null, null, false,
                connector.getId(), null, "GET", "/v1/things", null, null, null, null, null, null, null);
    }

    private UserEntity user(UserRoleType role) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail(role.name().toLowerCase(Locale.ROOT) + "-" + UUID.randomUUID()
                + "@example.com");
        user.setDisplayName(role.name());
        user.setPasswordHash("hash");
        user.setRole(role);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(organization);
        return userRepository.save(user);
    }

    private ReviewPlanEntity reviewerPlan() {
        var plan = new ReviewPlanEntity();
        plan.setId(UUID.randomUUID());
        plan.setOrganization(organization);
        plan.setName("plan-" + UUID.randomUUID());
        plan.setRequiresAiReview(true);
        plan.setRequiresHumanApproval(true);
        plan.setMinApprovalsRequired(1);
        plan.setApprovalTimeoutHours(24);
        plan.setAutoApproveReads(false);
        reviewPlanRepository.save(plan);

        var rule = new ReviewPlanApproverEntity();
        rule.setId(UUID.randomUUID());
        rule.setReviewPlan(plan);
        rule.setRole("REVIEWER");
        rule.setStage(1);
        reviewPlanApproverRepository.save(rule);
        return plan;
    }

    private ApiConnectorEntity connector(String name, ReviewPlanEntity plan) {
        var connector = new ApiConnectorEntity();
        connector.setId(UUID.randomUUID());
        connector.setOrganizationId(organization.getId());
        connector.setName(name + "-" + UUID.randomUUID());
        connector.setProtocol(ApiProtocol.REST);
        connector.setBaseUrl("https://api.test");
        connector.setReviewPlanId(plan.getId());
        return connectorRepository.save(connector);
    }
}
