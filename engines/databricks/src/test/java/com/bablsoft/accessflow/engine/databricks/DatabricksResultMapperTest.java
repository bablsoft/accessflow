package com.bablsoft.accessflow.engine.databricks;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.ColumnMasker;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.engine.databricks.DatabricksStatementClient.Column;
import com.bablsoft.accessflow.engine.databricks.DatabricksStatementClient.StatementResult;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Types;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class DatabricksResultMapperTest {

    private final DatabricksResultMapper mapper = new DatabricksResultMapper();
    private static final Duration DURATION = Duration.ofMillis(42);

    @Test
    void mapsColumnsWithBestEffortSqlTypes() {
        var result = mapper.materialize(result(
                        List.of(new Column("id", "BIGINT"), new Column("name", "STRING"),
                                new Column("active", "BOOLEAN"), new Column("price", "DECIMAL(10,2)"),
                                new Column("tags", "ARRAY<STRING>"), new Column("ts", "TIMESTAMP")),
                        List.of(row("1", "Ada", "true", "9.99", "[\"a\"]", "2026-01-01T00:00:00Z")),
                        false),
                100, DURATION, List.of(), List.of());
        assertThat(result.columns()).extracting("name")
                .containsExactly("id", "name", "active", "price", "tags", "ts");
        assertThat(result.columns()).extracting("jdbcType").containsExactly(
                Types.BIGINT, Types.VARCHAR, Types.BOOLEAN, Types.DECIMAL, Types.OTHER,
                Types.TIMESTAMP);
        assertThat(result.columns()).extracting("typeName")
                .contains("BIGINT", "DECIMAL(10,2)", "ARRAY<STRING>");
    }

    @Test
    void convertsValuesByTypeNameBestEffort() {
        var result = mapper.materialize(result(
                        List.of(new Column("i", "INT"), new Column("l", "BIGINT"),
                                new Column("b", "BOOLEAN"), new Column("d", "DOUBLE"),
                                new Column("dec", "DECIMAL(4,1)"), new Column("s", "STRING"),
                                new Column("bad", "INT")),
                        List.of(row("7", "9007199254740993", "true", "1.5", "12.5", "txt",
                                "not-a-number")),
                        false),
                100, DURATION, List.of(), List.of());
        assertThat(result.rows().get(0)).containsExactly(
                7L, 9007199254740993L, Boolean.TRUE, new BigDecimal("1.5"),
                new BigDecimal("12.5"), "txt", "not-a-number");
    }

    @Test
    void nullsStayNullAndNonBooleanStringsStayRaw() {
        var result = mapper.materialize(result(
                        List.of(new Column("b", "BOOLEAN"), new Column("i", "INT")),
                        List.of(row("maybe", null)), false),
                100, DURATION, List.of(), List.of());
        assertThat(result.rows().get(0)).containsExactly("maybe", null);
    }

    @Test
    void dropsTheSentinelRowAndFlagsTruncationAtTheRowCap() {
        var result = mapper.materialize(result(
                        List.of(new Column("id", "INT")),
                        List.of(row("1"), row("2"), row("3")), false),
                2, DURATION, List.of(), List.of());
        assertThat(result.rows()).hasSize(2);
        assertThat(result.rowCount()).isEqualTo(2);
        assertThat(result.truncated()).isTrue();
        assertThat(result.truncatedReason()).isEqualTo(SelectExecutionResult.TRUNCATED_ROW_LIMIT);
    }

    @Test
    void manifestTruncationFlagPropagatesEvenUnderTheCap() {
        var result = mapper.materialize(result(
                        List.of(new Column("id", "INT")), List.of(row("1")), true),
                100, DURATION, List.of(), List.of());
        assertThat(result.rows()).hasSize(1);
        assertThat(result.truncated()).isTrue();
    }

    @Test
    void noTruncationWhenUnderCapAndManifestClean() {
        var result = mapper.materialize(result(
                        List.of(new Column("id", "INT")), List.of(row("1")), false),
                100, DURATION, List.of(), List.of());
        assertThat(result.truncated()).isFalse();
        assertThat(result.truncatedReason()).isNull();
        assertThat(result.duration()).isEqualTo(DURATION);
    }

    @Test
    void byteBackstopTruncationReportsTheByteLimitReason() {
        var result = mapper.materialize(new StatementResult(
                        List.of(new Column("id", "INT")), List.of(row("1")),
                        DatabricksStatementClient.Truncation.BYTE_LIMIT),
                100, DURATION, List.of(), List.of());
        assertThat(result.rows()).hasSize(1);
        assertThat(result.truncated()).isTrue();
        assertThat(result.truncatedReason()).isEqualTo(SelectExecutionResult.TRUNCATED_BYTE_LIMIT);
    }

    @Test
    void restrictedColumnWithoutDirectiveIsFullyMasked() {
        var result = mapper.materialize(result(
                        List.of(new Column("id", "INT"), new Column("ssn", "STRING")),
                        List.of(row("1", "111-22-3333")), false),
                100, DURATION, List.of("SSN"), List.of());
        assertThat(result.rows().get(0)).containsExactly(1L, "***");
        assertThat(result.columns().get(1).restricted()).isTrue();
        assertThat(result.columns().get(0).restricted()).isFalse();
        assertThat(result.appliedMaskingPolicyIds()).isEmpty();
    }

    @Test
    void directiveMasksApplyThroughColumnMaskerAndWinOverRestricted() {
        var emailPolicy = UUID.randomUUID();
        var partialPolicy = UUID.randomUUID();
        var result = mapper.materialize(result(
                        List.of(new Column("email", "STRING"), new Column("card", "STRING")),
                        List.of(row("ada@example.com", "4111111111111111")), false),
                100, DURATION, List.of("email"), List.of(
                        new ColumnMaskDirective("email", MaskingStrategy.EMAIL, Map.of(),
                                emailPolicy),
                        new ColumnMaskDirective("orders.card", MaskingStrategy.PARTIAL,
                                Map.of("visible_suffix", "4"), partialPolicy)));
        assertThat(result.rows().get(0).get(0)).isEqualTo("a***@example.com");
        assertThat(result.rows().get(0).get(1)).isEqualTo("************1111");
        assertThat(result.appliedMaskingPolicyIds())
                .containsExactlyInAnyOrder(emailPolicy, partialPolicy);
        assertThat(result.columns()).allMatch(c -> c.restricted());
    }

    // ---- what the statement says (DatabricksMaskScan) ------------------------------------------

    private static DatabricksMaskScan.Plan plan(String sql, List<String> restricted,
                                                List<ColumnMaskDirective> masks) {
        var statement = new DatabricksQueryParser(TestMessages.keyEcho()).parseStatement(sql);
        return DatabricksMaskScan.plan(statement, restricted, masks);
    }

    @Test
    void anAliasedColumnTakesTheMaskOfTheColumnItCarries() {
        var emailPolicy = UUID.randomUUID();
        var masks = List.of(
                new ColumnMaskDirective("people.email", MaskingStrategy.EMAIL, Map.of(), emailPolicy),
                new ColumnMaskDirective("people.card", MaskingStrategy.PARTIAL,
                        Map.of("visible_suffix", "4"), UUID.randomUUID()));
        var result = mapper.materialize(result(
                        List.of(new Column("card", "STRING"), new Column("n", "STRING")),
                        List.of(row("ada@example.com", "Ada")), false),
                100, DURATION, List.of(), masks,
                plan("SELECT email AS card, name AS n FROM people", List.of(), masks));
        assertThat(result.rows().get(0)).containsExactly("a***@example.com", "Ada");
        assertThat(result.columns().get(0).restricted()).isTrue();
        assertThat(result.columns().get(1).restricted()).isFalse();
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(emailPolicy);
    }

    @Test
    void aComputedColumnIsFullyMaskedAndReportsThePolicy() {
        var policyId = UUID.randomUUID();
        var masks = List.of(new ColumnMaskDirective("people.email", MaskingStrategy.EMAIL,
                Map.of(), policyId));
        var result = mapper.materialize(result(
                        List.of(new Column("id", "BIGINT"), new Column("email", "STRING")),
                        List.of(row("1", "ADA@EXAMPLE.COM")), false),
                100, DURATION, List.of(), masks,
                plan("SELECT id, upper(email) AS email FROM people", List.of(), masks));
        assertThat(result.rows().get(0)).containsExactly(1L, "***");
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(policyId);
    }

    @Test
    void aCarriedRestrictedColumnIsFullyMaskedWithoutAPolicy() {
        var restricted = List.of("people.email");
        var result = mapper.materialize(result(
                        List.of(new Column("x", "STRING"), new Column("n", "STRING")),
                        List.of(row("ada@example.com", "Ada")), false),
                100, DURATION, restricted, List.of(),
                plan("SELECT email AS x, name AS n FROM people", restricted, List.of()));
        assertThat(result.rows().get(0)).containsExactly("***", "Ada");
        assertThat(result.appliedMaskingPolicyIds()).isEmpty();
    }

    @Test
    void aResultThePlanCannotPlaceIsFullyMaskedAndReportsEveryPolicy() {
        var policyId = UUID.randomUUID();
        var masks = List.of(new ColumnMaskDirective("people.email", MaskingStrategy.EMAIL,
                Map.of(), policyId));
        var result = mapper.materialize(result(
                        List.of(new Column("upper(email)", "STRING"), new Column("id", "BIGINT")),
                        List.of(row("ADA@EXAMPLE.COM", null)), false),
                100, DURATION, List.of(), masks,
                plan("SELECT * FROM (SELECT upper(email), id FROM people) d", List.of(), masks));
        assertThat(result.rows().get(0)).containsExactly("***", null);
        assertThat(result.columns()).allMatch(c -> c.restricted());
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(policyId);
    }

    @Test
    void aPlanThatSaysNothingLeavesTheLabelInCharge() {
        var policyId = UUID.randomUUID();
        var masks = List.of(new ColumnMaskDirective("people.email", MaskingStrategy.EMAIL,
                Map.of(), policyId));
        var result = mapper.materialize(result(
                        List.of(new Column("id", "BIGINT"), new Column("email", "STRING")),
                        List.of(row("1", "ada@example.com")), false),
                100, DURATION, List.of(), masks, plan("SELECT * FROM people", List.of(), masks));
        assertThat(result.rows().get(0)).containsExactly(1L, "a***@example.com");
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(policyId);
    }

    @Test
    void maskedNullStaysNull() {
        var result = mapper.materialize(result(
                        List.of(new Column("email", "STRING")),
                        List.of(row((String) null)), false),
                100, DURATION, List.of("email"), List.of());
        assertThat(result.rows().get(0)).containsExactly((Object) null);
    }

    @Test
    void extractsAffectedRowsFromDmlResultShape() {
        assertThat(mapper.affectedRows(result(
                List.of(new Column("num_affected_rows", "BIGINT")), List.of(row("5")), false)))
                .isEqualTo(5);
        assertThat(mapper.affectedRows(result(
                List.of(new Column("NUM_AFFECTED_ROWS", "BIGINT"),
                        new Column("num_inserted_rows", "BIGINT")),
                List.of(row("3", "2")), false))).isEqualTo(3);
    }

    @Test
    void affectedRowsIsZeroWhenShapeAbsentOrUnparseable() {
        assertThat(mapper.affectedRows(result(
                List.of(new Column("id", "INT")), List.of(row("1")), false))).isZero();
        assertThat(mapper.affectedRows(result(
                List.of(new Column("num_affected_rows", "BIGINT")), List.of(), false))).isZero();
        assertThat(mapper.affectedRows(result(
                List.of(new Column("num_affected_rows", "BIGINT")), List.of(row("x")), false)))
                .isZero();
    }

    // ---- a field inside the column's value --------------------------------------------------------

    private SelectExecutionResult profile(String typeName, String value, List<String> restricted,
                                          List<ColumnMaskDirective> masks) {
        return mapper.materialize(result(List.of(new Column("profile", typeName)),
                List.of(row(value)), false), 10, DURATION, restricted, masks);
    }

    @Test
    void aReferenceThatGoesOnPastTheColumnMasksTheFieldInsideItsValue() {
        var policyId = UUID.randomUUID();
        var masks = List.of(new ColumnMaskDirective("main.default.users.`Profile`.ssn",
                MaskingStrategy.FULL, Map.of(), policyId));
        var result = profile("STRUCT<name: STRING, ssn: STRING>",
                "{\"name\":\"Ann\",\"ssn\":\"123-45-6789\"}", List.of(), masks);

        assertThat(result.rows().get(0)).containsExactly("{\"name\":\"Ann\",\"ssn\":\"***\"}");
        assertThat(result.columns().get(0).restricted()).isTrue();
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(policyId);
    }

    @Test
    void aRestrictedEntryMayNameAFieldToo() {
        assertThat(profile("VARIANT", "{\"ssn\":\"1\",\"n\":2}", List.of("users.profile.ssn"),
                List.of()).rows().get(0)).containsExactly("{\"ssn\":\"***\",\"n\":2}");
    }

    @Test
    void aMaskOnTheColumnItselfWinsOverOneOnAFieldOfIt() {
        var masks = List.of(
                new ColumnMaskDirective("users.profile.ssn", MaskingStrategy.PARTIAL, Map.of(),
                        UUID.randomUUID()),
                new ColumnMaskDirective("users.profile", MaskingStrategy.FULL, Map.of(),
                        UUID.randomUUID()));
        assertThat(profile("STRING", "{\"ssn\":\"1\"}", List.of(), masks).rows().get(0))
                .containsExactly(ColumnMasker.FULL_MASK);
    }

    @Test
    void everyFieldMaskOnAColumnIsApplied() {
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        var masks = List.of(
                new ColumnMaskDirective("users.profile.ssn", MaskingStrategy.FULL, Map.of(), first),
                new ColumnMaskDirective("profile.card.number", MaskingStrategy.FULL, Map.of(),
                        second),
                new ColumnMaskDirective("users.profile.absent", MaskingStrategy.FULL, Map.of(),
                        UUID.randomUUID()));
        var result = profile("STRUCT<ssn: STRING, card: STRUCT<number: STRING, kind: STRING>>",
                "{\"ssn\":\"1\",\"card\":{\"number\":\"4\",\"kind\":\"v\"}}", List.of(), masks);

        assertThat(result.rows().get(0)).containsExactly(
                "{\"ssn\":\"***\",\"card\":{\"number\":\"***\",\"kind\":\"v\"}}");
        // The policy whose field is not in the value masked nothing and is not reported.
        assertThat(result.appliedMaskingPolicyIds()).containsExactlyInAnyOrder(first, second);
    }

    @Test
    void aValueWithoutTheFieldIsConvertedAsUsualAndTheColumnIsNotFlagged() {
        var masks = List.of(new ColumnMaskDirective("users.profile.ssn", MaskingStrategy.FULL,
                Map.of(), UUID.randomUUID()));
        var document = profile("VARIANT", "{\"name\":\"Ann\"}", List.of(), masks);
        assertThat(document.rows().get(0)).containsExactly("{\"name\":\"Ann\"}");
        assertThat(document.columns().get(0).restricted()).isFalse();
        assertThat(document.appliedMaskingPolicyIds()).isEmpty();

        assertThat(profile("STRING", "plain text", List.of(), masks).rows().get(0))
                .containsExactly("plain text");
        assertThat(profile("BIGINT", "42", List.of(), masks).rows().get(0)).containsExactly(42L);
        assertThat(profile("VARIANT", null, List.of(), masks).rows().get(0))
                .containsExactly((Object) null);
    }

    @Test
    void aValueThePathCannotBeFollowedThroughIsMaskedWhole() {
        var policyId = UUID.randomUUID();
        var masks = List.of(new ColumnMaskDirective("users.profile.ssn", MaskingStrategy.PARTIAL,
                Map.of(), policyId));
        // Not strict JSON, and a structured column whose text opens no document.
        var broken = profile("STRUCT<ssn: STRING>", "{1, 2}", List.of(), masks);
        assertThat(broken.rows().get(0)).containsExactly(ColumnMasker.FULL_MASK);
        assertThat(broken.columns().get(0).restricted()).isTrue();
        assertThat(broken.appliedMaskingPolicyIds()).containsExactly(policyId);
        for (var type : List.of("STRUCT<ssn: STRING>", "MAP<STRING, STRING>", "ARRAY<STRING>")) {
            assertThat(profile(type, "ssn -> 1", List.of(), masks).rows().get(0))
                    .containsExactly(ColumnMasker.FULL_MASK);
        }
    }

    @Test
    void aColumnTheStatementRenamesKeepsTheMaskOnItsField() {
        var policyId = UUID.randomUUID();
        var masks = List.of(new ColumnMaskDirective("users.details.ssn", MaskingStrategy.FULL,
                Map.of(), policyId));
        var statement = new DatabricksQueryParser(TestMessages.keyEcho())
                .parseStatement("SELECT details AS profile FROM users");
        var result = mapper.materialize(result(List.of(new Column("profile", "STRING")),
                        List.of(row("{\"ssn\":\"1\"}")), false), 10, DURATION, List.of(), masks,
                DatabricksMaskScan.plan(statement, List.of(), masks));

        assertThat(result.rows().get(0)).containsExactly("{\"ssn\":\"***\"}");
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(policyId);
    }

    private static StatementResult result(List<Column> columns, List<List<String>> rows,
                                          boolean truncated) {
        return new StatementResult(columns, rows, truncated
                ? DatabricksStatementClient.Truncation.ROW_LIMIT
                : DatabricksStatementClient.Truncation.NONE);
    }

    private static List<String> row(String... values) {
        return new ArrayList<>(Arrays.asList(values));
    }
}
