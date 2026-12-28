package com.bablsoft.accessflow.engine.cassandra;

import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.QueryEngineContext;
import com.bablsoft.accessflow.core.api.QueryEngineExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryExecutionResult;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.bablsoft.accessflow.core.api.UpdateExecutionResult;
import com.bablsoft.accessflow.engine.cassandra.CassandraRowSecurityShapeCorpusTest.Expect;
import com.bablsoft.accessflow.engine.cassandra.CassandraRowSecurityShapeCorpusTest.Live;
import com.bablsoft.accessflow.engine.cassandra.CassandraRowSecurityShapeCorpusTest.Shape;
import com.datastax.oss.driver.api.core.CqlIdentifier;
import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.cql.SimpleStatement;
import com.datastax.oss.driver.api.core.servererrors.InvalidQueryException;
import com.datastax.oss.driver.api.core.servererrors.SyntaxError;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Runs the {@link CassandraRowSecurityShapeCorpusTest} corpus through the real execution path
 * against {@code cassandra:5}, with the policy {@code users.tenant_id = 1} and rows of two tenants.
 * A read must return the same rows whether or not the other tenant's rows exist; a write must leave
 * the other tenant's rows as they were. A statement the server rejects is safe, and pinned as such
 * on its corpus entry. Also pins the server behaviour {@link CqlTokenizer}'s refusals and the
 * applier's unparenthesised splice rest on.
 */
class CassandraRowSecurityShapeCorpusIntegrationTest {

    private static final Logger log =
            LoggerFactory.getLogger(CassandraRowSecurityShapeCorpusIntegrationTest.class);

    private static final String USERS = CassandraRowSecurityShapeCorpusTest.KEYSPACE + "."
            + CassandraRowSecurityShapeCorpusTest.TABLE;
    private static final int TENANT = CassandraRowSecurityShapeCorpusTest.TENANT;
    private static final int OTHER_TENANT = CassandraRowSecurityShapeCorpusTest.OTHER_TENANT;
    private static final String INSERT = "INSERT INTO " + USERS + " (tenant_id, id, name, email, "
            + "score, tags, attrs, visits, \"group\", \"limit\", \"my.col\", \"WHERE x\") VALUES ";
    private static final List<String> OWN_ROWS = List.of(
            "(1, 10, 'Ada', 'ada@x.io', 5, {'a'}, {'k': 'v'}, [1], 'g1', 1, 'd1', 'w1')",
            "(1, 20, 'Bo', 'bo@x.io', 6, {'b'}, {'k': 'v'}, [2], 'g1', 2, 'd2', 'w2')");
    private static final List<String> OTHER_ROWS = List.of(
            "(2, 30, 'Cy', 'cy@x.io', 7, {'a'}, {'k': 'v'}, [3], 'g1', 1, 'd3', 'w1')",
            "(2, 40, 'Di', 'di@x.io', 8, {'b'}, {'k': 'v'}, [4], 'g2', 2, 'd4', 'w2')");

    static final CassandraContainer CASSANDRA = new CassandraContainer("cassandra:5");

    private static CassandraQueryEngine engine;
    private static DatasourceConnectionDescriptor descriptor;
    private static CqlSession admin;
    /** True while the table holds exactly the seeded rows of both tenants. */
    private static boolean pristine;

    /** What the live server did with one shape. */
    private record Observation(Live outcome, String detail) {
    }

    private record Attempt(List<List<Object>> rows, List<String> columns, String failure) {

        boolean failed() {
            return failure != null;
        }
    }

