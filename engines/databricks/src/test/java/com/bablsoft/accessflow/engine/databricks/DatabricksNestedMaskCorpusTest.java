package com.bablsoft.accessflow.engine.databricks;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.ColumnMasker;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.ResultColumn;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.engine.databricks.DatabricksStatementClient.Column;
import com.bablsoft.accessflow.engine.databricks.DatabricksStatementClient.StatementResult;
import com.bablsoft.accessflow.engine.databricks.DatabricksStatementClient.Truncation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Statement-shape corpus for masks on a field inside a semi-structured column.
 * {@code users.profile.ssn} and {@code main.users.settings.token} name a field of the
 * {@code STRUCT} columns {@code profile} and {@code settings}; {@code users.email} is an ordinary
 * column mask beside them. Every statement is run through the parser, {@link DatabricksMaskScan}
 * and {@link DatabricksResultMapper} over a result whose every cell holds one document with both
 * fields in it, and is pinned to what each result column has to come out as. A statement that can
 * return a masked field must never show the document as it is.
 *
 * <p>There is no Databricks warehouse behind this test: the result labels are the ones Databricks
 * is documented to give, and a {@code STRUCT} arrives as JSON text, as the {@code JSON_ARRAY}
 * result format delivers it.
 */
class DatabricksNestedMaskCorpusTest {

    static final String SSN = "123-45-6789";
    static final String DOCUMENT = "{\"ssn\":\"" + SSN + "\",\"token\":\"t0ken\",\"name\":\"Ann\"}";
    static final UUID SSN_POLICY = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    static final UUID TOKEN_POLICY = UUID.fromString("00000000-0000-0000-0000-0000000000b2");
    static final UUID EMAIL_POLICY = UUID.fromString("00000000-0000-0000-0000-0000000000b3");
    static final List<ColumnMaskDirective> MASKS = List.of(
            new ColumnMaskDirective("users.profile.ssn", MaskingStrategy.PARTIAL, Map.of(),
                    SSN_POLICY),
            new ColumnMaskDirective("main.users.settings.token", MaskingStrategy.FULL, Map.of(),
                    TOKEN_POLICY),
            new ColumnMaskDirective("users.email", MaskingStrategy.KEEP_FIRST, Map.of(),
                    EMAIL_POLICY));

    private static final String SSN_FIELD_MASKED = "{\"ssn\":\""
            + ColumnMasker.apply(MaskingStrategy.PARTIAL, SSN, Map.of())
            + "\",\"token\":\"t0ken\",\"name\":\"Ann\"}";
    private static final String TOKEN_FIELD_MASKED =
            "{\"ssn\":\"" + SSN + "\",\"token\":\"***\",\"name\":\"Ann\"}";
    private static final String EMAIL_MASKED =
            ColumnMasker.apply(MaskingStrategy.KEEP_FIRST, DOCUMENT, Map.of());
    private static final DatabricksQueryParser PARSER =
            new DatabricksQueryParser(TestMessages.keyEcho());
    private static final DatabricksResultMapper MAPPER = new DatabricksResultMapper();

    /**
     * @param sql      the submitted statement
     * @param labels   the result's column labels, comma-separated
     * @param expected one character per result column: {@code -} the document as it is,
     *                 {@code P} the document with {@code ssn} masked, {@code T} the document with
     *                 {@code token} masked, {@code E} the email policy, {@code S} the ssn policy
     *                 on the value itself, {@code *} fully masked
     */
    record Shape(String sql, String labels, String expected) {

        @Override
        public String toString() {
            return sql.replace("\n", "\\n");
        }
    }

    private static Shape shape(String sql, String labels, String expected) {
        return new Shape(sql, labels, expected);
    }

    // ---- corpus --------------------------------------------------------------------------------

    private static final String ALL = "id,email,profile,settings";

    /** The column is returned whole: the field inside it is masked, the rest stays. */
    private static final List<Shape> WHOLE_COLUMN = List.of(
            shape("SELECT profile FROM users", "profile", "P"),
            shape("SELECT settings FROM main.users", "settings", "T"),
            shape("SELECT * FROM users", ALL, "-EPT"),
            shape("SELECT u.* FROM users u", ALL, "-EPT"),
            shape("SELECT profile AS p FROM users", "p", "P"),
            shape("SELECT u.profile p FROM users u", "p", "P"),
            shape("SELECT users.profile AS p FROM main.users", "p", "P"),
            shape("SELECT `profile` AS p FROM users", "p", "P"),
            shape("SELECT settings AS s, profile AS p, id FROM users", "s,p,id", "TP-"),
            shape("SELECT profile AS settings FROM users", "settings", "P"),
            shape("SELECT email, profile FROM users", "email,profile", "EP"),
            shape("SELECT DISTINCT profile FROM users", "profile", "P"),
            shape("SELECT id, name FROM users", "id,name", "--"));

