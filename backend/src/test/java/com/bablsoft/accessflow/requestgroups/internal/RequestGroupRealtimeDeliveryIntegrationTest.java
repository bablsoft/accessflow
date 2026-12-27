package com.bablsoft.accessflow.requestgroups.internal;

import com.bablsoft.accessflow.RealtimeTestSocket;
import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.proxy.api.DatasourceConnectionPoolManager;
import com.bablsoft.accessflow.realtime.internal.ws.SessionRegistry;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupItemStatus;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupService;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupStatus;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupTargetKind;
import com.bablsoft.accessflow.requestgroups.internal.persistence.entity.RequestGroupEntity;
import com.bablsoft.accessflow.requestgroups.internal.persistence.entity.RequestGroupItemEntity;
import com.bablsoft.accessflow.requestgroups.internal.persistence.repo.RequestGroupItemRepository;
import com.bablsoft.accessflow.requestgroups.internal.persistence.repo.RequestGroupRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * A group's run and its review timeout must reach the submitter's open page. Both are driven the way
 * production drives them — {@code GroupExecutionService.execute} and
 * {@code RequestGroupStateService.markTimedOut} hold no transaction — because that is the condition
 * under which an after-commit-only listener never runs.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ImportTestcontainers(TestcontainersConfig.class)
class RequestGroupRealtimeDeliveryIntegrationTest {

    private static final Duration DELIVERY_TIMEOUT = Duration.ofSeconds(10);

    @LocalServerPort int port;

    @Autowired RequestGroupService requestGroupService;
    @Autowired GroupExecutionService groupExecutionService;
    @Autowired RequestGroupStateService stateService;
    @Autowired RequestGroupRepository groupRepository;
    @Autowired RequestGroupItemRepository itemRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired DatasourceConnectionPoolManager poolManager;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired JwtService jwtService;
    @Autowired SessionRegistry sessionRegistry;
    @Autowired ObjectMapper objectMapper;

    private OrganizationEntity organization;
    private UserEntity submitter;
    private DatasourceEntity datasource;
    private RealtimeTestSocket socket;

    @BeforeEach
    void setUp() throws Exception {
        organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName("Group delivery");
        organization.setSlug("group-delivery-" + organization.getId());
        organizationRepository.save(organization);

        submitter = new UserEntity();
        submitter.setId(UUID.randomUUID());
        submitter.setEmail("group-delivery-" + submitter.getId() + "@example.com");
        submitter.setDisplayName("Group submitter");
        submitter.setPasswordHash("hash");
        submitter.setRole(UserRoleType.ANALYST);
        submitter.setAuthProvider(AuthProviderType.LOCAL);
        submitter.setActive(true);
        submitter.setOrganization(organization);
        userRepository.save(submitter);

        // The members run against the suite's own Postgres, so they really execute.
        var target = TestcontainersConfig.postgres;
        datasource = new DatasourceEntity();
        datasource.setId(UUID.randomUUID());
        datasource.setOrganization(organization);
        datasource.setName("DS-" + datasource.getId());
        datasource.setDbType(DbType.POSTGRESQL);
        datasource.setHost(target.getHost());
        datasource.setPort(target.getMappedPort(5432));
        datasource.setDatabaseName(target.getDatabaseName());
        datasource.setUsername(target.getUsername());
        datasource.setPasswordEncrypted(encryptionService.encrypt(target.getPassword()));
        datasource.setSslMode(SslMode.DISABLE);
        datasource.setConnectionPoolSize(2);
        datasource.setMaxRowsPerQuery(1000);
        datasource.setRequireReviewReads(false);
        datasource.setRequireReviewWrites(true);
        datasource.setAiAnalysisEnabled(false);
        datasource.setActive(true);
        datasourceRepository.save(datasource);

        socket = RealtimeTestSocket.open(port, submitter, jwtService, sessionRegistry, objectMapper);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (socket != null) {
            socket.close();
        }
        poolManager.evict(datasource.getId());
    }