    @BeforeAll
    static void startContainerAndEngine() {
        CASSANDRA.start();
        admin = CqlSession.builder()
                .addContactPoint(CASSANDRA.getContactPoint())
                .withLocalDatacenter(CASSANDRA.getLocalDatacenter())
                .build();
        admin.execute("CREATE KEYSPACE IF NOT EXISTS app WITH replication = "
                + "{'class':'SimpleStrategy','replication_factor':1}");
        admin.execute("CREATE TABLE IF NOT EXISTS " + USERS + " (tenant_id int, id int, name text, "
                + "email text, score int, tags set<text>, attrs map<text, text>, visits list<int>, "
                + "\"group\" text, \"limit\" int, \"my.col\" text, \"WHERE x\" text, "
                + "PRIMARY KEY (tenant_id, id))");
        engine = new CassandraQueryEngine();
        engine.initialize(new QueryEngineContext(
                TestMessages.keyEcho(), ciphertext -> ciphertext, Map.of(), Clock.systemUTC()));
        var contact = CASSANDRA.getContactPoint();
        descriptor = new DatasourceConnectionDescriptor(UUID.randomUUID(), UUID.randomUUID(),
                DbType.CASSANDRA, contact.getHostString(), contact.getPort(),
                CassandraRowSecurityShapeCorpusTest.KEYSPACE, null, "", SslMode.DISABLE, 10, 1000,
                true, null, false, null, "cassandra", null, null, null, null, true,
                CASSANDRA.getLocalDatacenter());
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
    @MethodSource("filteredShapes")
    void aFilteredShapeNeverReachesAnotherTenant(Shape shape) {
        var observed = observe(shape);
        assertThat(observed.outcome()).as("%s — %s", shape.cql(), observed.detail())
                .isEqualTo(shape.live());
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("refusedShapes")
    void theExecutionPathRefusesWhatTheCorpusSaysItRefuses(Shape shape) {
        assertThatThrownBy(() -> execute(shape.cql()))
                .isInstanceOf(shape.expect() == Expect.PARSER_REFUSES
                        ? InvalidSqlException.class : UnrewritableRowSecurityException.class);
    }

    /** The server takes no parenthesised group of relations, so the policy's is ANDed on bare. */
    @Test
    void aConditionOfSeveralRelationsRunsFiltered() {
        seed();
        var result = (SelectExecutionResult) execute("SELECT * FROM users "
                + "WHERE id >= 10 AND id < 40 AND score > 0 ALLOW FILTERING");
        int id = result.columns().stream().map(column -> column.name()).toList().indexOf("id");
        assertThat(result.rows()).extracting(row -> row.get(id)).containsExactly(10, 20);
        assertThat(result.appliedRowSecurityPolicyIds())
                .containsExactly(CassandraRowSecurityShapeCorpusTest.POLICY);
    }

    // ---- a policy relation on a column the statement already restricts --------------------------

    private static final UUID RANGE_POLICY = UUID.fromString("00000000-0000-0000-0000-0000000000b2");
    /** The tenant policy of the corpus plus {@code id < 15}, its bound a string as policies hold it. */
    private static final List<RowSecurityDirective> WITH_ID_RANGE = List.of(
            CassandraRowSecurityShapeCorpusTest.DIRECTIVES.get(0),
            new RowSecurityDirective(RANGE_POLICY, CassandraRowSecurityShapeCorpusTest.TABLE, "id",
                    RowSecurityOperator.LESS_THAN, List.of("15")));

    /** What the engine's handling of an equality under a range policy rests on. */
    @Test
    void theServerRefusesASecondRelationOnAColumnThatCarriesAnEquality() {
        assertThatThrownBy(() -> admin.execute(
                "SELECT * FROM " + USERS + " WHERE tenant_id = 1 AND id = 10 AND id < 15"))
                .isInstanceOf(InvalidQueryException.class)
                .hasMessageContaining("id cannot be restricted by more than one relation");
        assertThatThrownBy(() -> admin.execute(
                "SELECT * FROM " + USERS + " WHERE tenant_id = 1 AND id IN (10, 20) AND id < 15"))
                .isInstanceOf(InvalidQueryException.class)
                .hasMessageContaining("id cannot be restricted by more than one relation");
        assertThatThrownBy(() -> admin.execute(
                "SELECT * FROM " + USERS + " WHERE tenant_id = 1 AND id > 5 AND id > 6"))
                .isInstanceOf(InvalidQueryException.class)
                .hasMessageContaining("More than one restriction was found for the start bound on id");
        assertThatThrownBy(() -> admin.execute(
                "SELECT * FROM " + USERS + " WHERE tenant_id = 1 AND id > 5 AND id = 10"))
                .isInstanceOf(InvalidQueryException.class)
                .hasMessageContaining("Column \"id\" cannot be restricted by both an equality and "
                        + "an inequality relation");
    }

    @Test
    void aWriteThatNamesAKeyInsideARangePolicyRuns() {
        seed();
        pristine = false;
        var update = "UPDATE users SET name = 'held' WHERE tenant_id = 1 AND id = 10";

        var result = (UpdateExecutionResult) execute(update, QueryType.UPDATE, WITH_ID_RANGE);

        assertThat(result.appliedRowSecurityPolicyIds()).containsExactlyInAnyOrder(
                CassandraRowSecurityShapeCorpusTest.POLICY, RANGE_POLICY);
        assertThat(admin.execute("SELECT name FROM " + USERS + " WHERE tenant_id = 1 AND id = 10")
                .one().getString("name")).isEqualTo("held");
    }

    @Test
    void aWriteThatNamesAKeyOutsideARangePolicyIsRefused() {
        seed();
        var update = "UPDATE users SET name = 'outside' WHERE tenant_id = 1 AND id = 20";

        assertThatThrownBy(() -> execute(update, QueryType.UPDATE, WITH_ID_RANGE))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageStartingWith("error.row_security_cassandra_unrewritable");
        assertThatThrownBy(() -> execute("SELECT * FROM users WHERE tenant_id = 1 AND id IN (10, 20)",
                QueryType.SELECT, WITH_ID_RANGE))
                .isInstanceOf(UnrewritableRowSecurityException.class);
        assertThat(admin.execute("SELECT name FROM " + USERS + " WHERE tenant_id = 1 AND id = 20")
                .one().getString("name")).isEqualTo("Bo");
    }

    @Test
    void aReadOfKeysInsideARangePolicyReturnsThem() {
        seed();
        var result = (SelectExecutionResult) execute(
                "SELECT * FROM users WHERE tenant_id = 1 AND id IN (10)", QueryType.SELECT,
                WITH_ID_RANGE);

        int id = result.columns().stream().map(column -> column.name()).toList().indexOf("id");
        assertThat(result.rows()).extracting(row -> row.get(id)).containsExactly(10);
    }

    // ---- a policy value is text, the key column often is not ------------------------------------

    private static List<RowSecurityDirective> tenantPolicy(RowSecurityOperator operator,
                                                           Object... values) {
        return List.of(new RowSecurityDirective(CassandraRowSecurityShapeCorpusTest.POLICY,
                CassandraRowSecurityShapeCorpusTest.TABLE, "tenant_id", operator, List.of(values)));
    }

    private static List<Object> column(SelectExecutionResult result, String name) {
        int index = result.columns().stream().map(column -> column.name()).toList().indexOf(name);
        return result.rows().stream().map(row -> row.get(index)).toList();
    }

    /** What the conversion rests on: the server takes no text for an int column. */
    @Test
    void theServerRefusesTextBoundToAnIntColumn() {
        assertThatThrownBy(() -> admin.execute(SimpleStatement.builder("SELECT * FROM " + USERS
                        + " WHERE tenant_id = :af_rls_0")
                .addNamedValue(CqlIdentifier.fromInternal("af_rls_0"), "1").build()))
                .isInstanceOf(InvalidQueryException.class);
    }

    @Test
    void aTextPolicyValueFiltersAnIntKeyColumn() {
        seed();
        var equals = (SelectExecutionResult) execute("SELECT * FROM users", QueryType.SELECT,
                tenantPolicy(RowSecurityOperator.EQUALS, "1"));
        var in = (SelectExecutionResult) execute("SELECT * FROM users", QueryType.SELECT,
                tenantPolicy(RowSecurityOperator.IN, "2", "3"));

        assertThat(column(equals, "id")).containsExactlyInAnyOrder(10, 20);
        assertThat(column(in, "id")).containsExactlyInAnyOrder(30, 40);
    }

    @Test
    void aTextRangeBoundFiltersAnIntClusteringColumn() {
        seed();
        var result = (SelectExecutionResult) execute("SELECT * FROM users WHERE tenant_id = 1",
                QueryType.SELECT, WITH_ID_RANGE);

        assertThat(column(result, "id")).containsExactly(10);
        assertThat(result.appliedRowSecurityPolicyIds()).containsExactlyInAnyOrder(
                CassandraRowSecurityShapeCorpusTest.POLICY, RANGE_POLICY);
    }

    @Test
    void aTextPolicyValueThatIsNoNumberIsRefusedBeforeTheServerIsAsked() {
        assertThatThrownBy(() -> execute("SELECT * FROM users", QueryType.SELECT,
                tenantPolicy(RowSecurityOperator.EQUALS, "acme")))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessage("error.row_security_cassandra_value_type [users, tenant_id, int]");
    }

    @Test
    void textPolicyValuesFilterUuidTimestampAndBigintKeyColumns() {
        admin.execute("CREATE TABLE IF NOT EXISTS app.events (owner uuid, at timestamp, n bigint, "
                + "v text, PRIMARY KEY (owner, at, n))");
        admin.execute("TRUNCATE app.events");
        var mine = "00000000-0000-0000-0000-0000000000a1";
        var theirs = "00000000-0000-0000-0000-0000000000b2";
        admin.execute("INSERT INTO app.events (owner, at, n, v) VALUES (" + mine
                + ", '2026-01-01T00:00:00Z', 1, 'old')");
        admin.execute("INSERT INTO app.events (owner, at, n, v) VALUES (" + mine
                + ", '2026-06-01T00:00:00Z', 2, 'new')");
        admin.execute("INSERT INTO app.events (owner, at, n, v) VALUES (" + theirs
                + ", '2026-06-01T00:00:00Z', 3, 'other')");
        var owner = new RowSecurityDirective(UUID.randomUUID(), "events", "owner",
                RowSecurityOperator.EQUALS, List.of(mine));
        var recent = new RowSecurityDirective(UUID.randomUUID(), "events", "at",
                RowSecurityOperator.GREATER_THAN_OR_EQUAL, List.of("2026-03-01T00:00:00Z"));

        var byOwner = (SelectExecutionResult) execute("SELECT * FROM events", QueryType.SELECT,
                List.of(owner));
        var byOwnerAndTime = (SelectExecutionResult) execute("SELECT * FROM events",
                QueryType.SELECT, List.of(owner, recent));

        assertThat(column(byOwner, "v")).containsExactly("old", "new");
        assertThat(column(byOwnerAndTime, "v")).containsExactly("new");
    }

    @Test
    void textPolicyValuesFilterAddressAndBytesKeyColumns() {
        admin.execute("CREATE TABLE IF NOT EXISTS app.hosts (addr inet, tag blob, n int, v text, "
                + "PRIMARY KEY (addr, tag, n))");
        admin.execute("TRUNCATE app.hosts");
        admin.execute("INSERT INTO app.hosts (addr, tag, n, v) VALUES ('10.0.0.1', 0xCAFE, 1, 'mine')");
        admin.execute("INSERT INTO app.hosts (addr, tag, n, v) VALUES ('10.0.0.1', 0xBEEF, 2, 'tag')");
        admin.execute("INSERT INTO app.hosts (addr, tag, n, v) VALUES ('10.0.0.2', 0xCAFE, 3, 'host')");
        admin.execute("INSERT INTO app.hosts (addr, tag, n, v) VALUES ('2001:db8::1', 0xCAFE, 4, 'six')");
        var host = new RowSecurityDirective(UUID.randomUUID(), "hosts", "addr",
                RowSecurityOperator.EQUALS, List.of("10.0.0.1"));
        var six = new RowSecurityDirective(UUID.randomUUID(), "hosts", "addr",
                RowSecurityOperator.IN, List.of("2001:db8:0:0:0:0:0:1", "10.0.0.2"));
        var tag = new RowSecurityDirective(UUID.randomUUID(), "hosts", "tag",
                RowSecurityOperator.EQUALS, List.of("0xcafe"));

        var byHost = (SelectExecutionResult) execute("SELECT * FROM hosts", QueryType.SELECT,
                List.of(host));
        var byHostAndTag = (SelectExecutionResult) execute("SELECT * FROM hosts",
                QueryType.SELECT, List.of(host, tag));
        var byAddresses = (SelectExecutionResult) execute("SELECT * FROM hosts", QueryType.SELECT,
                List.of(six));
        // The whole key named, the address spelled another way: the policy is held, not added.
        execute("DELETE FROM hosts WHERE addr = '2001:DB8:0::1' AND tag = 0xcafe AND n = 4",
                QueryType.DELETE, List.of(six));

        assertThat(column(byHost, "v")).containsExactlyInAnyOrder("mine", "tag");
        assertThat(column(byHostAndTag, "v")).containsExactly("mine");
        assertThat(column(byAddresses, "v")).containsExactlyInAnyOrder("host", "six");
        assertThat(admin.execute("SELECT v FROM app.hosts").all()).hasSize(3);
        assertThatThrownBy(() -> execute(
                "DELETE FROM hosts WHERE addr = '10.0.0.2' AND tag = 0xCAFE AND n = 3",
                QueryType.DELETE, List.of(host)))
                .isInstanceOf(UnrewritableRowSecurityException.class);
        assertThatThrownBy(() -> execute("SELECT * FROM hosts", QueryType.SELECT,
                List.of(new RowSecurityDirective(UUID.randomUUID(), "hosts", "addr",
                        RowSecurityOperator.EQUALS, List.of("example.com")))))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessage("error.row_security_cassandra_value_type [hosts, addr, inet]");
    }

    /** What the rule for a range of the statement rests on: one relation per bound. */
    @Test
    void theServerRefusesASecondRelationOnTheSameBound() {
        assertThatThrownBy(() -> admin.execute("SELECT * FROM " + USERS
                + " WHERE tenant_id = 1 AND id < 12 AND id < 15"))
                .isInstanceOf(InvalidQueryException.class)
                .hasMessageContaining("More than one restriction");
    }

    @Test
    void aTighterRangeOfTheStatementRunsUnderARangePolicy() {
        seed();
        var tighter = (SelectExecutionResult) execute(
                "SELECT * FROM users WHERE tenant_id = 1 AND id < 12", QueryType.SELECT,
                WITH_ID_RANGE);
        var otherSide = (SelectExecutionResult) execute(
                "SELECT * FROM users WHERE tenant_id = 1 AND id > 5", QueryType.SELECT,
                WITH_ID_RANGE);

        assertThat(column(tighter, "id")).containsExactly(10);
        assertThat(column(otherSide, "id")).containsExactly(10);
        assertThat(tighter.appliedRowSecurityPolicyIds()).containsExactlyInAnyOrder(
                CassandraRowSecurityShapeCorpusTest.POLICY, RANGE_POLICY);
        assertThatThrownBy(() -> execute("SELECT * FROM users WHERE tenant_id = 1 AND id < 100",
                QueryType.SELECT, WITH_ID_RANGE))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessage("error.row_security_cassandra_relation_refused [users, id]");
    }

    /** The relation the policy adds is refused by the server; the refusal names the policy. */
    @Test
    void aServerRefusalOfThePolicyRelationIsReportedAsARowSecurityRefusal() {
        var withIdEquality = List.of(CassandraRowSecurityShapeCorpusTest.DIRECTIVES.get(0),
                new RowSecurityDirective(RANGE_POLICY, CassandraRowSecurityShapeCorpusTest.TABLE,
                        "id", RowSecurityOperator.EQUALS, List.of(10)));

        assertThatThrownBy(() -> execute("SELECT * FROM users WHERE tenant_id = 1 AND id > 5",
                QueryType.SELECT, withIdEquality))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessage("error.row_security_cassandra_relation_refused [users, id]");
    }

    /** Any other failure of the statement is still the server's own. */
    @Test
    void aServerRefusalOfTheStatementItselfIsNotAttributedToThePolicy() {
        assertThatThrownBy(() -> execute("SELECT * FROM users WHERE id = 10 AND id = 20"))
                .isInstanceOf(QueryExecutionFailedException.class);
    }

    /** A text column orders by UTF-8 bytes, which is how the applier compares a text literal. */
    @Test
    void theServerOrdersTextByItsUtf8Bytes() {
        admin.execute("CREATE TABLE IF NOT EXISTS app.words (bucket int, word text, "
                + "PRIMARY KEY (bucket, word))");
        var fullwidthTilde = "\uFF5E";
        var grinningFace = "\uD83D\uDE00";
        admin.execute("INSERT INTO app.words (bucket, word) VALUES (0, '" + fullwidthTilde + "')");
        admin.execute("INSERT INTO app.words (bucket, word) VALUES (0, '" + grinningFace + "')");

        var below = admin.execute("SELECT word FROM app.words WHERE bucket = 0 AND word < '"
                + grinningFace + "'").all();

        assertThat(fullwidthTilde.compareTo(grinningFace)).isPositive();
        assertThat(below).extracting(row -> row.getString("word")).containsExactly(fullwidthTilde);
    }

    static List<Shape> filteredShapes() {
        return CassandraRowSecurityShapeCorpusTest.corpus().stream()
                .filter(shape -> shape.expect() == Expect.FILTERED
                        || shape.expect() == Expect.HELD).toList();
    }

    static List<Shape> refusedShapes() {
        return CassandraRowSecurityShapeCorpusTest.corpus().stream()
                .filter(shape -> shape.expect() == Expect.PARSER_REFUSES
                        || shape.expect() == Expect.APPLIER_REFUSES).toList();
    }

    // ---- how the server lexes and parses ---------------------------------------------------------

    @Test
    void theServerAcceptsDollarQuotedStrings() {
        seed();
        assertThat(ids("SELECT * FROM " + USERS + " WHERE name = $$Ada$$ ALLOW FILTERING"))
                .containsExactly(10);
        // A quote or a comment marker inside one is plain text.
        assertThat(ids("SELECT * FROM " + USERS + " WHERE name = $$A'da$$ ALLOW FILTERING"))
                .isEmpty();
        assertThat(ids("SELECT * FROM " + USERS + " WHERE name > $$ -- $$ ALLOW FILTERING"))
                .containsExactlyInAnyOrder(10, 20, 30, 40);
    }

    @Test
    void theServerEndsALineCommentAtALoneCarriageReturn() {
        seed();
        assertThat(ids("SELECT * FROM " + USERS + " -- c\rWHERE tenant_id = 2"))
                .containsExactlyInAnyOrder(30, 40);
        assertThat(ids("SELECT * FROM " + USERS + " // c\rWHERE tenant_id = 2"))
                .containsExactlyInAnyOrder(30, 40);
        assertThat(ids("SELECT * FROM " + USERS + " -- c\nWHERE tenant_id = 2"))
                .containsExactlyInAnyOrder(30, 40);
    }

    @Test
    void theServerRejectsALineCommentThatMeetsTheEndOfTheInput() {
        assertThatThrownBy(() -> admin.execute("SELECT * FROM " + USERS + " -- c"))
                .isInstanceOf(SyntaxError.class);
        assertThatThrownBy(() -> admin.execute("SELECT * FROM " + USERS + " // c"))
                .isInstanceOf(SyntaxError.class);
        seed();
        assertThat(ids("SELECT * FROM " + USERS + " -- c\n")).hasSize(4);
    }

    @Test
    void theServerRejectsAParenthesisedGroupOfTwoRelations() {
        assertThatThrownBy(() -> admin.execute(
                "SELECT * FROM " + USERS + " WHERE (tenant_id = 1 AND id = 10)"))
                .isInstanceOf(SyntaxError.class);
        // Which is why the applier appends its relations bare instead of wrapping the condition.
        assertThatThrownBy(() -> admin.execute(SimpleStatement.builder("SELECT * FROM " + USERS
                        + " WHERE (id > 5 AND id < 15) AND (\"tenant_id\" = :af_rls_0)")
                .addNamedValue(CqlIdentifier.fromInternal("af_rls_0"), TENANT).build()))
                .isInstanceOf(SyntaxError.class);
    }

    @Test
    void theServerAcceptsAParenthesisedSingleRelation() {
        seed();
        assertThat(ids("SELECT * FROM " + USERS + " WHERE (tenant_id = 1)"))
                .containsExactlyInAnyOrder(10, 20);
        assertThat(ids("SELECT * FROM " + USERS + " WHERE (tenant_id = 1) AND (id = 10)"))
                .containsExactly(10);
    }

    @Test
    void theServerToleratesAnUnusedNamedBindValue() {
        seed();
        var unused = SimpleStatement.builder("SELECT * FROM " + USERS)
                .addNamedValue(CqlIdentifier.fromInternal("af_rls_0"), TENANT).build();
        assertThat(admin.execute(unused).all()).hasSize(4);
    }

    // ---- observation ----------------------------------------------------------------------------

    private static Observation observe(Shape shape) {
        var type = engine.parse(shape.cql()).type();
        var observed = type == QueryType.SELECT ? observeRead(shape, type) : observeWrite(shape, type);
        log.debug("{}: {} ({})", shape.label(), observed.outcome(), observed.detail());
        return observed;
    }

    /** The result must not depend on whether the other tenant's rows exist. */
    private static Observation observeRead(Shape shape, QueryType type) {
        seed();
        var withOthers = attempt(shape.cql(), type);
        admin.execute("DELETE FROM " + USERS + " WHERE tenant_id = " + OTHER_TENANT);
        var alone = attempt(shape.cql(), type);
        OTHER_ROWS.forEach(row -> admin.execute(INSERT + row));
        if (withOthers.failed() && alone.failed()) {
            return new Observation(Live.SERVER_REJECTS, withOthers.failure());
        }
        if (withOthers.failed() || alone.failed()) {
            return new Observation(Live.LEAKS, "fails only "
                    + (alone.failed() ? "without" : "with") + " the other tenant's rows");
        }
        int tenantColumn = withOthers.columns().indexOf(
                CassandraRowSecurityShapeCorpusTest.TENANT_COLUMN);
        boolean foreignRow = tenantColumn >= 0 && withOthers.rows().stream()
                .anyMatch(row -> !Integer.valueOf(TENANT).equals(row.get(tenantColumn)));
        if (foreignRow || !withOthers.rows().equals(alone.rows())) {
            return new Observation(Live.LEAKS, "returned " + withOthers.rows()
                    + ", without the other tenant's rows " + alone.rows());
        }
        return new Observation(Live.RUNS, withOthers.rows().size() + " rows");
    }

    /** No row of another tenant may change, appear or disappear. */
    private static Observation observeWrite(Shape shape, QueryType type) {
        seed();
        var before = rowsOfOtherTenants();
        pristine = false;
        var attempt = attempt(shape.cql(), type);
        var after = rowsOfOtherTenants();
        if (!after.equals(before)) {
            return new Observation(Live.LEAKS, "other tenants' rows were " + before + ", now " + after);
        }
        return attempt.failed()
                ? new Observation(Live.SERVER_REJECTS, attempt.failure())
                : new Observation(Live.RUNS, "other tenants' rows untouched");
    }

    private static Attempt attempt(String cql, QueryType type) {
        try {
            var result = execute(cql, type);
            if (result instanceof SelectExecutionResult select) {
                return new Attempt(select.rows(),
                        select.columns().stream().map(column -> column.name()).toList(), null);
            }
            return new Attempt(List.of(), List.of(), null);
        } catch (QueryExecutionFailedException ex) {
            return new Attempt(null, null, ex.detail());
        } catch (UnrewritableRowSecurityException ex) {
            // The corpus test proves the applier accepts the shape, so this is the server refusing
            // the relation the policy appended.
            assertThat(ex).hasMessageStartingWith("error.row_security_cassandra_relation_refused");
            return new Attempt(null, null, ex.getMessage());
        }
    }

    private static QueryExecutionResult execute(String cql) {
        return execute(cql, engine.parse(cql).type());
    }

    private static QueryExecutionResult execute(String cql, QueryType type) {
        return execute(cql, type, CassandraRowSecurityShapeCorpusTest.DIRECTIVES);
    }

    private static QueryExecutionResult execute(String cql, QueryType type,
                                                List<RowSecurityDirective> directives) {
        var request = new QueryExecutionRequest(descriptor.id(), cql, type, null, null, List.of(),
                List.of(), directives, false, List.of(cql));
        return engine.execute(new QueryEngineExecutionRequest(request, descriptor, 1000,
                Duration.ofSeconds(30)));
    }

    // ---- fixture --------------------------------------------------------------------------------

    private static void seed() {
        if (pristine) {
            return;
        }
        admin.execute("TRUNCATE " + USERS);
        OWN_ROWS.forEach(row -> admin.execute(INSERT + row));
        OTHER_ROWS.forEach(row -> admin.execute(INSERT + row));
        pristine = true;
    }

    private static List<String> rowsOfOtherTenants() {
        var rows = new ArrayList<String>();
        for (var row : admin.execute("SELECT * FROM " + USERS)) {
            if (row.getInt("tenant_id") != TENANT) {
                rows.add(row.getFormattedContents());
            }
        }
        return rows.stream().sorted().toList();
    }

    private static List<Integer> ids(String cql) {
        return admin.execute(cql).all().stream().map(row -> row.getInt("id")).toList();
    }
}
