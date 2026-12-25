package com.bablsoft.accessflow.engine.cassandra;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.ColumnMasker;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.engine.cassandra.CassandraResultMapper.CqlColumn;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class CassandraResultMapperTest {

    private final CassandraResultMapper mapper = new CassandraResultMapper();

    private static final List<CqlColumn> COLUMNS = List.of(
            new CqlColumn("id", "int"), new CqlColumn("email", "text"));

    @Test
    void materializesColumnsAndRows() {
        var result = mapper.materialize(COLUMNS,
                List.of(List.of(1, "a@x.com"), List.of(2, "b@x.com")),
                10, Duration.ZERO, List.of(), List.of());
        assertThat(result.columns()).extracting("name").containsExactly("id", "email");
        assertThat(result.rowCount()).isEqualTo(2);
        assertThat(result.truncated()).isFalse();
        assertThat(result.rows().get(0)).containsExactly(1, "a@x.com");
    }

    @Test
    void flagsTruncationAndTrimsToMaxRows() {
        var result = mapper.materialize(COLUMNS,
                List.of(List.of(1, "a"), List.of(2, "b"), List.of(3, "c")),
                2, Duration.ZERO, List.of(), List.of());
        assertThat(result.truncated()).isTrue();
        assertThat(result.rowCount()).isEqualTo(2);
    }

    @Test
    void appliesRestrictedColumnAsFullMask() {
        var result = mapper.materialize(COLUMNS, List.of(List.of(1, "a@x.com")),
                10, Duration.ZERO, List.of("email"), List.of());
        assertThat(result.columns().get(1).restricted()).isTrue();
        assertThat(result.rows().get(0).get(1)).isEqualTo(ColumnMasker.FULL_MASK);
    }

    @Test
    void appliesExplicitMaskDirectiveWithTableColumnPrecedence() {
        var policy = UUID.randomUUID();
        var directive = new ColumnMaskDirective("users.email", MaskingStrategy.EMAIL, Map.of(), policy);
        var result = mapper.materialize(COLUMNS, List.of(List.of(1, "alice@x.com")),
                10, Duration.ZERO, List.of(), List.of(directive));
        assertThat(result.rows().get(0).get(1)).isEqualTo("a***@x.com");
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(policy);
    }

    @Test
    void keepsNullCellsNull() {
        var result = mapper.materialize(COLUMNS, List.of(java.util.Arrays.asList(1, null)),
                10, Duration.ZERO, List.of("email"), List.of());
        assertThat(result.rows().get(0).get(1)).isNull();
    }

    // ---- the statement's plan -------------------------------------------------------------------

    private static final UUID SSN_POLICY = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    private static final ColumnMaskDirective SSN = new ColumnMaskDirective(
            "users.ssn", MaskingStrategy.PARTIAL, Map.of("visible_suffix", "4"), SSN_POLICY);
    private static final ColumnMaskDirective PHONE = new ColumnMaskDirective(
            "phone", MaskingStrategy.KEEP_FIRST, Map.of("visible_prefix", "9"),
            UUID.fromString("00000000-0000-0000-0000-0000000000b2"));
    private static final String SECRET = "123-45-6789";
    private static final String PARTIAL =
            ColumnMasker.apply(MaskingStrategy.PARTIAL, SECRET, Map.of("visible_suffix", "4"));

    private SelectExecutionResult run(String cql, List<CqlColumn> columns, List<Object> row,
                                      ColumnMaskDirective... masks) {
        var statement = new CqlQueryParser(TestMessages.keyEcho()).parseStatement(cql);
        var plan = CassandraMaskScan.scan(statement, List.of(), List.of(masks));
        return mapper.materialize(columns, List.of(row), 10, Duration.ZERO, List.of(),
                List.of(masks), plan);
    }

    @Test
    void anAliasedColumnKeepsItsPolicyStrategy() {
        var result = run("SELECT id, ssn AS x FROM users",
                List.of(new CqlColumn("id", "int"), new CqlColumn("x", "text")),
                List.of(1, SECRET), SSN);
        assertThat(result.rows().get(0)).containsExactly(1, PARTIAL);
        assertThat(result.columns()).extracting("restricted").containsExactly(false, true);
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(SSN_POLICY);
    }

    @Test
    void anAliasNeverTakesTheLooserMaskOfTheNameItBorrows() {
        var result = run("SELECT ssn AS phone FROM users",
                List.of(new CqlColumn("phone", "text")), List.of(SECRET), SSN, PHONE);
        assertThat(result.rows().get(0)).containsExactly(PARTIAL);
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(SSN_POLICY);
    }

    @Test
    void aComputedColumnIsFullyMaskedWhateverItsName() {
        var result = run("SELECT id, toJson(ssn) AS ssn, name FROM users",
                List.of(new CqlColumn("id", "int"), new CqlColumn("ssn", "text"),
                        new CqlColumn("name", "text")),
                List.of(1, "\"" + SECRET + "\"", "Ada"), SSN);
        assertThat(result.rows().get(0)).containsExactly(1, ColumnMasker.FULL_MASK, "Ada");
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(SSN_POLICY);
    }

    @Test
    void aColumnTheStatementLeavesAloneIsStillMaskedByItsName() {
        var result = run("SELECT name AS ssn, ssn AS x FROM users",
                List.of(new CqlColumn("ssn", "text"), new CqlColumn("x", "text")),
                List.of(SECRET, SECRET), SSN);
        assertThat(result.rows().get(0)).containsExactly(PARTIAL, PARTIAL);
    }

    @Test
    void selectJsonIsFullyMasked() {
        var result = run("SELECT JSON id, ssn FROM users",
                List.of(new CqlColumn("[json]", "text")),
                List.of("{\"id\": 1, \"ssn\": \"" + SECRET + "\"}"), SSN);
        assertThat(result.rows().get(0)).containsExactly(ColumnMasker.FULL_MASK);
        assertThat(result.columns().get(0).restricted()).isTrue();
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(SSN_POLICY);
    }

    @Test
    void aSelectListThatDoesNotLineUpWithTheResultMasksEveryColumn() {
        // The server reads JSON mode over [0] and ssn: one column where the list has two items.
        var result = run("SELECT json[0], ssn FROM users",
                List.of(new CqlColumn("[json]", "text")),
                List.of("{\"[0]\": [0], \"ssn\": \"" + SECRET + "\"}"), SSN);
        assertThat(result.rows().get(0)).containsExactly(ColumnMasker.FULL_MASK);
        assertThat(result.columns().get(0).restricted()).isTrue();
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(SSN_POLICY);
    }

    @Test
    void aPlanThatMasksAllMasksEveryColumnAndKeepsNulls() {
        var plan = new CassandraMaskScan.Plan(true, null, Set.of(SSN_POLICY));
        var result = mapper.materialize(COLUMNS, List.of(java.util.Arrays.asList(1, null)),
                10, Duration.ZERO, List.of(), List.of(), plan);
        assertThat(result.rows().get(0)).containsExactly(ColumnMasker.FULL_MASK, null);
        assertThat(result.columns()).extracting("restricted").containsExactly(true, true);
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(SSN_POLICY);
    }

    @Test
    void aStatementThatReadsNoMaskedColumnChangesNothing() {
        var result = run("SELECT id, email FROM users", COLUMNS, List.of(1, "a@x.com"), SSN);
        assertThat(result.rows().get(0)).containsExactly(1, "a@x.com");
        assertThat(result.columns()).extracting("restricted").containsExactly(false, false);
        assertThat(result.appliedMaskingPolicyIds()).isEmpty();
    }
}
