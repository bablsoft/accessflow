package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.MysqlDriverCacheTestcontainersConfig;
import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryDryRunResult;
import com.bablsoft.accessflow.core.api.QueryPlanNode;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceUserPermissionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.proxy.api.DatasourceConnectionPoolManager;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.ResultColumn;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.proxy.api.QueryExecutor;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.core.api.SoftDeleteDirective;
import com.bablsoft.accessflow.core.api.TableAccessScope;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.bablsoft.accessflow.core.api.UpdateExecutionResult;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.security.access.AccessDeniedException;
import org.testcontainers.mysql.MySQLContainer;

import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ImportTestcontainers({TestcontainersConfig.class, MysqlDriverCacheTestcontainersConfig.class})
class DefaultQueryExecutorMysqlIntegrationTest {

    @SuppressWarnings({"rawtypes", "resource"})
    static MySQLContainer customerDb = new MySQLContainer("mysql:8.0")
            .withDatabaseName("customer")
            .withUsername("customer_user")
            .withPassword("customer-pw")
            .withCommand("--default-authentication-plugin=mysql_native_password");

    @Autowired QueryExecutor executor;
    @Autowired DatasourceConnectionPoolManager poolManager;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired DatasourceUserPermissionRepository permissionRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired CredentialEncryptionService encryptionService;

    private OrganizationEntity org;
    private DatasourceEntity datasource;

    @BeforeAll
    static void startCustomerDb() {
        customerDb.start();
    }

    @AfterAll
    static void stopCustomerDb() {
        customerDb.stop();
    }

    @BeforeEach
    void setUp() throws Exception {
        permissionRepository.deleteAll();
        datasourceRepository.deleteAll();
        userRepository.deleteAll();
        organizationRepository.deleteAll();
        org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Primary");
        org.setSlug("primary");
        organizationRepository.save(org);
        datasource = saveDatasource();

        try (var connection = DriverManager.getConnection(customerDb.getJdbcUrl(),
                customerDb.getUsername(), customerDb.getPassword());
             var statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS rich");
            statement.execute("""
                    CREATE TABLE rich (
                        id      BINARY(16) PRIMARY KEY,
                        payload JSON NOT NULL,
                        photo   BLOB NOT NULL,
                        qty     INT NOT NULL
                    )""");
            statement.execute("""
                    INSERT INTO rich VALUES (
                        UNHEX(REPLACE('11111111-1111-1111-1111-111111111111','-','')),
                        JSON_OBJECT('k', 1),
                        UNHEX('DEADBEEF'),
                        42
                    )""");
            statement.execute("DROP TABLE IF EXISTS members");
            statement.execute("""
                    CREATE TABLE members (
                        id     INT PRIMARY KEY,
                        email  VARCHAR(128) NOT NULL,
                        tenant INT NOT NULL,
                        joined DATE NOT NULL,
                        season YEAR NOT NULL
                    )""");
            statement.execute("""
                    INSERT INTO members VALUES
                        (1, 'o''brien@acme.example', 42, '2024-01-01', 2024),
                        (2, 'sam@acme.example', 7, '2025-06-30', 1999)""");
        }
    }

    @AfterEach
    void cleanup() {
        if (datasource != null) {
            poolManager.evict(datasource.getId());
        }
        permissionRepository.deleteAll();
        datasourceRepository.deleteAll();
        userRepository.deleteAll();
        organizationRepository.deleteAll();
    }

    @Test
    void selectOneAgainstMysql() {
        var result = (SelectExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(), "SELECT 1", QueryType.SELECT, null, null));