    /** A field taken out of the column: the masked one keeps its policy, a sibling is raw. */
    private static final List<Shape> FIELDS = List.of(
            shape("SELECT profile.ssn FROM users", "ssn", "S"),
            shape("SELECT profile.ssn AS x FROM users", "x", "S"),
            shape("SELECT u.profile.ssn AS x, u.id FROM users u", "x,id", "S-"),
            shape("SELECT users.profile.ssn AS x FROM users", "x", "S"),
            shape("SELECT profile.`ssn` AS x FROM users", "x", "S"),
            shape("SELECT settings.token AS x FROM users", "x", "*"),
            shape("SELECT profile.name AS x FROM users", "x", "-"),
            shape("SELECT u.profile.name AS x, u.id FROM users u", "x,id", "--"),
            shape("SELECT profile.address.city AS x FROM users", "x", "-"),
            shape("SELECT settings.theme AS x FROM users", "x", "-"),
            // Another field of the same name: a masked name is masked wherever it is written.
            shape("SELECT profile.address.ssn AS x FROM users", "x", "S"),
            // A value computed from the field, or a path the scan does not follow.
            shape("SELECT upper(profile.ssn) AS x FROM users", "x", "*"),
            shape("SELECT profile.ssn.last4 AS x FROM users", "x", "*"),
            shape("SELECT profile['ssn'] AS x FROM users", "x", "*"),
            shape("SELECT profile['name'] AS x FROM users", "x", "*"),
            shape("SELECT get_json_object(profile, '$.ssn') AS x FROM users", "x", "*"),
            shape("SELECT to_json(profile) AS x FROM users", "x", "*"),
            shape("SELECT CAST(profile AS STRING) AS x FROM users", "x", "*"),
            shape("SELECT map_keys(profile) AS x FROM users", "x", "*"),
            shape("SELECT count(profile) AS c FROM users", "c", "*"),
            // The column named by a string, or written in double quotes.
            shape("SELECT IDENTIFIER('profile') AS x FROM users", "x", "*"),
            shape("SELECT IDENTIFIER('u.profile') AS x, u.id FROM users u", "x,id", "*-"),
            shape("SELECT get_json_object(IDENTIFIER('profile'), '$.ssn') AS x FROM users",
                    "x", "*"),
            shape("SELECT IDENTIFIER('users.id') AS x, IDENTIFIER('name') AS y FROM users",
                    "x,y", "--"),
            shape("SELECT \"profile\" AS x FROM users", "x", "*"),
            shape("SELECT \"profile\"['ssn'] AS x FROM users", "x", "*"),
            // A field read with a colon is followed like one read with a dot.
            shape("SELECT profile:ssn AS x FROM users", "x", "*"),
            shape("SELECT profile:SSN AS x, u.id FROM users u", "x,id", "*-"),
            shape("SELECT profile:`ssn` AS x FROM users", "x", "*"),
            shape("SELECT profile:ssn::string AS x FROM users", "x", "*"),
            shape("SELECT profile:name AS x FROM users", "x", "-"),
            shape("SELECT u.profile:address.city AS x FROM users u", "x", "-"),
            shape("SELECT profile:['name'] AS x FROM users", "x", "*"),
            shape("SELECT settings:token AS x, settings:theme AS y FROM users", "x,y", "*-"),
            // A name outside ASCII may be the masked one to the warehouse: it leaves no path.
            shape("SELECT profile:`\u017fsn` AS x FROM users", "x", "*"),
            shape("SELECT profile.`\u017fsn` AS x FROM users", "x", "*"),
            // FROM inside a call is no FROM list.
            shape("SELECT trim(BOTH FROM profile) AS x FROM users", "x", "*"),
            shape("SELECT count(*) AS c FROM users", "c", "-"));

    /** A whole row, or the column taken apart, can hold the field under any name. */
    private static final List<Shape> ROWS = List.of(
            shape("SELECT to_json(struct(*)) AS j FROM users", "j", "*"),
            shape("SELECT struct(*) AS s FROM users", "s", "*"),
            shape("SELECT u FROM users u", "u", "*"),
            shape("SELECT x FROM users AS u(a, b, x, d)", "x", "*"),
            shape("SELECT explode(array(profile)) AS e FROM users", "e", "*"),
            shape("SELECT e FROM users LATERAL VIEW explode(array(profile)) t AS e", "e", "*"),
            shape("SELECT c FROM users LATERAL VIEW explode(array(trim(BOTH FROM profile))) t "
                    + "AS c", "c", "*"));

    private static final List<Shape> PREDICATES = List.of(
            shape("SELECT id FROM users WHERE profile.ssn = '1'", "id", "-"),
            shape("SELECT id FROM users ORDER BY profile.ssn", "id", "-"));

    private static final List<Shape> DERIVED = List.of(
            shape("SELECT p FROM (SELECT profile AS p FROM users) d", "p", "P"),
            shape("WITH c AS (SELECT profile AS p FROM users) SELECT p AS q FROM c", "q", "P"),
            shape("SELECT d.p.ssn AS x FROM (SELECT profile AS p FROM users) d", "x", "S"),
            shape("SELECT d.p.name AS x FROM (SELECT profile AS p FROM users) d", "x", "*"),
            shape("SELECT profile FROM users UNION ALL SELECT settings FROM users", "profile",
                    "*"));

