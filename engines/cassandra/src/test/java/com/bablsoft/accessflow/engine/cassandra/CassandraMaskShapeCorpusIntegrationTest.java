package com.bablsoft.accessflow.engine.cassandra;

import com.bablsoft.accessflow.core.api.ColumnMasker;
import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.QueryEngineContext;
import com.bablsoft.accessflow.core.api.QueryEngineExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryEngineSampleRequest;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SampleTableRequest;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.engine.cassandra.CassandraMaskShapeCorpusTest.Live;
import com.bablsoft.accessflow.engine.cassandra.CassandraMaskShapeCorpusTest.Shape;
import com.datastax.oss.driver.api.core.CqlSession;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.testcontainers.cassandra.CassandraContainer;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs the {@link CassandraMaskShapeCorpusTest} corpus through the real execution path against
 * {@code cassandra:5}, over one row whose masked columns hold known secrets. No cell of any result
 * may hold a secret raw, each select item comes back as its corpus entry pins it, and a statement
 * the server rejects is safe — and pinned as such.
 */
class CassandraMaskShapeCorpusIntegrationTest {

    private static final Logger log =
            LoggerFactory.getLogger(CassandraMaskShapeCorpusIntegrationTest.class);

    private static final String SSN = "123-45-6789";
    private static final String UDT_SECRET = "UDT-SECRET-1";
    private static final String MAP_SECRET = "MAP-SECRET-2";
    private static final List<String> SECRETS = List.of(SSN, UDT_SECRET, MAP_SECRET);
    private static final String ACCOUNT_SSN = "account-ssn-0000";
    private static final String PARTIAL = partial(SSN);
    private static final String PARTIAL_ACCOUNT = partial(ACCOUNT_SSN);

    /** Materialized views are off by default in {@code cassandra:5}; the fixture has one. */
    static final CassandraContainer CASSANDRA = new CassandraContainer("cassandra:5")
            .withCommand("bash", "-c", "sed -i 's/^materialized_views_enabled: false/"
                    + "materialized_views_enabled: true/' /etc/cassandra/cassandra.yaml"
                    + " && exec docker-entrypoint.sh cassandra -f");

    private static CassandraQueryEngine engine;
    private static DatasourceConnectionDescriptor descriptor;
    private static CqlSession admin;

    @BeforeAll
    static void startContainerAndEngine() throws InterruptedException {
        CASSANDRA.start();
        admin = CqlSession.builder()
                .addContactPoint(CASSANDRA.getContactPoint())
                .withLocalDatacenter(CASSANDRA.getLocalDatacenter())
                .build();
        admin.execute("CREATE KEYSPACE IF NOT EXISTS app WITH replication = "
                + "{'class':'SimpleStrategy','replication_factor':1}");
        admin.execute("CREATE TYPE IF NOT EXISTS app.profile_t (ssn text, city text)");
        admin.execute("CREATE TABLE IF NOT EXISTS app.users (tenant int, id int, name text, "
                + "ssn text, profile frozen<profile_t>, attrs map<text, text>, json text, "
                + "\"distinct\" text, PRIMARY KEY (tenant, id))");
        admin.execute("CREATE TABLE IF NOT EXISTS app.accounts (id int PRIMARY KEY, ssn text, "
                + "note text)");
        admin.execute("CREATE MATERIALIZED VIEW IF NOT EXISTS app.users_by_ssn AS "
                + "SELECT tenant, id, name, ssn FROM app.users WHERE ssn IS NOT NULL "
                + "AND tenant IS NOT NULL AND id IS NOT NULL PRIMARY KEY (ssn, tenant, id)");
        admin.execute("INSERT INTO app.users (tenant, id, name, ssn, profile, attrs, json, "
                + "\"distinct\") VALUES (1, 10, 'Ada', '" + SSN + "', {ssn: '" + UDT_SECRET
                + "', city: 'Paris'}, {'ssn': '" + MAP_SECRET + "', 'k': 'v'}, 'j', 'd')");
        admin.execute("INSERT INTO app.accounts (id, ssn, note) VALUES (1, '" + ACCOUNT_SSN
                + "', 'n')");
        awaitViewRow();
        engine = new CassandraQueryEngine();
        engine.initialize(new QueryEngineContext(
                TestMessages.keyEcho(), ciphertext -> ciphertext, Map.of(), Clock.systemUTC()));
        var contact = CASSANDRA.getContactPoint();
        descriptor = new DatasourceConnectionDescriptor(UUID.randomUUID(), UUID.randomUUID(),
                DbType.CASSANDRA, contact.getHostString(), contact.getPort(), "app", null, "",
                SslMode.DISABLE, 10, 1000, true, null, false, null, "cassandra", null, null, null,
                null, true, CASSANDRA.getLocalDatacenter());
    }

