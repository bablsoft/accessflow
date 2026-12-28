package com.bablsoft.accessflow.engine.snowflake;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.ColumnMasker;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.ResultColumn;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Statement-shape corpus for masks on a field inside a semi-structured column.
 * {@code users.profile.ssn} and {@code public.users.settings.token} name a field of the
 * {@code VARIANT} columns {@code profile} and {@code settings}; {@code users.email} is an ordinary
 * column mask beside them. Every statement is run through the parser, {@link SnowflakeMaskScan}
 * and {@link SnowflakeResultMapper} over a result whose every cell holds one document with both
 * fields in it, and is pinned to what each result column has to come out as. A statement that can
 * return a masked field must never show the document as it is.
 *
 * <p>There is no Snowflake server behind this test: the result labels are the ones Snowflake is
 * documented to give, and a {@code VARIANT} arrives as JSON text, as the JDBC driver returns it.
 */
class SnowflakeNestedMaskCorpusTest {

    static final String SSN = "123-45-6789";
    static final String DOCUMENT = "{\"ssn\":\"" + SSN + "\",\"token\":\"t0ken\",\"name\":\"Ann\"}";
    static final UUID SSN_POLICY = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    static final UUID TOKEN_POLICY = UUID.fromString("00000000-0000-0000-0000-0000000000b2");
    static final UUID EMAIL_POLICY = UUID.fromString("00000000-0000-0000-0000-0000000000b3");
    static final List<ColumnMaskDirective> MASKS = List.of(
            new ColumnMaskDirective("users.profile.ssn", MaskingStrategy.PARTIAL, Map.of(),
                    SSN_POLICY),
            new ColumnMaskDirective("public.users.settings.token", MaskingStrategy.FULL, Map.of(),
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
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"),
            ZoneOffset.UTC);
    private static final SnowflakeQueryParser PARSER =
            new SnowflakeQueryParser(TestMessages.keyEcho());
    private static final SnowflakeResultMapper MAPPER = new SnowflakeResultMapper();

    /**
     * @param sql      the submitted statement
     * @param labels   the result's column labels, comma-separated
     * @param expected one character per result column: {@code -} the document as it is,
     *                 {@code P} the document with {@code ssn} masked, {@code T} the document with
     *                 {@code token} masked, {@code E} the email policy, {@code *} fully masked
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

    private static final String ALL = "ID,EMAIL,PROFILE,SETTINGS";

    /** The column is returned whole: the field inside it is masked, the rest stays. */
    private static final List<Shape> WHOLE_COLUMN = List.of(
            shape("SELECT profile FROM users", "PROFILE", "P"),
            shape("SELECT settings FROM public.users", "SETTINGS", "T"),
            shape("SELECT * FROM users", ALL, "-EPT"),
            shape("SELECT u.* FROM users u", ALL, "-EPT"),
            shape("SELECT profile AS p FROM users", "P", "P"),
            shape("SELECT u.profile p FROM users u", "P", "P"),
            shape("SELECT users.profile AS p FROM public.users", "P", "P"),
            shape("SELECT \"PROFILE\" AS p FROM users", "P", "P"),
            shape("SELECT settings AS s, profile AS p, id FROM users", "S,P,ID", "TP-"),
            shape("SELECT profile AS settings FROM users", "SETTINGS", "P"),
            shape("SELECT email, profile FROM users", "EMAIL,PROFILE", "EP"),
            shape("SELECT DISTINCT profile FROM users", "PROFILE", "P"),
            shape("SELECT id, name FROM users", "ID,NAME", "--"));

    /** A field taken out of the column: the masked one is fully masked, a sibling is not. */
    private static final List<Shape> FIELDS = List.of(
            shape("SELECT profile:ssn AS x FROM users", "X", "*"),
            shape("SELECT profile:ssn::string AS x FROM users", "X", "*"),
            shape("SELECT profile:SSN AS x FROM users", "X", "*"),
            shape("SELECT profile:\"ssn\" AS x FROM users", "X", "*"),
            shape("SELECT u.profile:ssn AS x, u.id FROM users u", "X,ID", "*-"),
            shape("SELECT profile:ssn.last4 AS x FROM users", "X", "*"),
            shape("SELECT settings:token AS x FROM users", "X", "*"),
            shape("SELECT profile:name AS x FROM users", "X", "-"),
            shape("SELECT profile:name::string AS x, id FROM users", "X,ID", "--"),
            shape("SELECT u.profile:name AS x FROM users u", "X", "-"),
            shape("SELECT profile:\"name\" AS x FROM users", "X", "-"),
            shape("SELECT profile:address.city AS x FROM users", "X", "-"),
            // Another field of the same name: a masked name is masked wherever it is written.
            shape("SELECT profile:address.ssn AS x FROM users", "X", "*"),
            shape("SELECT settings:theme AS x FROM users", "X", "-"),
            // A name outside ASCII leaves no path: servers do not agree on how such letters fold.
            shape("SELECT profile:\"\u017fsn\" AS x FROM users", "X", "*"),
            // A path the scan does not follow is read as reaching the masked field.
            shape("SELECT profile['ssn'] AS x FROM users", "X", "*"),
            shape("SELECT profile['name'] AS x FROM users", "X", "*"),
            shape("SELECT GET(profile, 'ssn') AS x FROM users", "X", "*"),
            shape("SELECT GET_PATH(profile, 'name') AS x FROM users", "X", "*"),
            shape("SELECT TO_JSON(profile) AS x FROM users", "X", "*"),
            shape("SELECT profile::string AS x FROM users", "X", "*"),
            shape("SELECT OBJECT_KEYS(profile) AS x FROM users", "X", "*"),
            shape("SELECT COUNT(profile) AS c FROM users", "C", "*"),
            // The column named by a string.
            shape("SELECT IDENTIFIER('profile') AS x FROM users", "X", "*"),
            shape("SELECT IDENTIFIER('u.profile') AS x, u.id FROM users u", "X,ID", "*-"),
            shape("SELECT GET(IDENTIFIER('profile'), 'ssn') AS x FROM users", "X", "*"),
            shape("SELECT IDENTIFIER($$\"PROFILE\"$$) AS x FROM users", "X", "*"),
            shape("SELECT IDENTIFIER('users.id') AS x, IDENTIFIER('name') AS y FROM users",
                    "X,Y", "--"),
            shape("SELECT COUNT(*) AS c FROM users", "C", "-"));

    /** A whole row, or the column taken apart, can hold the field under any name. */
    private static final List<Shape> ROWS = List.of(
            shape("SELECT OBJECT_CONSTRUCT(*) AS o FROM users", "O", "*"),
            shape("SELECT TO_JSON(OBJECT_CONSTRUCT(*)) AS j, id FROM users", "J,ID", "*-"),
            shape("SELECT $3 AS x FROM users", "X", "*"),
            shape("SELECT x FROM users AS u(a, b, x, d)", "X", "*"),
            shape("SELECT f.value AS v FROM users u, LATERAL FLATTEN(input => u.profile) f",
                    "V", "*"),
            shape("SELECT f.value AS v, u.id FROM users u, LATERAL FLATTEN(input => u.settings) f",
                    "V,ID", "**"));

    private static final List<Shape> PREDICATES = List.of(
            shape("SELECT id FROM users WHERE profile:ssn = '1'", "ID", "-"),
            shape("SELECT id FROM users ORDER BY profile:ssn", "ID", "-"));

    private static final List<Shape> DERIVED = List.of(
            shape("SELECT p FROM (SELECT profile AS p FROM users) d", "P", "P"),
            shape("WITH c AS (SELECT profile AS p FROM users) SELECT p AS q FROM c", "Q", "P"),
            shape("SELECT d.p:ssn AS x FROM (SELECT profile AS p FROM users) d", "X", "*"),
            shape("SELECT d.p:name AS x FROM (SELECT profile AS p FROM users) d", "X", "*"),
            shape("SELECT profile FROM users UNION ALL SELECT settings FROM users", "PROFILE",
                    "*"));

    /**
     * A column is identified by its name, so the field is masked in a column called
     * {@code profile} on any table. Only a whole row of another table is left alone: the
     * reference names the table it belongs to.
     */
    private static final List<Shape> OTHER_TABLES = List.of(
            shape("SELECT profile FROM accounts", "PROFILE", "P"),
            shape("SELECT profile AS p FROM accounts", "P", "P"),
            shape("SELECT profile AS p FROM people_view", "P", "P"),
            shape("SELECT GET(profile, 'ssn') AS x FROM accounts", "X", "*"),
            shape("SELECT a.profile:ssn AS x FROM accounts a", "X", "*"),
            shape("SELECT profile:name AS x FROM accounts", "X", "-"),
            shape("SELECT id, name FROM accounts", "ID,NAME", "--"),
            shape("SELECT OBJECT_CONSTRUCT(*) AS o FROM accounts", "O", "-"));

    /** A table called like the column: the reference is masked under both readings. */
    private static final List<Shape> AMBIGUOUS = List.of(
            shape("SELECT GET(u.profile, 'ssn') AS x FROM users u JOIN profile p ON p.id = u.id",
                    "X", "*"),
            shape("SELECT u.profile AS x FROM users u JOIN profile p ON p.id = u.id", "X", "P"),
            shape("SELECT p.ssn AS x FROM users u JOIN profile p ON p.id = u.id", "X", "S"),
            shape("SELECT OBJECT_CONSTRUCT(*) AS o FROM profile", "O", "*"));

    static Stream<Shape> corpus() {
        return Stream.of(WHOLE_COLUMN, FIELDS, ROWS, PREDICATES, DERIVED, OTHER_TABLES, AMBIGUOUS)
                .flatMap(List::stream);
    }

    // ---- tests ---------------------------------------------------------------------------------

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("corpus")
    void everyShapeEndsWhereItIsPinned(Shape shape) throws SQLException {
        assertThat(outcome(shape)).isEqualTo(shape.expected());
    }

    @Test
    void theCorpusIsNotSilentlyShrunk() {
        assertThat(corpus().count()).isGreaterThanOrEqualTo(55);
    }

    /** A column is flagged, and its policy reported, exactly when a cell of it is masked. */
    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("corpus")
    void aPolicyIsReportedExactlyWhenAColumnIsMasked(Shape shape) throws SQLException {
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
    void aDocumentWithoutTheFieldIsReturnedAsItIsAndReportsNoPolicy() throws SQLException {
        var result = run(shape("SELECT profile FROM users", "PROFILE", "-"), "{\"name\":\"Ann\"}");

        assertThat(result.rows().get(0)).containsExactly("{\"name\":\"Ann\"}");
        assertThat(result.columns().get(0).restricted()).isFalse();
        assertThat(result.appliedMaskingPolicyIds()).isEmpty();
    }

    @Test
    void onlyThePolicyOfTheFieldThatWasMaskedIsReported() throws SQLException {
        var result = run(shape("SELECT profile, settings FROM users", "PROFILE,SETTINGS", "PT"),
                DOCUMENT);

        assertThat(result.rows().get(0)).containsExactly(SSN_FIELD_MASKED, TOKEN_FIELD_MASKED);
        assertThat(result.appliedMaskingPolicyIds())
                .containsExactlyInAnyOrder(SSN_POLICY, TOKEN_POLICY);
    }

    // ---- harness -------------------------------------------------------------------------------

    /** One character per result column. */
    static String outcome(Shape shape) throws SQLException {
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

    private static SelectExecutionResult run(Shape shape, String cell) throws SQLException {
        var statement = PARSER.parseStatement(shape.sql());
        var plan = SnowflakeMaskScan.plan(statement, List.of(), MASKS);
        var labels = Arrays.asList(shape.labels().split(","));
        return MAPPER.materialize(resultSet(labels, cell), 10, CLOCK.instant(), CLOCK, List.of(),
                MASKS, plan);
    }

    /** One row whose every cell holds {@code cell}. */
    private static ResultSet resultSet(List<String> labels, String cell) throws SQLException {
        var metaData = mock(ResultSetMetaData.class);
        when(metaData.getColumnCount()).thenReturn(labels.size());
        var resultSet = mock(ResultSet.class);
        when(resultSet.getMetaData()).thenReturn(metaData);
        for (int i = 1; i <= labels.size(); i++) {
            when(metaData.getColumnLabel(i)).thenReturn(labels.get(i - 1));
            when(metaData.getColumnType(i)).thenReturn(Types.VARCHAR);
            when(metaData.getColumnTypeName(i)).thenReturn("VARIANT");
            when(resultSet.getObject(i)).thenReturn(cell);
        }
        when(resultSet.next()).thenReturn(true, false);
        return resultSet;
    }
}
