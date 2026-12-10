package com.bablsoft.accessflow.proxy.internal.dryrun;

import com.bablsoft.accessflow.core.api.QueryPlanNode;
import com.bablsoft.accessflow.core.api.QueryType;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Drives {@link MySqlDryRunPlanner} against a real MariaDB server (#1341): MariaDB's
 * {@code EXPLAIN FORMAT=JSON} differs in shape from MySQL's, and the mocked fixtures alone would
 * not notice the server changing it. No Spring context — the planner needs only a connection.
 */
class MySqlDryRunPlannerMariaDbIntegrationTest {

    @SuppressWarnings("resource")
    static final GenericContainer<?> MARIADB = new GenericContainer<>("mariadb:11.4")
            .withEnv("MARIADB_DATABASE", "customer")
            .withEnv("MARIADB_USER", "customer_user")
            .withEnv("MARIADB_PASSWORD", "customer-pw")
            .withEnv("MARIADB_ROOT_PASSWORD", "root-pw")
            .withExposedPorts(3306)
            .waitingFor(Wait.forLogMessage(".*port: 3306\\s+mariadb.org.*", 1));

    private final MySqlDryRunPlanner planner = new MySqlDryRunPlanner(JsonMapper.builder().build());
    private final Clock clock = Clock.systemUTC();

    @BeforeAll
    static void start() throws SQLException {
        MARIADB.start();
        try (var connection = connect(); var statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE customers (
                        id INT PRIMARY KEY, email VARCHAR(128) NOT NULL, region INT NOT NULL,
                        KEY idx_region (region))""");
            statement.execute("""
                    CREATE TABLE orders (
                        id INT NOT NULL, customer_id INT NOT NULL, placed DATE NOT NULL,
                        PRIMARY KEY (id, placed), KEY idx_customer (customer_id))
                    PARTITION BY RANGE (YEAR(placed)) (
                        PARTITION p2024 VALUES LESS THAN (2025),
                        PARTITION p2025 VALUES LESS THAN (2026))""");
            statement.execute("INSERT INTO customers VALUES (1, 'a@x.example', 1), (2, 'b@x.example', 2)");
            statement.execute("INSERT INTO orders VALUES (1, 1, '2024-03-01'), (2, 2, '2025-03-01')");
        }
    }

    @AfterAll
    static void stop() {
        MARIADB.stop();
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection("jdbc:mysql://" + MARIADB.getHost() + ":"
                + MARIADB.getMappedPort(3306) + "/customer?allowPublicKeyRetrieval=true&useSSL=false",
                "customer_user", "customer-pw");
    }

    private DryRunPlanRequest request(Connection connection, String sql) {
        return new DryRunPlanRequest(connection, sql, List.of(), QueryType.SELECT, "mariadb",
                Duration.ofSeconds(30), Set.of(), clock.instant(), clock);
    }

    @Test
    void joinWithSubqueryAndSortKeepsStructureIndexChoiceAndPartitions() throws SQLException {
        try (var connection = connect()) {
            var result = planner.plan(request(connection, """
                    SELECT c.email, o.id FROM customers c JOIN orders o ON o.customer_id = c.id
                    WHERE o.placed >= '2025-01-01'
                      AND c.region IN (SELECT region FROM customers WHERE id > 0)
                    ORDER BY c.email"""));

            assertThat(result.supported()).isTrue();
            assertThat(result.estimatedRows()).isNotNull();
            var nodes = flatten(result.plan()).toList();
            assertThat(nodes).extracting(QueryPlanNode::target).contains("c", "o");
            assertThat(result.plan().children()).noneMatch(node -> node.target() != null);
            var orders = nodes.stream().filter(node -> "o".equals(node.target())).findFirst()
                    .orElseThrow();
            assertThat(orders.attributes())
                    .containsKeys("access_type", "rows", "filtered")
                    .containsEntry("partitions", "p2025");
            assertThat(orders.attributes().get("possible_keys")).contains("idx_customer");

            assertThat(result.planTable().columns()).containsExactly("id", "select_type", "table",
                    "partitions", "type", "possible_keys", "key", "key_len", "ref", "rows",
                    "filtered", "Extra");
            assertThat(result.planTable().rows()).hasSizeGreaterThanOrEqualTo(2);
        }
    }

    private static Stream<QueryPlanNode> flatten(QueryPlanNode node) {
        return Stream.concat(Stream.of(node), node.children().stream()
                .flatMap(MySqlDryRunPlannerMariaDbIntegrationTest::flatten));
    }
}
