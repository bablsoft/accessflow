package com.bablsoft.accessflow.api.internal.web;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.api.internal.GovernancePreset;
import com.bablsoft.accessflow.api.internal.GovernancePresetCatalog;
import com.bablsoft.accessflow.api.internal.GovernancePresetKey;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CreateReviewPlanCommand;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.ReviewPlanAdminService;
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
import com.bablsoft.accessflow.sqlreview.api.CreateSqlReviewRulesetCommand;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewRuleCatalogService;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewRuleConfigView;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewRuleView;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewRulesetService;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewSeverity;
import com.bablsoft.accessflow.workflow.api.ConditionNode;
import com.bablsoft.accessflow.workflow.api.CreateRoutingPolicyCommand;
import com.bablsoft.accessflow.workflow.api.RoutingAction;
import com.bablsoft.accessflow.workflow.api.RoutingPolicyService;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

import java.io.UnsupportedEncodingException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/** Every identifier is random and cleanup is scoped to this test's organizations. */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class AdminGovernancePresetControllerIntegrationTest {

    private static final String URI = "/api/v1/admin/governance-presets";
    private static final Set<Permission> REQUIRED = EnumSet.of(Permission.REVIEW_PLAN_MANAGE,
            Permission.ROUTING_POLICY_MANAGE, Permission.SQL_REVIEW_MANAGE);
    private static final List<String> TABLES = List.of("review_plans", "routing_policy",
            "sql_review_rulesets", "audit_log");

    @Autowired WebApplicationContext context;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired RoleRepository roleRepository;
    @Autowired RolePermissionRepository rolePermissionRepository;
    @Autowired JwtService jwtService;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired ReviewPlanAdminService reviewPlanAdminService;
    @Autowired RoutingPolicyService routingPolicyService;
    @Autowired SqlReviewRulesetService sqlReviewRulesetService;
    @Autowired SqlReviewRuleCatalogService sqlReviewRuleCatalogService;

    private final List<UUID> organizationIds = new ArrayList<>();
    private final List<UUID> userIds = new ArrayList<>();
    private final List<UUID> roleIds = new ArrayList<>();
    private MockMvcTester mvc;
    private OrganizationEntity org;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        org = saveOrganization();
    }

    @AfterEach
    void cleanUp() {
        for (UUID id : organizationIds) {
            jdbcTemplate.update("delete from audit_log where organization_id = ?", id);
            jdbcTemplate.update("delete from sql_review_rulesets where organization_id = ?", id);
            jdbcTemplate.update("delete from routing_policy where organization_id = ?", id);
            reviewPlanAdminService.list(id).forEach(plan -> reviewPlanAdminService.delete(plan.id(), id));
        }
        userRepository.deleteAllById(userIds);
        for (UUID roleId : roleIds) {
            rolePermissionRepository.deleteAll(rolePermissionRepository.findAllByRole_Id(roleId));
        }
        roleRepository.deleteAllById(roleIds);
        organizationRepository.deleteAllById(organizationIds);
    }

    @Test
    void previewsEveryPresetForAnEmptyOrganizationWithoutWritingAnything() {
        var before = rowCounts();

        var result = get(adminToken());

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.has_datasources").isEqualTo(false);
        assertThat(result).bodyJson().extractingPath("$.presets[*].key").asArray()
                .containsExactly("SMALL_TEAM", "REGULATED", "DEV_ONLY");
        assertThat(result).bodyJson().extractingPath("$.presets[*].items[*].status").asArray()
                .hasSize(10).containsOnly("WILL_CREATE");
        assertThat(result).bodyJson().extractingPath("$.presets[1].items[0].review_plan.escalation_after_hours")
                .isEqualTo(24);
        assertThat(result).bodyJson().extractingPath("$.presets[1].items[0].review_plan.approvers[1].role")
                .isEqualTo("ADMIN");
        assertThat(result).bodyJson().extractingPath("$.presets[0].items[2].routing_policy.action")
                .isEqualTo("AUTO_APPROVE");
        assertThat(result).bodyJson().doesNotHavePath("$.presets[0].items[2].routing_policy.condition");
        assertThat(result).bodyJson().doesNotHavePath("$.presets[0].items[0].skip_reason");
        assertThat(result).bodyJson().doesNotHavePath("$.presets[0].items[0].routing_policy");
        assertThat(rowCounts()).isEqualTo(before);
    }

    /** Creating the definitions through the real services also proves those services accept them. */
    @ParameterizedTest
    @EnumSource(GovernancePresetKey.class)
    void onceItsObjectsExistAPresetIsSkippedCompletely(GovernancePresetKey key) {
        var preset = GovernancePresetCatalog.find(key).orElseThrow();
        List<Object> ids = create(org, preset).stream().<Object>map(UUID::toString).toList();

        var result = get(adminToken());

        assertThat(result).hasStatusOk();
        var items = "$.presets[" + key.ordinal() + "].items[*]";
        assertThat(result).bodyJson().extractingPath(items + ".status").asArray()
                .hasSize(preset.items().size()).containsOnly("SKIPPED");
        assertThat(result).bodyJson().extractingPath(items + ".existing_id").asArray()
                .containsExactlyElementsOf(ids);
        assertThat(result).bodyJson().extractingPath(items + ".skip_reason").asArray()
                .containsExactlyElementsOf(skipReasons(preset));
    }

    @Test
    void anotherOrganizationsObjectsCauseNoSkips() {
        create(saveOrganization(), GovernancePresetCatalog.find(GovernancePresetKey.REGULATED).orElseThrow());

        assertThat(get(adminToken())).bodyJson().extractingPath("$.presets[*].items[*].status").asArray()
                .containsOnly("WILL_CREATE");
    }

    @Test
    void refusesAnUnauthenticatedCaller() {
        assertThat(mvc.get().uri(URI).exchange()).hasStatus(401);
    }

    @ParameterizedTest
    @EnumSource(value = Permission.class,
            names = {"REVIEW_PLAN_MANAGE", "ROUTING_POLICY_MANAGE", "SQL_REVIEW_MANAGE"})
    void refusesACallerWhoLacksOneOfTheThreePermissions(Permission missing) {
        var held = EnumSet.copyOf(REQUIRED);
        held.remove(missing);

        assertThat(get(customRoleToken(held))).hasStatus(403);
    }

    @Test
    void theThreePermissionsAreEnoughWithoutTheAdminRole() {
        assertThat(get(customRoleToken(REQUIRED))).hasStatusOk();
    }

    @Test
    void everyConfiguredRuleExistsAndDevelopmentLowersEveryBlockingDefault() {
        var rules = sqlReviewRuleCatalogService.rules(org.getId(), Locale.ENGLISH);
        var configured = GovernancePresetCatalog.all().stream()
                .flatMap(preset -> preset.sqlReviewRuleset().rules().stream())
                .map(SqlReviewRuleConfigView::ruleId).toList();
        assertThat(rules).extracting(SqlReviewRuleView::ruleId).containsAll(configured);

        var blocking = rules.stream()
                .filter(rule -> rule.defaultSeverity() == SqlReviewSeverity.BLOCK)
                .map(SqlReviewRuleView::ruleId)
                .filter(ruleId -> !ruleId.equals("protected_table"))
                .collect(Collectors.toSet());
        assertThat(GovernancePresetCatalog.find(GovernancePresetKey.DEV_ONLY).orElseThrow()
                .sqlReviewRuleset().rules()).extracting(SqlReviewRuleConfigView::ruleId)
                .containsExactlyInAnyOrderElementsOf(blocking);
    }

    @ParameterizedTest
    @EnumSource(GovernancePresetKey.class)
    void applyCreatesTheWholePresetAndAuditsEachObject(GovernancePresetKey key) {
        var preset = GovernancePresetCatalog.find(key).orElseThrow();
        var policyNames = preset.routingPolicies().stream().<Object>map(policy -> policy.name()).toList();
        var token = adminToken();

        var result = apply(key.name(), token);

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.key").isEqualTo(key.name());
        assertThat(result).bodyJson().extractingPath("$.items[*].item_key").asArray()
                .containsExactlyElementsOf(preset.items().stream().<Object>map(item -> item.itemKey()).toList());
        assertThat(result).bodyJson().extractingPath("$.items[*].status").asArray().containsOnly("CREATED");
        assertThat(result).bodyJson().doesNotHavePath("$.items[0].skip_reason");

        assertThat(get("/api/v1/review-plans", token)).bodyJson().extractingPath("$.content[*].name")
                .asArray().containsExactly(preset.reviewPlan().name());
        assertThat(get("/api/v1/review-plans", token)).bodyJson()
                .extractingPath("$.content[0].approvers[*].role").asArray()
                .containsExactlyInAnyOrder("REVIEWER", "ADMIN");
        var policies = get("/api/v1/admin/routing-policies", token);
        assertThat(policies).bodyJson().extractingPath("$[*].name").asArray()
                .containsExactlyElementsOf(policyNames);
        assertThat(policies).bodyJson().extractingPath("$[*].priority").asArray()
                .containsExactlyElementsOf(List.<Object>of(1, 2).subList(0, policyNames.size()));
        var rulesets = get("/api/v1/admin/sql-review-rulesets", token);
        assertThat(rulesets).bodyJson().extractingPath("$[*].name").asArray()
                .containsExactly(preset.sqlReviewRuleset().name());
        assertThat(rulesets).bodyJson().doesNotHavePath("$[0].environment");
        assertThat(rulesets).bodyJson().extractingPath("$[0].rules[*].rule_id").asArray()
                .containsExactlyInAnyOrderElementsOf(preset.sqlReviewRuleset().rules().stream()
                        .<Object>map(SqlReviewRuleConfigView::ruleId).toList());

        var expectedActions = new ArrayList<String>(List.of("REVIEW_PLAN_CREATED"));
        expectedActions.addAll(Collections.nCopies(policyNames.size(), "ROUTING_POLICY_CREATED"));
        expectedActions.add("SQL_REVIEW_RULESET_CREATED");
        assertThat(jdbcTemplate.queryForList("select action from audit_log where organization_id = ? "
                + "and actor_id is not null and metadata->>'source' = 'governance_preset' "
                + "and metadata->>'preset' = ?", String.class, org.getId(), key.name()))
                .containsExactlyInAnyOrderElementsOf(expectedActions);
        assertThat(rowCounts().getLast()).isEqualTo(preset.items().size());
    }

    @Test
    void applyingTwiceIsANoOpThatReturnsTheSameObjects() {
        var token = adminToken();
        var first = itemIds(apply("REGULATED", token));
        var before = rowCounts();

        var second = apply("REGULATED", token);

        assertThat(second).hasStatusOk();
        assertThat(second).bodyJson().extractingPath("$.items[*].status").asArray()
                .hasSize(4).containsOnly("SKIPPED");
        assertThat(itemIds(second)).isEqualTo(first);
        assertThat(rowCounts()).isEqualTo(before);
    }

    @Test
    void applyLeavesExistingObjectsAloneAndPutsNewPoliciesAfterThem() {
        var ownRuleset = createDefaultRuleset();
        var ownPolicy = createPolicy(7);

        var result = apply("SMALL_TEAM", adminToken());

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.items[*].status").asArray()
                .containsExactly("CREATED", "CREATED", "CREATED", "SKIPPED");
        assertThat(result).bodyJson().extractingPath("$.items[3].skip_reason")
                .isEqualTo("DEFAULT_RULESET_EXISTS");
        assertThat(result).bodyJson().extractingPath("$.items[3].id").isEqualTo(ownRuleset.toString());
        assertThat(sqlReviewRulesetService.list(org.getId())).singleElement()
                .satisfies(ruleset -> assertThat(ruleset.name()).isEqualTo("Own default"));
        var policies = routingPolicyService.list(org.getId());
        assertThat(policies).extracting(policy -> policy.priority()).containsExactly(7, 8, 9);
        assertThat(policies.getFirst().id()).isEqualTo(ownPolicy);
        assertThat(policies.getFirst().version()).isZero();
    }

    @Test
    void applyTouchesOnlyTheCallersOrganization() {
        var other = saveOrganization();

        assertThat(apply("SMALL_TEAM", adminToken())).hasStatusOk();

        assertThat(reviewPlanAdminService.list(other.getId())).isEmpty();
        assertThat(routingPolicyService.list(other.getId())).isEmpty();
        assertThat(sqlReviewRulesetService.list(other.getId())).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"UNKNOWN", "small_team"})
    void applyAnswersAnUnknownKeyWith404(String key) {
        var result = apply(key, adminToken());

        assertThat(result).hasStatus(404);
        assertThat(result).bodyJson().extractingPath("$.error").isEqualTo("GOVERNANCE_PRESET_NOT_FOUND");
        assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("Governance preset not found");
    }

    @Test
    void applyRefusesAnUnauthenticatedCaller() {
        assertThat(mvc.post().uri(URI + "/SMALL_TEAM/apply").exchange()).hasStatus(401);
    }

    @ParameterizedTest
    @EnumSource(value = Permission.class,
            names = {"REVIEW_PLAN_MANAGE", "ROUTING_POLICY_MANAGE", "SQL_REVIEW_MANAGE"})
    void applyRefusesACallerWhoLacksOneOfTheThreePermissions(Permission missing) {
        var held = EnumSet.copyOf(REQUIRED);
        held.remove(missing);
        var before = rowCounts();

        assertThat(apply("SMALL_TEAM", customRoleToken(held))).hasStatus(403);

        assertThat(rowCounts()).isEqualTo(before);
    }

    @Test
    void aRacedDefaultRulesetIsAConflictAndRollsBackThePlanAndThePolicies() throws Exception {
        var result = applyWhile(this::createDefaultRuleset, "sql_review_rulesets");

        assertThat(result).hasStatus(409);
        assertThat(result).bodyJson().extractingPath("$.error")
                .isEqualTo("SQL_REVIEW_RULESET_DEFAULT_CONFLICT");
        assertThat(rowCounts()).containsExactly(0L, 0L, 1L, 0L);
    }

    @Test
    void aRacedRoutingPriorityIsAConflictAndRollsBackThePlan() throws Exception {
        var result = applyWhile(() -> createPolicy(1), "routing_policy");

        assertThat(result).hasStatus(409);
        assertThat(result).bodyJson().extractingPath("$.error").isEqualTo("ROUTING_POLICY_PRIORITY_CONFLICT");
        assertThat(rowCounts()).containsExactly(0L, 1L, 0L, 0L);
    }

    /**
     * Applies SMALL_TEAM while another transaction holds {@code rival} uncommitted, and commits that
     * transaction only once the apply waits for it on the unique index of {@code table}.
     */
    private MvcTestResult applyWhile(Runnable rival, String table) throws Exception {
        var token = adminToken();
        CompletableFuture<MvcTestResult> pending = new TransactionTemplate(transactionManager).execute(status -> {
            rival.run();
            var applying = CompletableFuture.supplyAsync(() -> apply("SMALL_TEAM", token));
            await().atMost(Duration.ofSeconds(20)).until(() -> anInsertWaitsOn(table));
            return applying;
        });
        return pending.get(30, TimeUnit.SECONDS);
    }

    private boolean anInsertWaitsOn(String table) {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject("""
                select exists (select 1 from pg_stat_activity
                               where datname = current_database() and wait_event_type = 'Lock'
                                 and query ilike ?)
                """, Boolean.class, "insert into " + table + " %"));
    }

    private UUID createDefaultRuleset() {
        return sqlReviewRulesetService.create(org.getId(), new CreateSqlReviewRulesetCommand(
                "Own default", null, null, true, List.of())).id();
    }

    private UUID createPolicy(int priority) {
        return routingPolicyService.create(new CreateRoutingPolicyCommand(org.getId(), null, "Own policy",
                null, priority, true, new ConditionNode.HasWhereClause(true), RoutingAction.AUTO_APPROVE,
                null, null)).id();
    }

    private static List<Object> skipReasons(GovernancePreset preset) {
        var reasons = new ArrayList<Object>(Collections.nCopies(preset.items().size() - 1, "NAME_EXISTS"));
        reasons.add("DEFAULT_RULESET_EXISTS");
        return reasons;
    }

    /** Creates every item of the preset and returns the new ids in item order. */
    private List<UUID> create(OrganizationEntity organization, GovernancePreset preset) {
        var orgId = organization.getId();
        var ids = new ArrayList<UUID>();
        var plan = preset.reviewPlan();
        ids.add(reviewPlanAdminService.create(new CreateReviewPlanCommand(orgId, plan.name(), null,
                plan.requiresAiReview(), plan.requiresHumanApproval(), plan.minApprovalsRequired(),
                plan.approvalTimeoutHours(), plan.escalationAfterHours(), plan.nudgeIntervalHours(),
                plan.autoApproveReads(), List.of(), plan.approvers())).id());
        for (var policy : preset.routingPolicies()) {
            ids.add(routingPolicyService.create(new CreateRoutingPolicyCommand(orgId, null, policy.name(),
                    null, ids.size() * 10, true, policy.condition(), policy.action(), null,
                    policy.reason())).id());
        }
        ids.add(sqlReviewRulesetService.create(orgId, new CreateSqlReviewRulesetCommand(
                preset.sqlReviewRuleset().name(), null, null, true, preset.sqlReviewRuleset().rules())).id());
        return ids;
    }

    private MvcTestResult get(String token) {
        return get(URI, token);
    }

    private MvcTestResult get(String uri, String token) {
        return mvc.get().uri(uri).header(HttpHeaders.AUTHORIZATION, "Bearer " + token).exchange();
    }

    private MvcTestResult apply(String key, String token) {
        return mvc.post().uri(URI + "/{key}/apply", key)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token).exchange();
    }

    private static List<String> itemIds(MvcTestResult result) {
        try {
            return JsonPath.read(result.getResponse().getContentAsString(), "$.items[*].id");
        } catch (UnsupportedEncodingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private List<Long> rowCounts() {
        return TABLES.stream().map(table -> jdbcTemplate.queryForObject(
                "select count(*) from " + table + " where organization_id = ?", Long.class, org.getId()))
                .toList();
    }

    private OrganizationEntity saveOrganization() {
        var id = UUID.randomUUID();
        var entity = new OrganizationEntity();
        entity.setId(id);
        entity.setName("Presets " + id);
        entity.setSlug("presets-" + id);
        organizationIds.add(id);
        return organizationRepository.save(entity);
    }

    private String adminToken() {
        return token(UserRoleType.ADMIN, null);
    }

    private String customRoleToken(Set<Permission> permissions) {
        var role = new RoleEntity();
        role.setId(UUID.randomUUID());
        role.setOrganization(org);
        role.setName("Presets " + role.getId());
        role.setSystem(false);
        roleRepository.save(role);
        roleIds.add(role.getId());
        permissions.forEach(permission ->
                rolePermissionRepository.save(new RolePermissionEntity(role, permission)));
        return token(null, role);
    }

    private String token(UserRoleType systemRole, RoleEntity customRole) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail("presets-" + user.getId() + "@example.com");
        user.setDisplayName("Presets");
        user.setPasswordHash("hash");
        user.setRole(systemRole);
        user.setRoleRef(customRole);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(org);
        userIds.add(user.getId());
        userRepository.save(user);
        return jwtService.generateAccessToken(new UserView(user.getId(), user.getEmail(),
                user.getDisplayName(), systemRole, customRole == null ? null : customRole.getId(),
                user.roleName(), org.getId(), true, user.getAuthProvider(), user.getPasswordHash(),
                user.getLastLoginAt(), user.getPreferredLanguage(), user.isTotpEnabled(),
                user.isPlatformAdmin(), user.getCreatedAt()));
    }
}