        assertThat(result.rowCount()).isEqualTo(1);
        assertThat(((Number) result.rows().getFirst().getFirst()).longValue()).isEqualTo(1L);
    }

    @Test
    void dryRunSelectReturnsPlanFromMysqlJsonExplain() {
        var result = executor.dryRun(new QueryExecutionRequest(
                datasource.getId(), "SELECT qty FROM rich WHERE qty > 10",
                QueryType.SELECT, null, null));

        assertThat(result.supported()).isTrue();
        assertThat(result.queryType()).isEqualTo(QueryType.SELECT);
        // EXPLAIN FORMAT=JSON yields a query_block; the planner returns a tree + raw JSON.
        assertThat(result.rawPlan()).contains("query_block");
        assertThat(result.plan()).isNotNull();
    }

    @Test
    void dryRunKeepsThePlanStructureAndTheNativeExplainTable() {
        var result = executor.dryRun(new QueryExecutionRequest(datasource.getId(), """
                SELECT m.email, r.qty FROM members m JOIN rich r ON r.qty = m.tenant
                WHERE m.id IN (SELECT tenant FROM members WHERE season > 2000)
                ORDER BY r.qty""", QueryType.SELECT, null, null));

        assertThat(result.supported()).isTrue();
        var nodes = flatten(result.plan()).toList();
        assertThat(nodes).extracting(QueryPlanNode::target).contains("m", "r");
        // The plan is a tree again (#1341): tables sit beneath their join / sort step.
        assertThat(result.plan().children()).noneMatch(node -> node.target() != null);
        assertThat(nodes).filteredOn(node -> "m".equals(node.target())).first()
                .satisfies(node -> assertThat(node.attributes())
                        .containsKeys("access_type", "filtered", "rows_examined_per_scan")
                        .containsEntry("possible_keys", "PRIMARY"));
        assertThat(result.planTable().columns()).contains("id", "select_type", "table",
                "partitions", "type", "possible_keys", "key", "key_len", "ref", "rows",
                "filtered", "Extra");
        assertThat(result.planTable().rows()).hasSizeGreaterThanOrEqualTo(3);
    }

    @Test
    void dryRunForDisclosureKeepsAttributesAndFetchesNoNativeTable() {
        var disclosed = executor.dryRunForDisclosure(rowSecured("email", "o'brien@acme.example"));

        var member = disclosed.plan().children().getFirst();
        assertThat(member.attributes()).containsEntry("access_type", "ALL")
                .doesNotContainKey("partitions");
        assertThat(disclosed.planTable()).isNull();
        assertThat(member.attributes().toString()).doesNotContain("brien");
    }

    private static Stream<QueryPlanNode> flatten(QueryPlanNode node) {
        return Stream.concat(Stream.of(node),
                node.children().stream().flatMap(DefaultQueryExecutorMysqlIntegrationTest::flatten));
    }

    @Test
    void dryRunForDisclosureMasksTheValueConnectorJInlined() {
        var request = rowSecured("email", "o'brien@acme.example");

        var bound = executor.dryRun(request);
        var disclosed = executor.dryRunForDisclosure(request);

        // The caller's own dry-run still shows their value; the disclosed one masks it (#1094).
        assertThat(planText(bound)).contains("brien");
        var member = disclosed.plan().children().getFirst();
        assertThat(member.target()).isEqualTo("members");
        assertThat(member.detail()).isEqualTo("(`customer`.`members`.`email` = '<row-security>')");
        assertThat(disclosed.rawPlan()).contains("'<row-security>'");
        assertThat(planText(disclosed)).doesNotContain("brien");
        assertThat(disclosed.estimatedRows()).isEqualTo(bound.estimatedRows());
    }

    @Test
    void dryRunForDisclosureMasksAValueMysqlConvertedIntoANumber() {
        // MySQL prints '042' compared with an INT column as 42; it is masked by its value.
        var request = rowSecured("tenant", "042");

        var bound = executor.dryRun(request);
        var disclosed = executor.dryRunForDisclosure(request);

        assertThat(planText(bound)).containsPattern("\\b42\\b");
        var member = disclosed.plan().children().getFirst();
        assertThat(member.detail()).isEqualTo("(`customer`.`members`.`tenant` = <row-security>)");
        assertThat(disclosed.rawPlan()).contains("= <row-security>)");
        assertThat(planText(disclosed)).doesNotContain("042").doesNotContainPattern("\\b42\\b");
    }

    @Test
    void dryRunForDisclosureDropsAValueMysqlConvertedIntoADateLiteral() {
        // MySQL prints '20240101' compared with a DATE column as DATE'2024-01-01', a form the
        // value's own text cannot match, so the text is dropped.
        var disclosed = executor.dryRunForDisclosure(rowSecured("joined", "20240101"));

        var member = disclosed.plan().children().getFirst();
        assertThat(member.target()).isEqualTo("members");
        assertThat(member.detail()).isNull();
        assertThat(disclosed.rawPlan()).isNull();
        assertThat(planText(disclosed)).doesNotContain("20240101").doesNotContain("2024-01-01");
    }

    @Test
    void dryRunForDisclosureMasksATwoDigitValueMysqlConvertedIntoAYear() {
        // MySQL prints '24' compared with a YEAR column as 2024.
        var request = rowSecured("season", "24");

        var bound = executor.dryRun(request);
        var disclosed = executor.dryRunForDisclosure(request);

        assertThat(planText(bound)).containsPattern("\\b2024\\b");
        var member = disclosed.plan().children().getFirst();
        assertThat(member.detail()).isEqualTo("(`customer`.`members`.`season` = <row-security>)");
        assertThat(planText(disclosed)).doesNotContainPattern("\\b2024\\b");
    }

    /** Member 1 is in tenant 42, member 2 in tenant 7; each statement reaches member 2. */
    @Test
    void rowSecurityRefusesAWriteThatReachesARowOutsideThePolicyAnotherWay() {
        var directive = new RowSecurityDirective(UUID.randomUUID(), "members", "tenant",
                RowSecurityOperator.EQUALS, List.of("42"));
        var statements = Map.of(
                "UPDATE members m, members o SET o.email = 'taken' WHERE m.id = 1 AND o.id = 2",
                QueryType.UPDATE,
                "DELETE o FROM members m JOIN members o ON o.id = 2 WHERE m.id = 1",
                QueryType.DELETE,
                "INSERT INTO members VALUES (2, 'taken', 42, '2024-01-01', 2024) "
                        + "ON DUPLICATE KEY UPDATE tenant = 42, email = 'taken'", QueryType.INSERT);

        statements.forEach((sql, type) -> assertThatThrownBy(() -> executor.execute(
                new QueryExecutionRequest(datasource.getId(), sql, type, null, null, List.of(),
                        List.of(), List.of(directive), false, null)))
                .as(sql).isInstanceOf(UnrewritableRowSecurityException.class));

        var rows = (SelectExecutionResult) executor.execute(
                read("SELECT email, tenant FROM members ORDER BY id"));
        assertThat(rows.rows()).extracting(row -> row.get(0) + ":" + row.get(1))
                .containsExactly("o'brien@acme.example:42", "sam@acme.example:7");
    }

    /** A column qualified by its table's own name reads the filtered rows; it used to be refused. */
    @Test
    void rowSecurityFiltersAStatementThatQualifiesColumnsWithTheTableName() {
        var directive = new RowSecurityDirective(UUID.randomUUID(), "members", "tenant",
                RowSecurityOperator.EQUALS, List.of("42"));
        for (var sql : List.of(
                "SELECT members.email FROM members ORDER BY members.id",
                "SELECT `members`.email FROM members WHERE members.id > 0")) {
            var result = (SelectExecutionResult) executor.execute(new QueryExecutionRequest(
                    datasource.getId(), sql, QueryType.SELECT, null, null, List.of(), List.of(),
                    List.of(directive), false, null));

            assertThat(result.rows()).as(sql).extracting(row -> row.get(0))
                    .containsExactly("o'brien@acme.example");
        }
    }

    private QueryExecutionRequest rowSecured(String column, String value) {
        var directive = new RowSecurityDirective(UUID.randomUUID(), "members", column,
                RowSecurityOperator.EQUALS, List.of(value));
        return new QueryExecutionRequest(datasource.getId(), "SELECT id FROM members",
                QueryType.SELECT, null, null, List.of(), List.of(), List.of(directive), false,
                null);
    }

    /**
     * The text a dry-run shows: the raw plan and each plan node's own strings. Not the record's
     * {@code toString()}, which also prints the wall-clock duration and random policy ids — a
     * duration such as {@code PT0.017800423S} contains {@code 042}.
     */
    private static String planText(QueryDryRunResult result) {
        return Stream.concat(Stream.of(result.rawPlan(), result.unsupportedReason()),
                        nodeText(result.plan()))
                .filter(Objects::nonNull)
                .collect(Collectors.joining("\n"));
    }

    private static Stream<String> nodeText(QueryPlanNode node) {
        if (node == null) {
            return Stream.empty();
        }
        return Stream.concat(Stream.of(node.operation(), node.target(), node.detail()),
                node.children().stream()
                        .flatMap(DefaultQueryExecutorMysqlIntegrationTest::nodeText));
    }

    @Test
    void dryRunUpdateDoesNotMutateMysqlData() {
        var result = executor.dryRun(new QueryExecutionRequest(
                datasource.getId(), "UPDATE rich SET qty = 999", QueryType.UPDATE, null, null));
        assertThat(result.supported()).isTrue();

        var check = (SelectExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(), "SELECT count(*) FROM rich WHERE qty = 999",
                QueryType.SELECT, null, null));
        assertThat(((Number) check.rows().getFirst().getFirst()).longValue()).isZero();
    }

    @Test
    void insertReturnsRowsAffectedAgainstMysql() {
        var result = (UpdateExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(),
                "INSERT INTO rich VALUES ("
                        + "UNHEX(REPLACE('22222222-2222-2222-2222-222222222222','-','')),"
                        + "JSON_OBJECT('k', 2), UNHEX('CAFEBABE'), 7)",
                QueryType.INSERT, null, null));

        assertThat(result.rowsAffected()).isEqualTo(1);
    }

    @Test
    void softDeleteKeepsTheOrderAndLimitOfTheDelete() throws Exception {
        try (var connection = DriverManager.getConnection(customerDb.getJdbcUrl(),
                customerDb.getUsername(), customerDb.getPassword());
             var statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS notes");
            statement.execute("CREATE TABLE notes (id INT PRIMARY KEY, deleted_at DATETIME NULL)");
            statement.execute("INSERT INTO notes (id) VALUES (1), (2), (3)");
        }
        var soft = new SoftDeleteDirective(UUID.randomUUID(), "notes", "deleted_at");
        var live = new RowSecurityDirective(UUID.randomUUID(), "notes", "deleted_at",
                RowSecurityOperator.IS_NULL, List.of());

        var result = (UpdateExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(), "DELETE FROM notes ORDER BY id DESC LIMIT 1", QueryType.DELETE,
                null, null, List.of(), List.of(), List.of(live), false, null, List.of(soft)));

        assertThat(result.rowsAffected()).isEqualTo(1);
        var marked = (SelectExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(), "SELECT id FROM notes WHERE deleted_at IS NOT NULL",
                QueryType.SELECT, null, null));
        assertThat(marked.rows()).extracting(row -> row.get(0)).containsExactly(3);
    }

    @Test
    void aMaskedColumnIsMaskedUnderAnAliasAndInsideAnExpression() {
        var policyId = UUID.randomUUID();
        var mask = new com.bablsoft.accessflow.core.api.ColumnMaskDirective("customer.members.email",
                com.bablsoft.accessflow.core.api.MaskingStrategy.EMAIL, java.util.Map.of(), policyId);
        java.util.function.Function<String, SelectExecutionResult> run = sql ->
                (SelectExecutionResult) executor.execute(new QueryExecutionRequest(
                        datasource.getId(), sql, QueryType.SELECT, null, null,
                        List.of("customer.members.tenant"), List.of(mask), List.of(), false, null));

        var aliased = run.apply("SELECT `email` AS contact, tenant AS t, id FROM members ORDER BY id");
        assertThat(aliased.rows().get(1)).containsExactly("s***@acme.example", "***", 2);
        assertThat(aliased.appliedMaskingPolicyIds()).containsExactly(policyId);

        for (String sql : List.of(
                "SELECT upper(email) FROM members",
                "SELECT concat(email, '') FROM members",
                "SELECT group_concat(email ORDER BY id SEPARATOR ',') FROM members",
                "SELECT x FROM (SELECT email AS x FROM members) d",
                "SELECT * FROM (SELECT upper(email) AS x FROM members) d",
                "SELECT 'n/a' AS label UNION ALL SELECT email FROM members",
                "WITH c(x) AS (SELECT email FROM members) SELECT x FROM c",
                "SELECT (SELECT max(email) FROM members)")) {
            var result = run.apply(sql);
            assertThat(result.rows()).as(sql).isNotEmpty();
            assertThat(result.rows()).as(sql).allSatisfy(row -> assertThat(row).allSatisfy(cell ->
                    assertThat(String.valueOf(cell).toLowerCase(java.util.Locale.ROOT))
                            .doesNotContain("brien").doesNotContain("sam@")));
            assertThat(result.appliedMaskingPolicyIds()).as(sql).contains(policyId);
        }

        var star = run.apply("SELECT * FROM members ORDER BY id");
        assertThat(star.columns()).extracting(ResultColumn::restricted)
                .containsExactly(false, true, true, false, false);
        assertThat(star.rows().getFirst().get(1)).isEqualTo("o***@acme.example");
        var clean = run.apply("SELECT id, season FROM members WHERE email LIKE 'sam%'");
        assertThat(clean.columns()).noneMatch(ResultColumn::restricted);
        assertThat(clean.rows()).hasSize(1);
    }

    @Test
    void selectMapsBlobToBase64AndJsonAsString() {
        var result = (SelectExecutionResult) executor.execute(new QueryExecutionRequest(
                datasource.getId(), "SELECT payload, photo, qty FROM rich",
                QueryType.SELECT, null, null));

        assertThat(result.rowCount()).isEqualTo(1);
        var row = result.rows().getFirst();
        assertThat(row.get(0).toString()).contains("\"k\":");
        assertThat((String) row.get(1)).startsWith("base64:");
        assertThat(row.get(2)).isEqualTo(42);
    }

    // ---- metadata statements (#1246) ------------------------------------------------------------

    @Test
    void everyMetadataStatementFormRunsAgainstMysql() throws Exception {
        seedCatalogue();
        for (var sql : List.of("SHOW TABLES", "SHOW FULL TABLES IN customer LIKE 'ord%'",
                "SHOW INDEX FROM customer.orders", "SHOW INDEXES FROM orders",
                "SHOW KEYS FROM orders FROM customer", "SHOW CREATE TABLE customer.orders",
                "SHOW COLUMNS FROM orders FROM customer", "SHOW FIELDS IN customer.orders",
                "SHOW FULL COLUMNS FROM orders LIKE 'c%'", "DESCRIBE customer.orders;", "desc orders")) {
            var result = (SelectExecutionResult) executor.execute(
                    read(sql).withTableAccessScope(TableAccessScope.unrestricted()));

            assertThat(result.rowCount()).as(sql).isPositive();
            assertThat(result.effectiveSql()).as(sql).isNull();
        }
    }

    @Test
    void describeReturnsTheCatalogueAsPlainUnmaskedText() throws Exception {
        seedCatalogue();
        // A mask matches by bare column label; here it would blank the Type and Key columns.
        var request = new QueryExecutionRequest(datasource.getId(), "DESCRIBE orders",
                QueryType.SELECT, null, null, List.of("api_keys.key", "users.type"), List.of(),
                List.of(), false, null);

        var result = (SelectExecutionResult) executor.execute(request);

        assertThat(result.columns()).extracting(ResultColumn::name)
                .containsExactly("Field", "Type", "Null", "Key", "Default", "Extra");
        assertThat(result.columns()).noneMatch(ResultColumn::restricted);
        var status = result.rows().stream().filter(row -> "status".equals(row.get(0))).findFirst()
                .orElseThrow();
        assertThat(status.get(1)).isEqualTo("enum('new','paid')");
        assertThat(status.get(3)).isEqualTo("MUL");
        assertThat(status.get(4)).isEqualTo("new");
    }

    @Test
    void identifiersKeepTheirCaseAndAreAlwaysQuoted() throws Exception {
        seedCatalogue();

        // Table names are case-sensitive on this server; lower-casing the name would miss it.
        var mixedCase = (SelectExecutionResult) executor.execute(read("DESCRIBE `Order-Items`"));
        assertThat(mixedCase.rows()).extracting(row -> row.get(0)).containsExactly("id", "order_id");

        // Written bare, a reserved word is a syntax error on the server; rendered, it is a name.
        var reserved = (SelectExecutionResult) executor.execute(read("SHOW CREATE TABLE select"));
        assertThat((String) reserved.rows().getFirst().get(1)).startsWith("CREATE TABLE `select`");
    }

    @Test
    void theLikePatternIsBoundAndNarrowsTheListing() throws Exception {
        seedCatalogue();

        var result = (SelectExecutionResult) executor.execute(read("SHOW TABLES LIKE 'ord%'")
                .withTableAccessScope(TableAccessScope.unrestricted()));

        assertThat(tableNames(result)).containsExactly("orders");
    }

    /** {@code _} is a wildcard in LIKE; escaped, it is a literal underscore — on the server too. */
    @Test
    void aLikePatternMayEscapeItsWildcards() throws Exception {
        seedCatalogue();

        var wildcard = (SelectExecutionResult) executor.execute(read("SHOW TABLES LIKE 'a_b'")
                .withTableAccessScope(TableAccessScope.unrestricted()));
        var escaped = (SelectExecutionResult) executor.execute(read("SHOW TABLES LIKE 'a\\_b'")
                .withTableAccessScope(TableAccessScope.unrestricted()));

        assertThat(tableNames(wildcard)).containsExactly("a_b", "axb");
        assertThat(tableNames(escaped)).containsExactly("a_b");
    }

    @Test
    void aListingWithoutAScopeIsRefused() throws Exception {
        seedCatalogue();

        assertThatThrownBy(() -> executor.execute(read("SHOW TABLES")))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void aRestrictedListingShowsOnlyWhatTheScopePermits() throws Exception {
        seedCatalogue();
        // customer.orders by its qualified name; rich by a bare entry, which resolves to the
        // connection's own database — the one listed here.
        var scope = new TableAccessScope(List.of(), List.of("customer.orders", "rich"), List.of(),
                List.of());

        var result = (SelectExecutionResult) executor.execute(read("SHOW TABLES")
                .withTableAccessScope(scope));

        assertThat(tableNames(result)).containsExactly("orders", "rich");
        assertThat(result.truncated()).isFalse();
    }

    @Test
    void aBareEntryDoesNotReachIntoAnotherDatabase() throws Exception {
        seedCatalogue();
        var scope = new TableAccessScope(List.of(), List.of("old_orders", "archive.old_invoices"),
                List.of(), List.of());

        var result = (SelectExecutionResult) executor.execute(read("SHOW TABLES FROM archive")
                .withTableAccessScope(scope));

        assertThat(tableNames(result)).containsExactly("old_invoices");
    }

    @Test
    void anAllowedSchemaListsItsTablesAndADenialHidesOne() throws Exception {
        seedCatalogue();
        var scope = new TableAccessScope(List.of("customer"), List.of(), List.of(),
                List.of("customer.salaries"));

        var customer = (SelectExecutionResult) executor.execute(read("SHOW FULL TABLES FROM customer")
                .withTableAccessScope(scope));
        var archive = (SelectExecutionResult) executor.execute(read("SHOW TABLES FROM archive")
                .withTableAccessScope(scope));

        assertThat(tableNames(customer)).contains("orders", "Order-Items", "rich", "rich_view")
                .doesNotContain("salaries");
        assertThat(tableNames(archive)).isEmpty();
    }

    /** The cap of one must not be spent on the tables sorting ahead of the only visible one. */
    @Test
    void theRowCapCountsVisibleTablesOnly() throws Exception {
        seedCatalogue();
        var scope = new TableAccessScope(List.of(), List.of("customer.salaries"), List.of(), List.of());
        var request = new QueryExecutionRequest(datasource.getId(), "SHOW TABLES", QueryType.SELECT,
                1, null).withTableAccessScope(scope);

        var result = (SelectExecutionResult) executor.execute(request);

        assertThat(tableNames(result)).containsExactly("salaries");
        assertThat(result.truncated()).isFalse();
    }

    @Test
    void anUnrestrictedListingStillHonoursTheRowCap() throws Exception {
        seedCatalogue();
        var request = new QueryExecutionRequest(datasource.getId(), "SHOW TABLES", QueryType.SELECT,
                2, null).withTableAccessScope(TableAccessScope.unrestricted());

        var result = (SelectExecutionResult) executor.execute(request);

        assertThat(result.rowCount()).isEqualTo(2);
        assertThat(result.truncated()).isTrue();
    }

    @Test
    void showCreateTableOnAViewReturnsItsDefinition() throws Exception {
        seedCatalogue();

        var result = (SelectExecutionResult) executor.execute(read("SHOW CREATE TABLE rich_view"));

        assertThat(result.columns()).extracting(ResultColumn::name).contains("View", "Create View");
    }

    @Test
    void aMissingTableSurfacesTheDatabaseError() throws Exception {
        seedCatalogue();

        assertThatThrownBy(() -> executor.execute(read("DESCRIBE no_such_table")))
                .isInstanceOf(QueryExecutionFailedException.class);
    }

    @Test
    void aMetadataStatementHasNoDryRun() {
        var result = executor.dryRun(read("SHOW CREATE TABLE rich"));

        assertThat(result.supported()).isFalse();
        assertThat(result.unsupportedReason()).contains("SHOW");
    }

    private QueryExecutionRequest read(String sql) {
        return new QueryExecutionRequest(datasource.getId(), sql, QueryType.SELECT, null, null);
    }

    private static List<Object> tableNames(SelectExecutionResult result) {
        return result.rows().stream().map(row -> row.get(0)).toList();
    }

    /** The application account owns only {@code customer}; a second database needs root. */
    private static void seedCatalogue() throws Exception {
        try (var connection = DriverManager.getConnection(customerDb.getJdbcUrl(), "root",
                customerDb.getPassword());
             var statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE IF NOT EXISTS archive");
            statement.execute("GRANT ALL ON archive.* TO 'customer_user'@'%'");
            statement.execute("DROP VIEW IF EXISTS customer.rich_view");
            statement.execute("DROP TABLE IF EXISTS customer.`Order-Items`, customer.orders, "
                    + "customer.salaries, customer.`select`, customer.a_b, customer.axb, "
                    + "archive.old_orders, archive.old_invoices");
            statement.execute("""
                    CREATE TABLE customer.orders (
                        id     INT PRIMARY KEY,
                        status ENUM('new','paid') NOT NULL DEFAULT 'new',
                        card   VARCHAR(32) COMMENT 'PAN',
                        KEY idx_status (status)
                    )""");
            statement.execute("""
                    CREATE TABLE customer.`Order-Items` (
                        id       INT PRIMARY KEY,
                        order_id INT NOT NULL,
                        CONSTRAINT fk_order FOREIGN KEY (order_id) REFERENCES customer.orders (id)
                    )""");
            statement.execute("CREATE TABLE customer.salaries (id INT PRIMARY KEY, amount DECIMAL(10,2))");
            statement.execute("CREATE TABLE customer.`select` (id INT PRIMARY KEY)");
            statement.execute("CREATE TABLE customer.a_b (id INT PRIMARY KEY)");
            statement.execute("CREATE TABLE customer.axb (id INT PRIMARY KEY)");
            statement.execute("CREATE TABLE archive.old_orders (id INT PRIMARY KEY)");
            statement.execute("CREATE TABLE archive.old_invoices (id INT PRIMARY KEY)");
            statement.execute("CREATE VIEW customer.rich_view AS SELECT qty FROM customer.rich");
        }
    }

    private DatasourceEntity saveDatasource() {
        var ds = new DatasourceEntity();
        ds.setId(UUID.randomUUID());
        ds.setOrganization(org);
        ds.setName("Customer-" + UUID.randomUUID());
        ds.setDbType(DbType.MYSQL);
        ds.setHost(customerDb.getHost());
        ds.setPort(customerDb.getMappedPort(3306));
        ds.setDatabaseName(customerDb.getDatabaseName());
        ds.setUsername(customerDb.getUsername());
        ds.setPasswordEncrypted(encryptionService.encrypt(customerDb.getPassword()));
        ds.setSslMode(SslMode.DISABLE);
        ds.setConnectionPoolSize(3);
        ds.setMaxRowsPerQuery(1000);
        ds.setRequireReviewReads(false);
        ds.setRequireReviewWrites(true);
        ds.setAiAnalysisEnabled(false);
        ds.setActive(true);
        return datasourceRepository.save(ds);
    }
}