    @Test
    void aManualRunPushesEveryMemberAndBothTransitionsToTheSubmitter() {
        var group = persistGroup(RequestGroupStatus.APPROVED, null);
        var first = persistMember(group, 0);
        var second = persistMember(group, 1);

        var view = requestGroupService.execute(group.getId(), organization.getId(),
                submitter.getId(), false);

        assertThat(view.status()).isEqualTo(RequestGroupStatus.EXECUTED);
        awaitTransitions(group, "APPROVED>EXECUTING", "EXECUTING>EXECUTED");
        await().atMost(DELIVERY_TIMEOUT).untilAsserted(() ->
                assertThat(memberPushes(group)).containsExactlyInAnyOrder(
                        first.getId() + ":0:" + RequestGroupItemStatus.EXECUTED,
                        second.getId() + ":1:" + RequestGroupItemStatus.EXECUTED));
    }

    /** {@code ScheduledGroupRunJob} makes exactly this call when a deferred group falls due. */
    @Test
    void aScheduledRunPushesItsMemberAndBothTransitionsToTheSubmitter() {
        var group = persistGroup(RequestGroupStatus.APPROVED,
                Instant.now().minus(Duration.ofMinutes(1)));
        var member = persistMember(group, 0);

        groupExecutionService.execute(group.getId(), null, "scheduled");

        awaitTransitions(group, "APPROVED>EXECUTING", "EXECUTING>EXECUTED");
        await().atMost(DELIVERY_TIMEOUT).untilAsserted(() ->
                assertThat(memberPushes(group)).containsExactly(
                        member.getId() + ":0:" + RequestGroupItemStatus.EXECUTED));
    }

    /** {@code GroupTimeoutJob} makes exactly this call for a group left in review too long. */
    @Test
    void aGroupThatTimesOutInReviewIsPushedToTheSubmitter() {
        var group = persistGroup(RequestGroupStatus.PENDING_REVIEW, null);
        persistMember(group, 0);

        assertThat(stateService.markTimedOut(group.getId())).isTrue();

        awaitTransitions(group, "PENDING_REVIEW>TIMED_OUT");
    }

    private void awaitTransitions(RequestGroupEntity group, String... expected) {
        await().atMost(DELIVERY_TIMEOUT).untilAsserted(() ->
                assertThat(pushesFor(group, "request_group.status_changed").stream()
                        .map(data -> data.get("old_status").asString() + ">"
                                + data.get("new_status").asString()))
                        .containsExactlyInAnyOrder(expected));
    }

    private List<String> memberPushes(RequestGroupEntity group) {
        return pushesFor(group, "request_group.item_executed").stream()
                .map(data -> data.get("item_id").asString() + ":"
                        + data.get("sequence_order").asInt() + ":" + data.get("status").asString())
                .toList();
    }

    private List<JsonNode> pushesFor(RequestGroupEntity group, String eventName) {
        return socket.data(eventName).stream()
                .filter(data -> group.getId().toString()
                        .equals(data.get("request_group_id").asString()))
                .toList();
    }

    private RequestGroupEntity persistGroup(RequestGroupStatus status, Instant scheduledFor) {
        var group = new RequestGroupEntity();
        group.setId(UUID.randomUUID());
        group.setOrganizationId(organization.getId());
        group.setName("bundle-" + group.getId());
        group.setStatus(status);
        group.setScheduledFor(scheduledFor);
        group.setSubmittedBy(submitter.getId());
        return groupRepository.save(group);
    }

    private RequestGroupItemEntity persistMember(RequestGroupEntity group, int sequenceOrder) {
        var item = new RequestGroupItemEntity();
        item.setId(UUID.randomUUID());
        item.setGroupId(group.getId());
        item.setSequenceOrder(sequenceOrder);
        item.setTargetKind(RequestGroupTargetKind.QUERY);
        item.setDatasourceId(datasource.getId());
        item.setSqlText("SELECT 1");
        item.setQueryType(QueryType.SELECT);
        return itemRepository.save(item);
    }
}