    @AfterAll
    static void stopEngineAndContainer() {
        if (engine != null) {
            engine.shutdown();
        }
        if (admin != null) {
            admin.close();
        }
        CASSANDRA.stop();
    }

    // ---- the corpus, live -----------------------------------------------------------------------

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("com.bablsoft.accessflow.engine.cassandra.CassandraMaskShapeCorpusTest#corpus")
    void noShapeReturnsAMaskedValueRaw(Shape shape) {
        SelectExecutionResult result;
        try {
            result = execute(shape.cql());
        } catch (QueryExecutionFailedException ex) {
            log.debug("{}: rejected ({})", shape.label(), ex.detail());
            assertThat(Live.SERVER_REJECTS).as("%s — %s", shape.cql(), ex.detail())
                    .isEqualTo(shape.live());
            return;
        }
        log.debug("{}: {}", shape.label(), result.rows());
        assertThat(Live.RUNS).as("%s returned %s", shape.cql(), result.rows())
                .isEqualTo(shape.live());
        assertThat(result.rows()).as(shape.cql()).isNotEmpty();
        for (var row : result.rows()) {
            for (var cell : row) {
                assertThat(String.valueOf(cell)).as(shape.cql()).doesNotContain(SECRETS);
            }
            assertMaskedAsPinned(shape, row);
        }
        if (shape.expect().contains("S")) {
            assertThat(result.appliedMaskingPolicyIds())
                    .containsExactly(CassandraMaskShapeCorpusTest.POLICY);
        }
    }

    /**
     * One cell per select item, masked as the corpus pins it — or every cell, where the result
     * does not line up with the select list.
     */
    private static void assertMaskedAsPinned(Shape shape, List<Object> row) {
        var expect = shape.expect();
        if (expect.equals(CassandraMaskShapeCorpusTest.NONE)) {
            return;
        }
        if (expect.equals(CassandraMaskShapeCorpusTest.ALL) || expect.length() != row.size()) {
            assertThat(row).as(shape.cql()).allMatch(
                    cell -> cell == null || ColumnMasker.FULL_MASK.equals(cell));
            return;
        }
        for (int i = 0; i < row.size(); i++) {
            var cell = row.get(i);
            switch (expect.charAt(i)) {
                case 'S' -> assertThat(cell).as(shape.cql()).isIn(PARTIAL, PARTIAL_ACCOUNT);
                // A null stays null: ttl() of a column written without one.
                case 'F' -> assertThat(cell).as(shape.cql()).isIn(ColumnMasker.FULL_MASK, null);
                default -> assertThat(cell).as(shape.cql()).isNotEqualTo(ColumnMasker.FULL_MASK);
            }
        }
    }

    // ---- the common shapes, exactly --------------------------------------------------------------

    @Test
    void aStatementThatReadsNoMaskedColumnComesBackRaw() {
        assertThat(execute("SELECT id, name FROM users").rows()).containsExactly(List.of(10, "Ada"));
        var other = execute("SELECT id, note FROM accounts");
        assertThat(other.rows()).containsExactly(List.of(1, "n"));
        assertThat(other.appliedMaskingPolicyIds()).isEmpty();
        assertThat(execute("SELECT count(*) FROM users").rows().get(0).get(0))
                .isNotEqualTo(ColumnMasker.FULL_MASK);
    }

    @Test
    void anAliasedColumnKeepsItsPolicyAndOnlyTheComputedColumnIsFullyMasked() {
        var result = execute("SELECT name, toJson(ssn) AS j, ssn AS x, id FROM users");
        assertThat(result.rows()).containsExactly(
                List.of("Ada", ColumnMasker.FULL_MASK, PARTIAL, 10));
        assertThat(result.columns()).extracting(column -> column.restricted())
                .containsExactly(false, true, true, false);
        assertThat(result.appliedMaskingPolicyIds())
                .containsExactly(CassandraMaskShapeCorpusTest.POLICY);
    }

    @Test
    void selectJsonComesBackAsOneFullyMaskedColumn() {
        var result = execute("SELECT JSON * FROM users");
        assertThat(result.columns()).extracting(column -> column.name()).containsExactly("[json]");
        assertThat(result.rows()).containsExactly(List.of(ColumnMasker.FULL_MASK));
        var unmasked = execute("SELECT JSON id, name FROM users");
        assertThat(unmasked.rows()).containsExactly(List.of("{\"id\": 10, \"name\": \"Ada\"}"));
    }

