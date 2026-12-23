package com.bablsoft.accessflow.requestgroups;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.requestgroups.api.CreateRequestGroupCommand;
import com.bablsoft.accessflow.requestgroups.api.IllegalRequestGroupStateException;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupItemInput;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupItemView;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupNotFoundException;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupService;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupStatus;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupTargetKind;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupValidationException;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupView;
import com.bablsoft.accessflow.requestgroups.api.SubmitRequestGroupCommand;
import com.bablsoft.accessflow.requestgroups.api.UpdateRequestGroupCommand;
import com.bablsoft.accessflow.requestgroups.internal.persistence.repo.RequestGroupItemRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/**
 * Editing a draft replaces its members under the same {@code sequence_order} values, so the old
 * rows must be gone before the new ones are inserted. Only a real flush against the unique
 * constraint can show that.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class RequestGroupDraftEditIntegrationTest {

    @Autowired RequestGroupService requestGroupService;
    @Autowired RequestGroupItemRepository itemRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired ApiConnectorRepository connectorRepository;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired JdbcTemplate jdbcTemplate;

    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private UUID organizationId;
    private UUID submitterId;
    private UUID connectorId;

    @BeforeEach
    void setUp() {
        var organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName("Primary");
        organization.setSlug("primary-" + UUID.randomUUID());
        organizationRepository.save(organization);
        organizationId = organization.getId();

        var submitter = new UserEntity();
        submitter.setId(UUID.randomUUID());
        submitter.setEmail("submitter-" + UUID.randomUUID() + "@example.com");
        submitter.setDisplayName("Submitter");
        submitter.setPasswordHash("hash");
        submitter.setRole(UserRoleType.ADMIN);
        submitter.setAuthProvider(AuthProviderType.LOCAL);
        submitter.setActive(true);
        submitter.setOrganization(organization);
        submitterId = userRepository.save(submitter).getId();

        var connector = new ApiConnectorEntity();
        connector.setId(UUID.randomUUID());
        connector.setOrganizationId(organizationId);
        connector.setName("connector-" + UUID.randomUUID());
        connector.setProtocol(ApiProtocol.REST);
        connector.setBaseUrl("https://api.test");
        connectorId = connectorRepository.save(connector).getId();
    }

    @AfterEach
    void stopExecutor() {
        executor.shutdownNow();
    }

    @Test
    void renamesADraftAndKeepsItsMembers() {
        var groupId = draft("/a", "/b");

        var updated = edit(groupId, "renamed", "/a", "/b");

        assertThat(updated.name()).isEqualTo("renamed");
        assertMembers(updated, "/a", "/b");
        assertThat(view(groupId).name()).isEqualTo("renamed");
        assertMembers(view(groupId), "/a", "/b");
    }

    @Test
    void reordersMembers() {
        var groupId = draft("/a", "/b", "/c");

        edit(groupId, "reordered", "/c", "/a", "/b");

        assertMembers(view(groupId), "/c", "/a", "/b");
    }

    @Test
    void removesAMember() {
        var groupId = draft("/a", "/b", "/c");

        edit(groupId, "shorter", "/a", "/c");

        assertMembers(view(groupId), "/a", "/c");
    }

    @Test
    void addsAMember() {
        var groupId = draft("/a", "/b");

        edit(groupId, "longer", "/a", "/new", "/b");

        assertMembers(view(groupId), "/a", "/new", "/b");
    }

    @Test
    void editingOneDraftLeavesAnotherAlone() {
        var groupId = draft("/a", "/b");
        var other = draft("/x", "/y");

        edit(groupId, "edited", "/b");

        assertMembers(view(other), "/x", "/y");
    }

    /** The old members are deleted before the new ones are validated, so a refusal must undo it. */
    @Test
    void aRefusedEditKeepsTheOldNameAndMembers() {
        var groupId = draft("/a", "/b");
        var originalName = view(groupId).name();

        assertThatThrownBy(() -> edit(groupId, "refused", "/new", ""))
                .isInstanceOf(RequestGroupValidationException.class);

        assertThat(view(groupId).name()).isEqualTo(originalName);
        assertMembers(view(groupId), "/a", "/b");
    }

    @Test
    void deletesADraftWithItsMembers() {
        var groupId = draft("/a", "/b");

        requestGroupService.deleteDraft(groupId, organizationId, submitterId);

        assertThatThrownBy(() -> view(groupId)).isInstanceOf(RequestGroupNotFoundException.class);
        assertThat(itemRepository.findByGroupIdOrderBySequenceOrderAsc(groupId)).isEmpty();
    }

    /** An edit that waited for a submit must see the group is no longer a draft. */
    @Test
    void anEditRacingASubmitIsRefused() throws Exception {
        var groupId = draft("/a", "/b");
        var name = view(groupId).name();

        var edit = raceAgainst(() -> submit(groupId), () -> edit(groupId, name, "/swapped"));

        assertThatThrownBy(() -> edit.get(30, TimeUnit.SECONDS))
                .hasCauseInstanceOf(IllegalRequestGroupStateException.class);
        assertMembers(view(groupId), "/a", "/b");
    }

    /** A submit that waited for an edit must check the members the edit left behind. */
    @Test
    void aSubmitRacingAnEditSeesTheNewMembers() throws Exception {
        var groupId = draft("/a", "/b");
        var name = view(groupId).name();

        var submit = raceAgainst(() -> edit(groupId, name, "/c"), () -> submit(groupId));

        submit.get(30, TimeUnit.SECONDS);
        assertThat(view(groupId).status()).isNotEqualTo(RequestGroupStatus.DRAFT);
        assertMembers(view(groupId), "/c");
    }

    @Test
    void overlappingEditsAreAppliedOneAfterTheOther() throws Exception {
        var groupId = draft("/a", "/b");
        var name = view(groupId).name();

        var second = raceAgainst(() -> edit(groupId, name, "/c", "/d"),
                () -> edit(groupId, name, "/e", "/f"));

        second.get(30, TimeUnit.SECONDS);
        assertMembers(view(groupId), "/e", "/f");
    }

    /**
     * Runs {@code first}, and commits it only once {@code second} is waiting for the group row.
     */
    private Future<?> raceAgainst(Runnable first, Runnable second) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            first.run();
            var pending = executor.submit(second);
            await().atMost(Duration.ofSeconds(20)).until(this::aSessionWaitsForTheGroupRow);
            return pending;
        });
    }

    private boolean aSessionWaitsForTheGroupRow() {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM pg_stat_activity
                               WHERE datname = current_database() AND wait_event_type = 'Lock'
                                 AND query LIKE '%from request_groups %' AND query LIKE '%for %')
                """, Boolean.class));
    }

    private void submit(UUID groupId) {
        requestGroupService.submit(new SubmitRequestGroupCommand(groupId, organizationId,
                submitterId, true, false, null, null, null));
    }

    private static void assertMembers(RequestGroupView view, String... paths) {
        assertThat(view.items()).extracting(RequestGroupItemView::requestPath).containsExactly(paths);
        for (int i = 0; i < paths.length; i++) {
            assertThat(view.items().get(i).sequenceOrder()).isEqualTo(i);
        }
    }

    private UUID draft(String... paths) {
        return requestGroupService.createDraft(new CreateRequestGroupCommand(organizationId,
                submitterId, true, "bundle-" + UUID.randomUUID(), null, false, members(paths))).id();
    }

    private RequestGroupView edit(UUID groupId, String name, String... paths) {
        return requestGroupService.updateDraft(new UpdateRequestGroupCommand(groupId, organizationId,
                submitterId, true, name, null, false, members(paths)));
    }

    private RequestGroupView view(UUID groupId) {
        return requestGroupService.get(groupId, organizationId, submitterId, true);
    }

    private List<RequestGroupItemInput> members(String... paths) {
        var members = new ArrayList<RequestGroupItemInput>();
        for (var path : paths) {
            members.add(new RequestGroupItemInput(RequestGroupTargetKind.API_CALL, members.size(),
                    null, null, false, connectorId, null, "GET", path, null, null, null, null, null,
                    null, null));
        }
        return members;
    }
}