    /**
     * A column is identified by its name, so the field is masked in a column called
     * {@code profile} on any table. Only a whole row of another table is left alone: the
     * reference names the table it belongs to.
     */
    private static final List<Shape> OTHER_TABLES = List.of(
            shape("SELECT profile FROM accounts", "profile", "P"),
            shape("SELECT profile AS p FROM accounts", "p", "P"),
            shape("SELECT profile AS p FROM people_view", "p", "P"),
            shape("SELECT get_json_object(profile, '$.ssn') AS x FROM accounts", "x", "*"),
            shape("SELECT a.profile.ssn AS x FROM accounts a", "x", "S"),
            shape("SELECT profile.name AS x FROM accounts", "x", "-"),
            shape("SELECT id, name FROM accounts", "id,name", "--"),
            shape("SELECT to_json(struct(*)) AS j FROM accounts", "j", "-"));

    /** A table called like the column: the reference is masked under both readings. */
    private static final List<Shape> AMBIGUOUS = List.of(
            shape("SELECT to_json(u.profile) AS x FROM users u JOIN profile p ON p.id = u.id",
                    "x", "*"),
            shape("SELECT u.profile AS x FROM users u JOIN profile p ON p.id = u.id", "x", "P"),
            shape("SELECT p.ssn AS x FROM users u JOIN profile p ON p.id = u.id", "x", "S"),
            shape("SELECT to_json(struct(*)) AS j FROM profile", "j", "*"));

    static Stream<Shape> corpus() {
        return Stream.of(WHOLE_COLUMN, FIELDS, ROWS, PREDICATES, DERIVED, OTHER_TABLES, AMBIGUOUS)
                .flatMap(List::stream);
    }

    // ---- tests ---------------------------------------------------------------------------------

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("corpus")
    void everyShapeEndsWhereItIsPinned(Shape shape) {
        assertThat(outcome(shape)).isEqualTo(shape.expected());
    }

    @Test
    void theCorpusIsNotSilentlyShrunk() {
        assertThat(corpus().count()).isGreaterThanOrEqualTo(55);
    }

    /** A column is flagged, and its policy reported, exactly when a cell of it is masked. */
    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("corpus")
    void aPolicyIsReportedExactlyWhenAColumnIsMasked(Shape shape) {
        var result = run(shape, DOCUMENT);
        var flagged = new StringBuilder();
        for (ResultColumn column : result.columns()) {
            flagged.append(column.restricted() ? 'm' : '-');
        }
        assertThat(flagged.toString()).isEqualTo(shape.expected().replaceAll("[^-]", "m"));
        assertThat(result.appliedMaskingPolicyIds().isEmpty())
                .isEqualTo(shape.expected().matches("-*"));
    }

    @Test
    void aDocumentWithoutTheFieldIsReturnedAsItIsAndReportsNoPolicy() {
        var result = run(shape("SELECT profile FROM users", "profile", "-"), "{\"name\":\"Ann\"}");

        assertThat(result.rows().get(0)).containsExactly("{\"name\":\"Ann\"}");
        assertThat(result.columns().get(0).restricted()).isFalse();
        assertThat(result.appliedMaskingPolicyIds()).isEmpty();
    }

    @Test
    void onlyThePolicyOfTheFieldThatWasMaskedIsReported() {
        var result = run(shape("SELECT profile, settings FROM users", "profile,settings", "PT"),
                DOCUMENT);

        assertThat(result.rows().get(0)).containsExactly(SSN_FIELD_MASKED, TOKEN_FIELD_MASKED);
        assertThat(result.appliedMaskingPolicyIds())
                .containsExactlyInAnyOrder(SSN_POLICY, TOKEN_POLICY);
    }

    // ---- harness -------------------------------------------------------------------------------

    /** One character per result column. */
    static String outcome(Shape shape) {
        var out = new StringBuilder();
        for (var cell : run(shape, DOCUMENT).rows().get(0)) {
            out.append(DOCUMENT.equals(cell) ? '-'
                    : SSN_FIELD_MASKED.equals(cell) ? 'P'
                    : TOKEN_FIELD_MASKED.equals(cell) ? 'T'
                    : EMAIL_MASKED.equals(cell) ? 'E'
                    : ColumnMasker.apply(MaskingStrategy.PARTIAL, DOCUMENT, Map.of()).equals(cell)
                            ? 'S'
                    : ColumnMasker.FULL_MASK.equals(cell) ? '*' : '?');
        }
        return out.toString();
    }

    /** One row whose every cell holds {@code cell}. */
    private static SelectExecutionResult run(Shape shape, String cell) {
        var statement = PARSER.parseStatement(shape.sql());
        var plan = DatabricksMaskScan.plan(statement, List.of(), MASKS);
        var columns = new ArrayList<Column>();
        var row = new ArrayList<String>();
        for (var label : shape.labels().split(",")) {
            columns.add(new Column(label, "STRUCT<ssn: STRING, token: STRING, name: STRING>"));
            row.add(cell);
        }
        return MAPPER.materialize(new StatementResult(columns, List.of(row), Truncation.NONE), 10,
                Duration.ZERO, List.of(), MASKS, plan);
    }
}
