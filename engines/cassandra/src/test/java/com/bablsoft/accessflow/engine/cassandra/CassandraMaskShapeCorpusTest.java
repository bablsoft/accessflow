package com.bablsoft.accessflow.engine.cassandra;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A corpus of {@code SELECT} shapes over a table with masked columns, run through the same parse →
 * {@link CassandraMaskScan} sequence as {@link CassandraQueryExecutor}. Every shape is pinned to
 * what the scan decides for each select item: untouched, the policy's own strategy, or
 * {@code ***} — or the whole result, or nothing at all.
 *
 * <p>The fixture masks {@code users.ssn} with a PARTIAL policy and restricts {@code users.profile}
 * (a UDT) and {@code users.attrs} (a map). {@code accounts} carries no mask of its own, but an item
 * that names {@code ssn} is masked there too, as a returned column of that name always was;
 * {@code users_by_ssn} is a materialized view of {@code users}. The same corpus runs
 * against {@code cassandra:5} in {@code CassandraMaskShapeCorpusIntegrationTest}, where no cell of
 * any result may hold a masked value raw; {@link Live} pins what the server did with each shape.
 */
class CassandraMaskShapeCorpusTest {

    static final UUID POLICY = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
    static final Map<String, String> PARTIAL_PARAMS = Map.of("visible_suffix", "4");
    static final List<ColumnMaskDirective> MASKS = List.of(new ColumnMaskDirective(
            "app.users.ssn", MaskingStrategy.PARTIAL, PARTIAL_PARAMS, POLICY));
    static final List<String> RESTRICTED = List.of("users.profile", "users.attrs");

    /** The scan decides nothing: the statement reads no masked column by a name of its own. */
    static final String NONE = "-";
    /** Every output column is {@code ***}. */
    static final String ALL = "ALL";

    private static final CqlQueryParser PARSER = new CqlQueryParser(TestMessages.keyEcho());

    /** What {@code cassandra:5} did with the shape. */
    enum Live { RUNS, SERVER_REJECTS }

    /**
     * @param expect {@link #NONE}, {@link #ALL}, or one character per select item: {@code .}
     *               untouched, {@code S} the policy's strategy, {@code F} {@code ***}
     */
    record Shape(String label, String cql, String expect, Live live) {

        @Override
        public String toString() {
            return label;
        }
    }

    // ---- the tests ------------------------------------------------------------------------------

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("corpus")
    void aShapeIsMaskedAsPinned(Shape shape) {
        assertThat(verdict(shape.cql())).as(shape.cql()).isEqualTo(shape.expect());
    }

    @Test
    void theCorpusHoldsDistinctShapes() {
        assertThat(corpus()).extracting(Shape::label).doesNotHaveDuplicates();
        assertThat(corpus()).extracting(Shape::cql).doesNotHaveDuplicates();
        assertThat(corpus()).hasSizeGreaterThanOrEqualTo(60);
    }

    static String verdict(String cql) {
        var plan = CassandraMaskScan.scan(PARSER.parseStatement(cql), RESTRICTED, MASKS);
        if (plan.isNone()) {
            return NONE;
        }
        if (plan.maskAll()) {
            return ALL;
        }
        var verdict = new StringBuilder();
        for (var slot : plan.slots()) {
            verdict.append(slot == null ? '.' : slot.strategy() == MaskingStrategy.FULL ? 'F' : 'S');
        }
        return verdict.toString();
    }

    // ---- the corpus -----------------------------------------------------------------------------

    static List<Shape> corpus() {
        var shapes = new ArrayList<Shape>();
        shapes.addAll(plainColumns());
        shapes.addAll(computedValues());
        shapes.addAll(jsonAndDistinct());
        shapes.addAll(clausesBehindTheSelectList());
        shapes.addAll(commentsAndLiterals());
        shapes.addAll(wholeResult());
        return shapes;
    }