    /**
     * JSON mode over {@code -1} and {@code ssn}: the select list reads as two items, the result is
     * one column.
     */
    @Test
    void aResultThatDoesNotLineUpWithTheSelectListIsFullyMasked() {
        var result = execute("SELECT json - 1, ssn FROM users");
        assertThat(result.columns()).extracting(column -> column.name()).containsExactly("[json]");
        assertThat(result.rows()).containsExactly(List.of(ColumnMasker.FULL_MASK));
        assertThat(result.appliedMaskingPolicyIds())
                .containsExactly(CassandraMaskShapeCorpusTest.POLICY);
    }

    /** A mask on users.ssn already masked a returned column named ssn on any table; an alias keeps it. */
    @Test
    void anAliasDoesNotSlipTheMaskOnAnotherTableOrOnAView() {
        var account = execute("SELECT ssn AS x, toJson(ssn) AS j, note FROM accounts");
        assertThat(account.rows()).containsExactly(
                List.of(PARTIAL_ACCOUNT, ColumnMasker.FULL_MASK, "n"));
        assertThat(account.appliedMaskingPolicyIds())
                .containsExactly(CassandraMaskShapeCorpusTest.POLICY);
        var view = execute("SELECT ssn AS x, name FROM users_by_ssn");
        assertThat(view.rows()).containsExactly(List.of(PARTIAL, "Ada"));
    }

    @Test
    void selectJsonStarIsMaskedOnTheTableAndItsViewAndNowhereElse() {
        assertThat(execute("SELECT JSON * FROM users_by_ssn").rows())
                .containsExactly(List.of(ColumnMasker.FULL_MASK));
        var other = execute("SELECT JSON * FROM accounts");
        assertThat(other.rows()).hasSize(1);
        assertThat(String.valueOf(other.rows().get(0).get(0))).contains(ACCOUNT_SSN);
        assertThat(other.appliedMaskingPolicyIds()).isEmpty();
    }

    @Test
    void aStarIsMaskedByColumnName() {
        var result = execute("SELECT * FROM users");
        var names = result.columns().stream().map(column -> column.name()).toList();
        var row = result.rows().get(0);
        assertThat(row.get(names.indexOf("ssn"))).isEqualTo(PARTIAL);
        assertThat(row.get(names.indexOf("profile"))).isEqualTo(ColumnMasker.FULL_MASK);
        assertThat(row.get(names.indexOf("attrs"))).isEqualTo(ColumnMasker.FULL_MASK);
        assertThat(row.get(names.indexOf("name"))).isEqualTo("Ada");
    }

    @Test
    void sampleTableIsMasked() {
        var request = new SampleTableRequest(descriptor.id(), descriptor.databaseName(), "users",
                CassandraMaskShapeCorpusTest.RESTRICTED, CassandraMaskShapeCorpusTest.MASKS,
                List.of(), null, null);
        var result = (SelectExecutionResult) engine.sampleTable(new QueryEngineSampleRequest(
                request, descriptor, 100, Duration.ofSeconds(30)));
        assertThat(result.rows()).hasSize(1);
        assertThat(result.rows().get(0)).contains(PARTIAL, ColumnMasker.FULL_MASK)
                .noneMatch(cell -> SECRETS.stream().anyMatch(Objects.toString(cell)::contains));
    }

    private static String partial(String value) {
        return ColumnMasker.apply(MaskingStrategy.PARTIAL, value,
                CassandraMaskShapeCorpusTest.PARTIAL_PARAMS);
    }

    /** The view is filled behind the write to its base table. */
    private static void awaitViewRow() throws InterruptedException {
        for (int attempt = 0; attempt < 300; attempt++) {
            if (admin.execute("SELECT ssn FROM app.users_by_ssn").one() != null) {
                return;
            }
            Thread.sleep(100);
        }
        throw new IllegalStateException("the materialized view never received its row");
    }

    private static SelectExecutionResult execute(String cql) {
        var request = new QueryExecutionRequest(descriptor.id(), cql, QueryType.SELECT, null, null,
                CassandraMaskShapeCorpusTest.RESTRICTED, CassandraMaskShapeCorpusTest.MASKS,
                List.of(), false, List.of(cql));
        return (SelectExecutionResult) engine.execute(new QueryEngineExecutionRequest(request,
                descriptor, 1000, Duration.ofSeconds(30)));
    }
}
