package com.bablsoft.accessflow.workflow.internal.web;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.QueryRequestEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.RoleEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.RolePermissionEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.QueryRequestRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.RolePermissionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.RoleRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.context.WebApplicationContext;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/**
 * {@code GET /queries?q=} (#1477) over HTTP and real PostgreSQL: what each match rule finds, and that
 * the search never tells a caller what SQL they cannot open contains.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class QueryTextSearchIntegrationTest {

    private static final String PATH = "/api/v1/queries";
    private static final String SECRET_SQL = "SELECT iban FROM payroll.salaries";

    @Autowired WebApplicationContext context;
    @Autowired JwtService jwtService;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired RoleRepository roleRepository;
    @Autowired RolePermissionRepository rolePermissionRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired QueryRequestRepository queryRequestRepository;

    private MockMvcTester mvc;
    private OrganizationEntity org;
    private OrganizationEntity otherOrg;
    private DatasourceEntity datasource;
    private UserEntity admin;
    private UserEntity analyst;
    private UserEntity colleague;
    /** Lists every query of the organization, but opens only their own. */
    private UserEntity steward;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        org = saveOrg();
        otherOrg = saveOrg();
        datasource = saveDatasource(org);
        admin = saveUser(org, UserRoleType.ADMIN, null);
        analyst = saveUser(org, UserRoleType.ANALYST, null);
        colleague = saveUser(org, UserRoleType.ANALYST, null);
        steward = saveUser(org, null, saveRole(Permission.QUERY_ADMIN));
    }

    /** Only this test's organizations: the database is shared. */
    @AfterEach
    void cleanup() {
        for (var id : List.of(org.getId(), otherOrg.getId())) {
            jdbcTemplate.update("DELETE FROM query_requests WHERE datasource_id IN "
                    + "(SELECT id FROM datasources WHERE organization_id = ?)", id);
            jdbcTemplate.update("DELETE FROM datasources WHERE organization_id = ?", id);
            jdbcTemplate.update("DELETE FROM users WHERE organization_id = ?", id);
            jdbcTemplate.update("DELETE FROM role_permissions WHERE role_id IN "
                    + "(SELECT id FROM roles WHERE organization_id = ?)", id);
            jdbcTemplate.update("DELETE FROM roles WHERE organization_id = ?", id);
            jdbcTemplate.update("DELETE FROM organizations WHERE id = ?", id);
        }
    }

    @Test
    void theStartOfTheIdFindsTheQuery() {
        var id = UUID.fromString("ab12cd34-ef56-4a78-9b01-" + randomTail());
        saveQuery(id, datasource, analyst, "SELECT 1", QueryStatus.EXECUTED);
        saveQuery(datasource, analyst, "SELECT 2");

        for (var q : List.of("ab12cd34", "ab12cd34-ef56", " AB12CD34-EF ", id.toString())) {
            assertThat(found(analyst, q)).as(q).containsExactly(id);
        }
        assertThat(found(analyst, "cd34-ef56")).as("only the start of the id").isEmpty();
        assertThat(found(analyst, id + "0")).isEmpty();
    }

    @Test
    void aFragmentOfTheSqlFindsTheCallersOwnQuery() {
        var orders = saveQuery(datasource, analyst, "SELECT * FROM Orders_EU WHERE note LIKE '100%'");
        var paths = saveQuery(datasource, analyst, "SELECT 'C:\\temp' AS p FROM ordersXeu");
        var cities = saveQuery(datasource, analyst, "SELECT 'İstanbul', 'Заказы'");

        assertThat(found(analyst, " from orders")).containsExactlyInAnyOrder(orders, paths);
        assertThat(found(analyst, "orders_eu")).containsExactly(orders);
        assertThat(found(analyst, "%")).containsExactly(orders);
        assertThat(found(analyst, "\\")).containsExactly(paths);
        assertThat(found(analyst, "İstanbul")).containsExactly(cities);
        assertThat(found(analyst, "заказы")).containsExactly(cities);
        assertThat(found(analyst, "nothing like it")).isEmpty();
    }

    /** Hex text can be the start of one id and part of another query's SQL. */
    @Test
    void bothRulesApplyToTextThatCouldStartAnId() {
        var byId = UUID.fromString("facade00-0000-4000-8000-" + randomTail());
        saveQuery(byId, datasource, analyst, "SELECT 1", QueryStatus.EXECUTED);
        var bySql = saveQuery(datasource, analyst, "SELECT * FROM facade00_log");

        assertThat(found(analyst, "facade00")).containsExactlyInAnyOrder(byId, bySql);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "\u3000", "\0"})
    void blankTextReturnsWhatNoTextReturns(String blank) {
        saveQuery(datasource, analyst, "SELECT 1");
        saveQuery(datasource, analyst, "SELECT 2");

        assertThat(found(analyst, null)).hasSize(2);
        assertThat(found(analyst, blank)).isEqualTo(found(analyst, null));
    }

    /**
     * The point of the split rule. The steward sees the colleague's row in the list but cannot open
     * it, so SQL that is there must answer exactly like SQL that is nowhere.
     */
    @Test
    void whoeverListsAQueryButCannotOpenItLearnsNothingAboutItsSql() throws Exception {
        var secret = saveQuery(datasource, colleague, SECRET_SQL);
        assertThat(found(steward, null)).containsExactly(secret);
        assertThat(get(steward, PATH + "/" + secret)).hasStatus(404);

        var nowhere = list(steward, "zzz-not-in-any-query").getResponse().getContentAsString();
        for (var q : List.of("payroll", "iban", "SELECT", SECRET_SQL)) {
            assertThat(list(steward, q).getResponse().getContentAsString()).as(q).isEqualTo(nowhere);
        }
        assertThat(found(steward, secret.toString().substring(0, 8))).containsExactly(secret);
    }

    /** Hex text takes the id branch, which must not carry the SQL match of another's query with it. */
    @Test
    void textThatCouldStartAnIdDoesNotReachUnreadableSql() {
        var secret = saveQuery(UUID.fromString("11111111-1111-4111-8111-" + randomTail()), datasource, colleague,
                "SELECT * FROM cards WHERE pin = 4242", QueryStatus.EXECUTED);

        assertThat(found(steward, "4242")).isEmpty();
        assertThat(found(admin, "4242")).containsExactly(secret);
    }

    @Test
    void whoeverListsEveryQueryStillFindsTheirOwnBySql() {
        saveQuery(datasource, colleague, SECRET_SQL);
        var own = saveQuery(datasource, steward, "SELECT count(*) FROM payroll.runs");

        assertThat(found(steward, "payroll")).containsExactly(own);
    }

    @Test
    void whoeverCanOpenEveryQuerySearchesEverySql() {
        var secret = saveQuery(datasource, colleague, SECRET_SQL);

        assertThat(get(admin, PATH + "/" + secret)).hasStatusOk();
        assertThat(found(admin, "PAYROLL")).containsExactly(secret);
    }

    @Test
    void aPlainUserNeverFindsSomeoneElsesQuery() {
        var secret = saveQuery(datasource, colleague, SECRET_SQL);

        assertThat(found(analyst, "payroll")).isEmpty();
        assertThat(found(analyst, secret.toString())).isEmpty();
    }

    @Test
    void aQueryOfAnotherOrganizationIsNeverFound() {
        var foreigner = saveUser(otherOrg, UserRoleType.ANALYST, null);
        var foreign = saveQuery(saveDatasource(otherOrg), foreigner, SECRET_SQL);

        assertThat(found(admin, "payroll")).isEmpty();
        assertThat(found(admin, foreign.toString())).isEmpty();
    }

    /** The two rules are one condition: an OR that escaped it would let either rule skip the status. */
    @Test
    void theTextCombinesWithTheOtherFiltersAndPaging() {
        var rejected = UUID.fromString("abcdef00-0000-4000-8000-" + randomTail());
        saveQuery(rejected, datasource, analyst, "SELECT abcdef00", QueryStatus.REJECTED);
        for (int i = 0; i < 3; i++) {
            saveQuery(datasource, analyst, "SELECT abcdef00 AS c" + i);
        }

        assertThat(get(analyst, PATH + "?q=abcdef00&status=EXECUTED&size=2&page=1"))
                .hasStatusOk().bodyJson()
                .hasPathSatisfying("$.total_elements", total -> assertThat(total).isEqualTo(3))
                .extractingPath("$.content[*].id").asArray().hasSize(1).doesNotContain(rejected.toString());
        assertThat(get(analyst, PATH + "?q=abcdef00&status=REJECTED"))
                .bodyJson().extractingPath("$.content[*].id").asArray().containsExactly(rejected.toString());
    }

    @Test
    void aFoundRowIsTheRowOfThePlainList() throws Exception {
        saveQuery(datasource, analyst, SECRET_SQL);

        var plain = list(analyst, null).getResponse().getContentAsString();
        assertThat(list(analyst, "payroll").getResponse().getContentAsString()).isEqualTo(plain)
                .doesNotContain("salaries");
    }

    private MvcTestResult list(UserEntity caller, String q) {
        var request = mvc.get().uri(PATH).header(HttpHeaders.AUTHORIZATION, bearer(caller));
        return (q == null ? request : request.param("q", q)).exchange();
    }

    private MvcTestResult get(UserEntity caller, String uri) {
        return mvc.get().uri(uri).header(HttpHeaders.AUTHORIZATION, bearer(caller)).exchange();
    }

    private List<UUID> found(UserEntity caller, String q) {
        var result = list(caller, q);
        assertThat(result).hasStatusOk();
        var ids = new ArrayList<UUID>();
        assertThat(result).bodyJson().extractingPath("$.content[*].id").asArray()
                .satisfies(values -> List.of(values).forEach(id -> ids.add(UUID.fromString(id.toString()))));
        assertThat(result).bodyJson().extractingPath("$.total_elements").isEqualTo(ids.size());
        return ids;
    }

    /** The last group of a UUID, so that a chosen prefix never collides with a leftover row. */
    private static String randomTail() {
        return UUID.randomUUID().toString().substring(24);
    }

    private UUID saveQuery(DatasourceEntity target, UserEntity submitter, String sql) {
        // Never starts like a text searched for above.
        var id = UUID.fromString("00000000" + UUID.randomUUID().toString().substring(8));
        return saveQuery(id, target, submitter, sql, QueryStatus.EXECUTED);
    }

    private UUID saveQuery(UUID id, DatasourceEntity target, UserEntity submitter, String sql, QueryStatus status) {
        var query = new QueryRequestEntity();
        query.setId(id);
        query.setDatasource(target);
        query.setSubmittedBy(submitter);
        query.setSqlText(sql);
        query.setQueryType(QueryType.SELECT);
        query.setStatus(status);
        return queryRequestRepository.save(query).getId();
    }

    private OrganizationEntity saveOrg() {
        var entity = new OrganizationEntity();
        entity.setId(UUID.randomUUID());
        entity.setName("Org-" + entity.getId());
        entity.setSlug("org-" + entity.getId());
        return organizationRepository.save(entity);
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

    private UserEntity saveUser(OrganizationEntity owner, UserRoleType systemRole, RoleEntity customRole) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setOrganization(owner);
        user.setEmail(user.getId() + "@example.com");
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

    private DatasourceEntity saveDatasource(OrganizationEntity owner) {
        var ds = new DatasourceEntity();
        ds.setId(UUID.randomUUID());
        ds.setOrganization(owner);
        ds.setName("DS-" + ds.getId());
        ds.setDbType(DbType.POSTGRESQL);
        ds.setHost("nope.invalid");
        ds.setPort(65000);
        ds.setDatabaseName("appdb");
        ds.setUsername("svc");
        ds.setPasswordEncrypted("ENC(x)");
        ds.setSslMode(SslMode.DISABLE);
        ds.setConnectionPoolSize(1);
        ds.setMaxRowsPerQuery(1);
        ds.setActive(true);
        return datasourceRepository.save(ds);
    }

    private String bearer(UserEntity user) {
        return "Bearer " + jwtService.generateAccessToken(new UserView(user.getId(), user.getEmail(),
                user.getDisplayName(), user.getRole(), user.getRoleRef() == null ? null : user.getRoleRef().getId(),
                user.roleName(), user.getOrganization().getId(), true, AuthProviderType.LOCAL,
                user.getPasswordHash(), null, null, false, false, user.getCreatedAt()));
    }
}