    private static List<Shape> plainColumns() {
        return List.of(
                runs("two columns", "SELECT id, ssn FROM users", ".S"),
                runs("star", "SELECT * FROM users", NONE),
                runs("no masked column", "SELECT id, name FROM users", NONE),
                runs("alias", "SELECT ssn AS x FROM users", "S"),
                runs("alias named like another column", "SELECT ssn AS name FROM users", "S"),
                runs("quoted column", "SELECT \"ssn\" FROM users", "S"),
                runs("quoted alias", "SELECT ssn AS \"X y\" FROM users", "S"),
                runs("alias beside plain columns", "SELECT id, ssn AS x, name FROM users", ".S."),
                runs("the column twice", "SELECT ssn, ssn AS again FROM users", "SS"),
                runs("lower-case keywords, upper-case names", "select SSN as X from USERS", "S"),
                runs("keyspace-qualified table", "SELECT ssn AS x FROM app.users", "S"),
                runs("quoted table", "SELECT ssn AS x FROM \"users\"", "S"),
                runs("restricted column", "SELECT profile FROM users", "F"),
                runs("restricted column, aliased", "SELECT attrs AS a FROM users", "F"),
                runs("an unmasked column under a masked name", "SELECT name AS ssn FROM users",
                        NONE),
                runs("another table, the column named", "SELECT ssn AS x FROM accounts", "S"),
                runs("another table, the column computed", "SELECT toJson(ssn) FROM accounts", "F"),
                runs("another table", "SELECT id, note FROM accounts", NONE),
                runs("a view of the table", "SELECT ssn AS x FROM users_by_ssn", "S"),
                runs("a view of the table, computed",
                        "SELECT name, toJson(ssn) AS j FROM users_by_ssn", ".F"),
                runs("a view of the table, star", "SELECT * FROM users_by_ssn", NONE));
    }

    private static List<Shape> computedValues() {
        return List.of(
                runs("computed between plain columns",
                        "SELECT id, toJson(ssn) AS j, name FROM users", ".F."),
                runs("cast", "SELECT CAST(ssn AS text) FROM users", "F"),
                runs("cast under the column's own name",
                        "SELECT CAST(ssn AS text) AS ssn FROM users", "F"),
                runs("toJson", "SELECT toJson(ssn) FROM users", "F"),
                runs("to_json", "SELECT to_json(ssn) FROM users", "F"),
                runs("system-qualified function", "SELECT system.to_json(ssn) FROM users", "F"),
                runs("blob round trip", "SELECT blobAsText(textAsBlob(ssn)) FROM users", "F"),
                runs("blob round trip, 5.0 names",
                        "SELECT blob_as_text(text_as_blob(ssn)) FROM users", "F"),
                runs("blob", "SELECT text_as_blob(ssn) AS b FROM users", "F"),
                runs("min", "SELECT min(ssn) FROM users", "F"),
                runs("max, aliased", "SELECT max(ssn) AS m FROM users", "F"),
                runs("count of the column", "SELECT count(ssn) FROM users", "F"),
                runs("writetime", "SELECT writetime(ssn) FROM users", "F"),
                runs("ttl", "SELECT ttl(ssn) AS t FROM users", "F"),
                runs("mask function", "SELECT mask_inner(ssn, 1, 1) FROM users", "F"),
                rejected("user-defined function", "SELECT app.reveal(ssn) FROM users", "F"),
                rejected("a function named like the column", "SELECT ssn(id) FROM users", NONE),
                runs("UDT field", "SELECT profile.ssn FROM users", "F"),
                runs("UDT field, aliased", "SELECT profile.city AS c FROM users", "F"),
                runs("map element", "SELECT attrs['ssn'] FROM users", "F"),
                runs("map slice", "SELECT attrs['a'..'z'] FROM users", "F"),
                runs("collection function", "SELECT map_values(attrs) FROM users", "F"),
                rejected("parenthesised", "SELECT (ssn) FROM users", "F"),
                runs("type hint", "SELECT (text) ssn FROM users", "F"),
                runs("tuple", "SELECT (id, ssn) FROM users", "F"),
                runs("list literal", "SELECT [ssn, name] FROM users", "F"),
                runs("set literal", "SELECT {ssn} FROM users", "F"),
                rejected("map literal", "SELECT {name: ssn} FROM users", "F"),
                runs("arithmetic beside the column", "SELECT id + 1, ssn FROM users", ".S"),
                rejected("negation beside the column", "SELECT -id, ssn FROM users", ".S"),
                runs("function over another column", "SELECT token(tenant), ssn FROM users", ".S"),
                runs("count of rows", "SELECT count(*) FROM users", NONE),
                runs("count of a literal", "SELECT count(1) FROM users", NONE));
    }

    private static List<Shape> jsonAndDistinct() {
        return List.of(
                runs("JSON, star", "SELECT JSON * FROM users", "F"),
                runs("JSON, the column", "SELECT JSON ssn FROM users", "F"),
                runs("JSON, the column among others", "SELECT JSON id, ssn FROM users", "F"),
                runs("JSON, the column aliased", "SELECT JSON ssn AS x FROM users", "F"),
                runs("JSON, computed", "SELECT JSON id, toJson(ssn) FROM users", "F"),
                runs("JSON, unmasked columns", "SELECT JSON id, name FROM users", NONE),
                runs("JSON, star over another table", "SELECT JSON * FROM accounts", NONE),
                runs("JSON, the column named on another table",
                        "SELECT JSON id, ssn FROM accounts", "F"),
                // The text does not say a view reads users: the executor adds the base table, and
                // the live test pins the *** it gets.
                runs("JSON, star over a view of the table", "SELECT JSON * FROM users_by_ssn", NONE),
                runs("DISTINCT, partition key", "SELECT DISTINCT tenant FROM users", NONE),
                runs("JSON DISTINCT", "SELECT JSON DISTINCT tenant FROM users", NONE),
                rejected("DISTINCT, the column", "SELECT DISTINCT tenant, ssn FROM users", ".S"),
                runs("a column named json", "SELECT json FROM users", NONE),
                runs("a column named json, then the column", "SELECT json, ssn FROM users", ".S"),
                runs("a column named json, aliased", "SELECT json AS j, ssn AS s FROM users", ".S"),
                runs("a column named distinct", "SELECT distinct, ssn FROM users", ".S"),
                runs("JSON over a column named json", "SELECT JSON json, ssn FROM users", "F"),
                rejected("json before a bracket", "SELECT json[0], ssn FROM users", ".S"),
                rejected("json before a parenthesis", "SELECT json (ssn) FROM users", "F"),
                // The server reads JSON mode over -1 and ssn: one column for the scan's two items,
                // so the mapper masks the whole result.
                runs("json before a minus", "SELECT json - 1, ssn FROM users", ".S"),
                rejected("distinct before a parenthesis", "SELECT distinct (ssn) FROM users", "F"));
    }

    private static List<Shape> clausesBehindTheSelectList() {
        return List.of(
                runs("WHERE on the column",
                        "SELECT id, name FROM users WHERE ssn = '123-45-6789' ALLOW FILTERING", NONE),
                runs("WHERE on the column, column selected",
                        "SELECT ssn AS x FROM users WHERE ssn > '0' ALLOW FILTERING", "S"),
                runs("ORDER BY", "SELECT tenant, id FROM users WHERE tenant = 1 ORDER BY id DESC",
                        NONE),
                runs("ORDER BY, column selected",
                        "SELECT ssn AS x FROM users WHERE tenant = 1 ORDER BY id LIMIT 1", "S"),
                runs("GROUP BY", "SELECT tenant, count(*) FROM users GROUP BY tenant", NONE),
                runs("GROUP BY, aggregate of the column",
                        "SELECT tenant, max(ssn) FROM users GROUP BY tenant", ".F"),
                runs("PER PARTITION LIMIT", "SELECT id FROM users PER PARTITION LIMIT 1", NONE),
                runs("PER PARTITION LIMIT, column selected",
                        "SELECT id, ssn AS x FROM users PER PARTITION LIMIT 1 LIMIT 5", ".S"));
    }

    private static List<Shape> commentsAndLiterals() {
        return List.of(
                runs("a comment naming the column", "SELECT id /* ssn */, name FROM users", NONE),
                runs("a comment holding a comma", "SELECT ssn /* , */ AS x FROM users", "S"),
                runs("a line comment before the alias",
                        "SELECT ssn -- AS y\n AS x FROM users", "S"),
                runs("a comment for an alias", "SELECT ssn /* AS x */ FROM users", "S"),
                runs("a string naming the column", "SELECT id, (text) 'ssn' FROM users", NONE),
                runs("a string beside the column", "SELECT (text) 'ssn', ssn FROM users", ".S"),
                runs("line breaks and tabs", "SELECT\n\tid,\n\tssn\tAS\tx\nFROM\n\tusers", ".S"));
    }

    private static List<Shape> wholeResult() {
        return List.of(
                rejected("star, then a column", "SELECT *, ssn FROM users", ALL),
                rejected("a column, then star", "SELECT id, * FROM users", ALL),
                rejected("JSON star, then a column", "SELECT JSON *, id FROM users", ALL));
    }

    private static Shape runs(String label, String cql, String expect) {
        return new Shape(label, cql, expect, Live.RUNS);
    }

    private static Shape rejected(String label, String cql, String expect) {
        return new Shape(label, cql, expect, Live.SERVER_REJECTS);
    }
}
