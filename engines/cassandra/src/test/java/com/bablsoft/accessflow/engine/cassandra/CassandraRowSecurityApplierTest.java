package com.bablsoft.accessflow.engine.cassandra;

import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.RowSecurityOutcome;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CassandraRowSecurityApplierTest {

    private static final UUID POLICY = UUID.randomUUID();
    private static final Set<String> KEY_COLUMNS = Set.of("tenant_id");

    private final CqlQueryParser parser = new CqlQueryParser(TestMessages.keyEcho());
    private final CassandraRowSecurityApplier applier =
            new CassandraRowSecurityApplier(TestMessages.keyEcho());

    private RowSecurityDirective directive(String table, String column, RowSecurityOperator op,
                                           List<Object> values) {
        return new RowSecurityDirective(POLICY, table, column, op, values);
    }

    @Test
    void noMatchingDirectiveIsNoOp() {
        var statement = parser.parseStatement("SELECT * FROM users WHERE id = 1");
        var applied = applier.apply(statement,
                List.of(directive("orders", "tenant_id", RowSecurityOperator.EQUALS, List.of(7))),
                KEY_COLUMNS);
        assertThat(applied.cql()).isEqualTo(statement.sql());
        assertThat(applied.parameters()).isEmpty();
        assertThat(applied.appliedPolicyIds()).isEmpty();
    }

    @Test
    void splicesKeyColumnEqualsIntoExistingWhere() {
        var statement = parser.parseStatement("SELECT * FROM users WHERE id = 1");
        var applied = applier.apply(statement,
                List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7))),
                KEY_COLUMNS);
        assertThat(applied.cql())
                .contains("WHERE id = 1 AND \"tenant_id\" = :af_rls_0");
        assertThat(applied.parameters()).containsEntry("af_rls_0", 7);
        assertThat(applied.appliedPolicyIds()).containsExactly(POLICY);
    }

    // ---- a relation the statement already carries ------------------------------------------------

    private CassandraRowSecurityApplier.Applied applyHeld(String cql, RowSecurityOperator op,
                                                          Object... values) {
        return applier.apply(parser.parseStatement(cql),
                List.of(directive("users", "tenant_id", op, List.of(values))), KEY_COLUMNS);
    }

    /**
     * CQL takes one relation per column once an equality is involved, and an UPDATE or DELETE has
     * to name its whole primary key — so a second relation on the policy column made the server
     * refuse every such write. The statement's own relation is the policy here.
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "SELECT * FROM users WHERE tenant_id = 7",
            "SELECT * FROM users WHERE tenant_id = 7 AND id = 1 LIMIT 5",
            "SELECT * FROM users WHERE id = 1 AND tenant_id = 7 ALLOW FILTERING",
            "UPDATE users SET name = 'x' WHERE tenant_id = 7 AND id = 1",
            "UPDATE users USING TTL 60 SET name = 'x' WHERE tenant_id = 7 AND id = 1 IF EXISTS",
            "DELETE FROM users WHERE tenant_id = 7 AND id = 1",
            "DELETE FROM users WHERE \"tenant_id\" = 7 AND id = 1",
            "DELETE FROM users WHERE TENANT_ID = 7 AND id = 1",
            "SELECT * FROM users WHERE tenant_id IN (7)",
            "SELECT * FROM users WHERE tenant_id = '7'",
            "SELECT * FROM users WHERE tenant_id = $$7$$"
    })
    void aStatementThatAlreadyRestrictsThePolicyColumnToItsValueIsLeftAsItIs(String cql) {
        var applied = applyHeld(cql, RowSecurityOperator.EQUALS, 7);

        assertThat(applied.cql()).isEqualTo(cql);
        assertThat(applied.parameters()).isEmpty();
        assertThat(applied.appliedPolicyIds()).containsExactly(POLICY);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "DELETE FROM users WHERE tenant_id = 7 AND id = 1",
            "DELETE FROM users WHERE tenant_id IN (7, 9) AND id = 1",
            "SELECT * FROM users WHERE tenant_id IN (9)"
    })
    void anInPolicyIsHeldByValuesInsideIt(String cql) {
        var applied = applyHeld(cql, RowSecurityOperator.IN, 7, 9);

        assertThat(applied.cql()).isEqualTo(cql);
        assertThat(applied.appliedPolicyIds()).containsExactly(POLICY);
    }

    /** The statement names rows the policy excludes. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "SELECT * FROM users WHERE tenant_id = 8",
            "DELETE FROM users WHERE tenant_id = 8 AND id = 1",
            "UPDATE users SET name = 'x' WHERE tenant_id IN (7, 8) AND id = 1",
            "SELECT * FROM users WHERE tenant_id = '07'",
            "SELECT * FROM users WHERE tenant_id = 7.0"
    })
    void aStatementThatNamesAValueOutsideThePolicyIsRefused(String cql) {
        assertThatThrownBy(() -> applyHeld(cql, RowSecurityOperator.EQUALS, 7))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageStartingWith("error.row_security_cassandra_unrewritable");
    }

    /** Anything but = or IN over literals is still given the policy relation, as before. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "SELECT * FROM users WHERE tenant_id > 3",
            "SELECT * FROM users WHERE tenant_id = toInt(7)",
            "SELECT * FROM users WHERE tenant_id IN (7, toInt(8))",
            "SELECT * FROM users WHERE tenant_id IN ()",
            "SELECT * FROM users WHERE (tenant_id, id) = (7, 1)",
            "SELECT * FROM users WHERE tenant_id = 7 AND tenant_id = 7",
            "SELECT * FROM users WHERE id = 1"
    })
    void anyOtherRelationOnThePolicyColumnStillGetsThePolicyAppended(String cql) {
        var applied = applyHeld(cql, RowSecurityOperator.EQUALS, 7);

        assertThat(applied.cql()).contains("AND \"tenant_id\" = :af_rls_0");
        assertThat(applied.parameters()).containsEntry("af_rls_0", 7);
    }

    @Test
    void aRangePolicyIsNotTakenAsHeldWithoutTheColumnType() {
        var applied = applyHeld("SELECT * FROM users WHERE tenant_id = 7",
                RowSecurityOperator.LESS_THAN, 10);

        assertThat(applied.cql()).contains("AND \"tenant_id\" < :af_rls_0");
        assertThat(applied.splicedColumns()).containsExactly("tenant_id");
    }

    // ---- a range policy and an equality of the statement on the same column ---------------------

    private CassandraRowSecurityApplier.Applied applyTyped(String cql, String cqlType,
                                                           RowSecurityOperator op, Object bound) {
        return applier.apply(parser.parseStatement(cql),
                List.of(directive("users", "tenant_id", op, List.of(bound))),
                Map.of("tenant_id", cqlType));
    }

    /**
     * CQL refuses a second relation on a column that carries an equality, so a range policy made
     * the server refuse every UPDATE and DELETE on the table (they name the whole primary key).
     * A literal inside the range is the policy already.
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', quoteCharacter = '"', value = {
            "SELECT * FROM users WHERE tenant_id = 7 | int | LESS_THAN | 10",
            "DELETE FROM users WHERE tenant_id = 7 AND id = 1 | int | LESS_THAN | 10",
            "UPDATE users SET name = 'x' WHERE tenant_id = 10 AND id = 1 | bigint | LESS_THAN_OR_EQUAL | 10",
            "DELETE FROM users WHERE tenant_id IN (3, 9) AND id = 1 | smallint | LESS_THAN | 10",
            "DELETE FROM users WHERE tenant_id = 11 AND id = 1 | tinyint | GREATER_THAN | 10",
            "DELETE FROM users WHERE tenant_id = 10 AND id = 1 | INT | GREATER_THAN_OR_EQUAL | 10",
            "DELETE FROM users WHERE tenant_id = 0 AND id = 1 | int | GREATER_THAN | -5",
            "DELETE FROM users WHERE tenant_id = 007 AND id = 1 | int | LESS_THAN | 8",
            "DELETE FROM users WHERE tenant_id = 36893488147419103232 AND id = 1 | varint"
                    + " | GREATER_THAN | 18446744073709551616",
            "DELETE FROM users WHERE tenant_id = 'n' AND id = 1 | text | GREATER_THAN_OR_EQUAL | m",
            "DELETE FROM users WHERE tenant_id = $$m$$ AND id = 1 | varchar | GREATER_THAN_OR_EQUAL | m",
            "DELETE FROM users WHERE tenant_id IN ('a', 'b') AND id = 1 | ascii | LESS_THAN | c",
            "DELETE FROM users WHERE tenant_id = '' AND id = 1 | text | LESS_THAN | a"
    })
    void aRangePolicyIsHeldByLiteralsInsideTheRange(String cql, String cqlType,
                                                    RowSecurityOperator op, String bound) {
        var applied = applyTyped(cql, cqlType, op, bound);

        assertThat(applied.cql()).isEqualTo(cql);
        assertThat(applied.parameters()).isEmpty();
        assertThat(applied.splicedColumns()).isEmpty();
        assertThat(applied.appliedPolicyIds()).containsExactly(POLICY);
    }

    /** The statement names rows the range excludes. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', quoteCharacter = '"', value = {
            "DELETE FROM users WHERE tenant_id = 10 AND id = 1 | int | LESS_THAN | 10",
            "DELETE FROM users WHERE tenant_id = 11 AND id = 1 | int | LESS_THAN_OR_EQUAL | 10",
            "DELETE FROM users WHERE tenant_id IN (3, 12) AND id = 1 | int | LESS_THAN | 10",
            "DELETE FROM users WHERE tenant_id = 10 AND id = 1 | int | GREATER_THAN | 10",
            "DELETE FROM users WHERE tenant_id = 9 AND id = 1 | int | GREATER_THAN_OR_EQUAL | 10",
            "DELETE FROM users WHERE tenant_id = 0 AND id = 1 | int | LESS_THAN | -5",
            "DELETE FROM users WHERE tenant_id = 9 AND id = 1 | int | GREATER_THAN | 10",
            "DELETE FROM users WHERE tenant_id = 'a' AND id = 1 | text | GREATER_THAN_OR_EQUAL | m",
            "DELETE FROM users WHERE tenant_id = 'M' AND id = 1 | text | GREATER_THAN_OR_EQUAL | m",
            "DELETE FROM users WHERE tenant_id IN ('a', 'c') AND id = 1 | text | LESS_THAN | c"
    })
    void aLiteralOutsideARangePolicyIsRefused(String cql, String cqlType, RowSecurityOperator op,
                                              String bound) {
        assertThatThrownBy(() -> applyTyped(cql, cqlType, op, bound))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageStartingWith("error.row_security_cassandra_unrewritable");
    }

    /**
     * A text column orders its values by their UTF-8 bytes. U+FF5E is three bytes starting with
     * 0xEF and U+1F600 four starting with 0xF0, so the first sorts below the second — the opposite
     * of how Java orders the two strings.
     */
    @Test
    void textIsComparedByUtf8BytesAsTheServerDoes() {
        var fullwidthTilde = "\uFF5E";
        var grinningFace = "\uD83D\uDE00";
        assertThat(fullwidthTilde.compareTo(grinningFace)).isPositive();
        var cql = "DELETE FROM users WHERE tenant_id = '" + fullwidthTilde + "' AND id = 1";

        var applied = applyTyped(cql, "text", RowSecurityOperator.LESS_THAN, grinningFace);

        assertThat(applied.cql()).isEqualTo(cql);
        assertThatThrownBy(() -> applyTyped(cql, "text", RowSecurityOperator.GREATER_THAN,
                grinningFace)).isInstanceOf(UnrewritableRowSecurityException.class);
    }

    /**
     * Where the comparison is not exact here, nothing is decided: the relation is appended as
     * before and the server has the last word.
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', quoteCharacter = '"', value = {
            "SELECT * FROM users WHERE tenant_id = 7 | double | 10",
            "SELECT * FROM users WHERE tenant_id = 7 | float | 10",
            "SELECT * FROM users WHERE tenant_id = 7 | decimal | 10",
            "SELECT * FROM users WHERE tenant_id = 7 | timestamp | 10",
            "SELECT * FROM users WHERE tenant_id = '10.0.0.7' | inet | 10.0.0.9",
            "SELECT * FROM users WHERE tenant_id = 0x07 | blob | 0x09",
            "SELECT * FROM users WHERE tenant_id = 7 | frozen<list<int>> | 10",
            "SELECT * FROM users WHERE tenant_id = 7.0 | int | 10",
            "SELECT * FROM users WHERE tenant_id = 1e1 | int | 100",
            "SELECT * FROM users WHERE tenant_id = '7' | int | 10",
            "SELECT * FROM users WHERE tenant_id = 7 | decimal | 10.5",
            "SELECT * FROM users WHERE tenant_id = 7 | text | 8",
            "SELECT * FROM users WHERE tenant_id > 3 | int | 10",
            "SELECT * FROM users WHERE tenant_id = toInt(7) | int | 10",
            "SELECT * FROM users WHERE tenant_id = 7 AND tenant_id = 8 | int | 10",
            "SELECT * FROM users WHERE id = 1 | int | 10"
    })
    void aRangePolicyIsAppendedWhereTheComparisonIsNotExact(String cql, String cqlType,
                                                            String bound) {
        var applied = applyTyped(cql, cqlType, RowSecurityOperator.LESS_THAN, bound);

        assertThat(applied.cql()).contains("AND \"tenant_id\" < :af_rls_0");
        assertThat(applied.parameters()).containsOnlyKeys("af_rls_0");
        assertThat(applied.splicedColumns()).containsExactly("tenant_id");
    }

    /** A policy value that is no value of the column holds nothing, whatever the statement names. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', value = {
            "DELETE FROM users WHERE tenant_id = 0xcafe AND id = 1 | blob | cafe",
            "DELETE FROM users WHERE tenant_id = 0x12 AND id = 1 | blob | 12",
            "DELETE FROM users WHERE tenant_id = 'example.com' AND id = 1 | inet | example.com",
            "DELETE FROM users WHERE tenant_id = '10.0.0.1' AND id = 1 | inet | ::ffff:10.0.0.1"
    })
    void anAddressOrBytesPolicyValueThatIsNotOneIsRefusedEvenWhenTheStatementNamesIt(
            String cql, String cqlType, String value) {
        assertThatThrownBy(() -> applyTyped(cql, cqlType, RowSecurityOperator.EQUALS, value))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessage("error.row_security_cassandra_value_type [users, tenant_id, "
                        + cqlType + "]");
    }

    // ---- a range of the statement under a range policy ------------------------------------------

    /**
     * CQL takes one relation per bound, so the policy's bound cannot be added beside the
     * statement's own. A bound at least as tight is the policy already.
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', quoteCharacter = '"', value = {
            "SELECT * FROM users WHERE tenant_id < 3 | int | LESS_THAN | 10",
            "SELECT * FROM users WHERE tenant_id < 10 | int | LESS_THAN | 10",
            "SELECT * FROM users WHERE tenant_id <= 9 | bigint | LESS_THAN | 10",
            "SELECT * FROM users WHERE tenant_id <= 10 | int | LESS_THAN_OR_EQUAL | 10",
            "SELECT * FROM users WHERE tenant_id < 10 | int | LESS_THAN_OR_EQUAL | 10",
            "SELECT * FROM users WHERE tenant_id > 10 | int | GREATER_THAN | 10",
            "SELECT * FROM users WHERE tenant_id >= 11 | int | GREATER_THAN | 10",
            "SELECT * FROM users WHERE tenant_id >= 10 | int | GREATER_THAN_OR_EQUAL | 10",
            "SELECT * FROM users WHERE tenant_id > 10 | int | GREATER_THAN_OR_EQUAL | 10",
            "SELECT * FROM users WHERE tenant_id > 2 AND tenant_id < 5 | int | LESS_THAN | 10",
            "SELECT * FROM users WHERE id = 1 AND tenant_id <= 'c' | text | LESS_THAN | m",
            "SELECT * FROM users WHERE tenant_id >= 'n' | varchar | GREATER_THAN | m"
    })
    void aRangePolicyIsHeldByATighterBoundOfTheStatement(String cql, String cqlType,
                                                         RowSecurityOperator op, String bound) {
        var applied = applyTyped(cql, cqlType, op, bound);

        assertThat(applied.cql()).isEqualTo(cql);
        assertThat(applied.parameters()).isEmpty();
        assertThat(applied.splicedColumns()).isEmpty();
        assertThat(applied.appliedPolicyIds()).containsExactly(POLICY);
    }

    /** A looser bound names rows the policy excludes, and the server would take no second one. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', quoteCharacter = '"', value = {
            "SELECT * FROM users WHERE tenant_id < 11 | int | LESS_THAN | 10",
            "SELECT * FROM users WHERE tenant_id <= 10 | int | LESS_THAN | 10",
            "SELECT * FROM users WHERE tenant_id <= 11 | int | LESS_THAN_OR_EQUAL | 10",
            "SELECT * FROM users WHERE tenant_id > 9 | int | GREATER_THAN | 10",
            "SELECT * FROM users WHERE tenant_id >= 10 | int | GREATER_THAN | 10",
            "SELECT * FROM users WHERE tenant_id >= 9 | int | GREATER_THAN_OR_EQUAL | 10",
            "SELECT * FROM users WHERE tenant_id > 2 AND tenant_id < 50 | int | LESS_THAN | 10",
            "SELECT * FROM users WHERE tenant_id < 'z' | text | LESS_THAN | m"
    })
    void aLooserBoundOfTheStatementIsRefused(String cql, String cqlType, RowSecurityOperator op,
                                             String bound) {
        assertThatThrownBy(() -> applyTyped(cql, cqlType, op, bound))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessage("error.row_security_cassandra_relation_refused [users, tenant_id]");
    }

    /** A bound on the other side, or one that cannot be compared exactly, leaves the splice. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', quoteCharacter = '"', value = {
            "SELECT * FROM users WHERE tenant_id > 3 | int | 10",
            "SELECT * FROM users WHERE tenant_id >= 3 | int | 10",
            "SELECT * FROM users WHERE tenant_id < 3 | double | 10",
            "SELECT * FROM users WHERE tenant_id < 3 | timestamp | 10",
            "SELECT * FROM users WHERE tenant_id < 3.5 | int | 10",
            "SELECT * FROM users WHERE tenant_id < '3' | int | 10",
            "SELECT * FROM users WHERE tenant_id < 3 | text | 10",
            "SELECT * FROM users WHERE tenant_id < toInt(3) | int | 10",
            "SELECT * FROM users WHERE tenant_id < -3 | int | 10",
            "SELECT * FROM users WHERE tenant_id < 3 AND tenant_id = 2 | int | 10",
            "SELECT * FROM users WHERE tenant_id < 3 | | 10"
    })
    void aBoundThatDecidesNothingLeavesThePolicyToTheSplice(String cql, String cqlType,
                                                            String bound) {
        var applied = applyTyped(cql, cqlType == null ? "" : cqlType,
                RowSecurityOperator.LESS_THAN, bound);

        assertThat(applied.cql()).contains("AND \"tenant_id\" < :af_rls_0");
        assertThat(applied.splicedColumns()).containsExactly("tenant_id");
    }

    // ---- the policy value as the column's type --------------------------------------------------

    private Object boundValue(String cqlType, RowSecurityOperator op, Object... values) {
        var applied = applier.apply(parser.parseStatement("SELECT * FROM users WHERE id = 1"),
                List.of(directive("users", "tenant_id", op, List.of(values))),
                Map.of("tenant_id", cqlType));
        return applied.parameters().get("af_rls_0");
    }

    /**
     * A policy holds its value as text and the driver encodes a bound value by its Java type, so a
     * string sent for an {@code int} column was refused by the server.
     */
    @Test
    void aTextPolicyValueIsBoundAsTheColumnType() {
        var eq = RowSecurityOperator.EQUALS;
        assertThat(boundValue("tinyint", eq, "7")).isEqualTo((byte) 7);
        assertThat(boundValue("smallint", eq, "7")).isEqualTo((short) 7);
        assertThat(boundValue("int", eq, "-7")).isEqualTo(-7);
        assertThat(boundValue("INT", eq, "7")).isEqualTo(7);
        assertThat(boundValue("bigint", eq, "7000000000")).isEqualTo(7_000_000_000L);
        assertThat(boundValue("varint", eq, "18446744073709551616"))
                .isEqualTo(new java.math.BigInteger("18446744073709551616"));
        assertThat(boundValue("decimal", eq, "7.50")).isEqualTo(new java.math.BigDecimal("7.50"));
        assertThat(boundValue("float", eq, "7.5")).isEqualTo(7.5f);
        assertThat(boundValue("double", eq, "7.5")).isEqualTo(7.5d);
        assertThat(boundValue("boolean", eq, "TRUE")).isEqualTo(true);
        assertThat(boundValue("uuid", eq, "00000000-0000-0000-0000-0000000000a1"))
                .isEqualTo(UUID.fromString("00000000-0000-0000-0000-0000000000a1"));
        assertThat(boundValue("timeuuid", eq, "5b6962dd-3f90-11e3-8a9f-0800200c9a66"))
                .isEqualTo(UUID.fromString("5b6962dd-3f90-11e3-8a9f-0800200c9a66"));
        assertThat(boundValue("timestamp", eq, "2026-01-02T03:04:05Z"))
                .isEqualTo(java.time.Instant.parse("2026-01-02T03:04:05Z"));
        assertThat(boundValue("timestamp", eq, "1767323045000"))
                .isEqualTo(java.time.Instant.ofEpochMilli(1_767_323_045_000L));
        assertThat(boundValue("date", eq, "2026-01-02"))
                .isEqualTo(java.time.LocalDate.of(2026, 1, 2));
        assertThat(boundValue("time", eq, "03:04:05"))
                .isEqualTo(java.time.LocalTime.of(3, 4, 5));
    }

    /** The driver takes no text for an address or for bytes either. */
    @Test
    void anAddressAndBytesAreBoundAsTheColumnType() throws java.net.UnknownHostException {
        var eq = RowSecurityOperator.EQUALS;
        assertThat(boundValue("inet", eq, "10.0.0.1"))
                .isEqualTo(java.net.InetAddress.getByAddress(new byte[] {10, 0, 0, 1}));
        assertThat(boundValue("INET", eq, "2001:db8::1"))
                .isEqualTo(java.net.InetAddress.getByAddress(new byte[] {
                        0x20, 0x01, 0x0d, (byte) 0xb8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1}));
        assertThat(boundValue("blob", eq, "0xCAFE"))
                .isEqualTo(java.nio.ByteBuffer.wrap(new byte[] {(byte) 0xCA, (byte) 0xFE}));
        assertThat(boundValue("blob", eq, "0X00ff"))
                .isEqualTo(java.nio.ByteBuffer.wrap(new byte[] {0, (byte) 0xFF}));
        assertThat(boundValue("blob", eq, "0x")).isEqualTo(java.nio.ByteBuffer.wrap(new byte[0]));
        assertThat(boundValue("inet", RowSecurityOperator.IN, "10.0.0.1", "10.0.0.2"))
                .isEqualTo(List.of(
                        java.net.InetAddress.getByAddress(new byte[] {10, 0, 0, 1}),
                        java.net.InetAddress.getByAddress(new byte[] {10, 0, 0, 2})));
    }

    /**
     * A literal of the statement that spells the policy's value another way is still that value;
     * one that spells another value is refused.
     */
    @Test
    void anAddressOrBytesWrittenAnotherWayStillHoldsAnEqualityPolicy() {
        var eq = RowSecurityOperator.EQUALS;
        for (var held : List.of(
                List.of("DELETE FROM users WHERE tenant_id = 0xcafe AND id = 1", "blob", "0xCAFE"),
                List.of("DELETE FROM users WHERE tenant_id = '0:0:0:0:0:0:0:1' AND id = 1", "inet",
                        "::1"),
                List.of("DELETE FROM users WHERE tenant_id = '10.0.0.1' AND id = 1", "inet",
                        "10.0.0.1"))) {
            var applied = applyTyped(held.get(0), held.get(1), eq, held.get(2));
            assertThat(applied.cql()).as(held.get(0)).isEqualTo(held.get(0));
            assertThat(applied.parameters()).isEmpty();
        }
        for (var refused : List.of(
                List.of("DELETE FROM users WHERE tenant_id = 0xcaff AND id = 1", "blob", "0xCAFE"),
                List.of("DELETE FROM users WHERE tenant_id = '10.0.0.2' AND id = 1", "inet",
                        "10.0.0.1"),
                List.of("DELETE FROM users WHERE tenant_id = '010.0.0.1' AND id = 1", "inet",
                        "10.0.0.1"),
                List.of("DELETE FROM users WHERE tenant_id = 'example.com' AND id = 1", "inet",
                        "10.0.0.1"),
                // An IPv4 address inside an IPv6 one: servers do not agree it is the same value.
                List.of("DELETE FROM users WHERE tenant_id = '::ffff:10.0.0.1' AND id = 1", "inet",
                        "10.0.0.1"),
                List.of("DELETE FROM users WHERE tenant_id = '::ffff:a00:1' AND id = 1", "inet",
                        "10.0.0.1"),
                List.of("DELETE FROM users WHERE tenant_id = 'cafe' AND id = 1", "blob",
                        "0xCAFE"))) {
            assertThatThrownBy(() -> applyTyped(refused.get(0), refused.get(1), eq, refused.get(2)))
                    .as(refused.get(0))
                    .isInstanceOf(UnrewritableRowSecurityException.class)
                    .hasMessageStartingWith("error.row_security_cassandra_unrewritable");
        }
    }

    @Test
    void everyValueOfAnInPolicyIsBoundAsTheColumnType() {
        assertThat(boundValue("int", RowSecurityOperator.IN, "7", "9")).isEqualTo(List.of(7, 9));
    }

    @Test
    void aRangeBoundIsBoundAsTheColumnType() {
        assertThat(boundValue("bigint", RowSecurityOperator.GREATER_THAN_OR_EQUAL, "10"))
                .isEqualTo(10L);
    }

    /** Text stays text, a type the applier does not convert is left to the server, as before. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "text", "varchar", "ascii", "duration", "frozen<list<int>>", ""})
    void aTextPolicyValueStaysTextForAnyOtherColumnType(String cqlType) {
        assertThat(boundValue(cqlType, RowSecurityOperator.EQUALS, "7")).isEqualTo("7");
    }

    @Test
    void aValueThatIsNotTextIsBoundAsItIs() {
        assertThat(boundValue("bigint", RowSecurityOperator.EQUALS, 7)).isEqualTo(7);
        assertThat(applyHeld("SELECT * FROM users WHERE id = 1", RowSecurityOperator.EQUALS, "7")
                .parameters()).containsEntry("af_rls_0", "7");
    }

    /** A value that is not one of the column's type matches no row of it. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', quoteCharacter = '"', value = {
            "int | acme",
            "int | 7.5",
            "int | 4294967296",
            "int | -",
            "tinyint | 300",
            "bigint | 7L",
            "varint | 1e3",
            "decimal | seven",
            "double | seven",
            "boolean | yes",
            "boolean | 1",
            "uuid | acme",
            "uuid | 1-1-1-1-1",
            "timeuuid | 00000000-0000-0000-0000-0000000000zz",
            "inet | 7",
            "inet | example.com",
            "inet | localhost",
            "inet | 10.0.0",
            "inet | 127.1",
            "inet | 010.0.0.1",
            "inet | 10.0.0.256",
            "inet | ::ffff:010.0.0.1",
            "inet | ::ffff:10.0.0.1",
            "inet | ::ffff:a00:1",
            "inet | fe80::1%eth0",
            "blob | CAFE",
            "blob | 0xCAF",
            "blob | 0xZZ",
            "blob | 7",
            "timestamp | yesterday",
            "timestamp | 2026-01-02",
            "date | 02.01.2026",
            "time | noon"
    })
    void aPolicyValueThatIsNotOfTheColumnTypeIsRefused(String cqlType, String value) {
        assertThatThrownBy(() -> boundValue(cqlType, RowSecurityOperator.EQUALS, value))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessage("error.row_security_cassandra_value_type [users, tenant_id, "
                        + cqlType + "]");
    }

    @Test
    void oneValueOfAnInPolicyThatIsNotOfTheColumnTypeRefusesTheStatement() {
        assertThatThrownBy(() -> boundValue("int", RowSecurityOperator.IN, "7", "acme"))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageStartingWith("error.row_security_cassandra_value_type");
    }

    @Test
    void anEqualityPolicyIsHeldWhateverTheColumnType() {
        var applied = applier.apply(
                parser.parseStatement("DELETE FROM users WHERE tenant_id = 7 AND id = 1"),
                List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7))),
                Map.of("tenant_id", "timestamp"));

        assertThat(applied.parameters()).isEmpty();
        assertThat(applied.appliedPolicyIds()).containsExactly(POLICY);
    }

    @Test
    void aRangePolicyHeldAndAnEqualityPolicyAppendedReportOnlyTheAppendedColumn() {
        var second = new RowSecurityDirective(UUID.randomUUID(), "users", "Region",
                RowSecurityOperator.EQUALS, List.of("eu"));
        var applied = applier.apply(
                parser.parseStatement("SELECT * FROM users WHERE tenant_id = 7"),
                List.of(directive("users", "tenant_id", RowSecurityOperator.LESS_THAN,
                        List.of("10")), second),
                Map.of("tenant_id", "int", "Region", "text"));

        assertThat(applied.cql()).isEqualTo(
                "SELECT * FROM users WHERE tenant_id = 7 AND \"Region\" = :af_rls_0 ");
        assertThat(applied.splicedColumns()).containsExactly("Region");
        assertThat(applied.appliedPolicyIds()).containsExactlyInAnyOrder(POLICY, second.policyId());
    }

    @Test
    void aNullTypeMapMeansNoKeyColumnIsKnown() {
        assertThatThrownBy(() -> applier.apply(
                parser.parseStatement("SELECT * FROM users WHERE id = 1"),
                List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7))),
                (Map<String, String>) null))
                .isInstanceOf(UnrewritableRowSecurityException.class);
    }

    @Test
    void theRefusalOfAnAppendedRelationNamesTheTableAndTheColumn() {
        var refusal = applier.relationRefused(
                parser.parseStatement("SELECT * FROM app.users WHERE tenant_id > 3"), "tenant_id");

        assertThat(refusal).hasMessage(
                "error.row_security_cassandra_relation_refused [app.users, tenant_id]");
    }

    @Test
    void aPolicyThatIsHeldAndOneThatIsNotAreAppliedTogether() {
        var second = new RowSecurityDirective(UUID.randomUUID(), "users", "region",
                RowSecurityOperator.EQUALS, List.of("eu"));
        var applied = applier.apply(
                parser.parseStatement("SELECT * FROM users WHERE tenant_id = 7"),
                List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7)),
                        second), Set.of("tenant_id", "region"));

        assertThat(applied.cql()).isEqualTo(
                "SELECT * FROM users WHERE tenant_id = 7 AND \"region\" = :af_rls_0 ");
        assertThat(applied.parameters()).containsOnly(Map.entry("af_rls_0", "eu"));
        assertThat(applied.appliedPolicyIds()).containsExactlyInAnyOrder(POLICY, second.policyId());
    }

    @Test
    void addsWhereWhenAbsent() {
        var statement = parser.parseStatement("SELECT * FROM users");
        var applied = applier.apply(statement,
                List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7))),
                KEY_COLUMNS);
        assertThat(applied.cql()).contains("WHERE \"tenant_id\" = :af_rls_0");
    }

    @Test
    void splicesBeforeLimitTail() {
        var statement = parser.parseStatement("SELECT * FROM users LIMIT 10");
        var applied = applier.apply(statement,
                List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7))),
                KEY_COLUMNS);
        assertThat(applied.cql()).contains("WHERE \"tenant_id\" = :af_rls_0").contains("LIMIT 10");
        assertThat(applied.cql().indexOf("WHERE")).isLessThan(applied.cql().indexOf("LIMIT"));
    }

    @Test
    void bindsInOperatorAsList() {
        var statement = parser.parseStatement("SELECT * FROM users WHERE id = 1");
        var applied = applier.apply(statement,
                List.of(directive("users", "tenant_id", RowSecurityOperator.IN, List.of(1, 2))),
                KEY_COLUMNS);
        assertThat(applied.cql()).contains("\"tenant_id\" IN :af_rls_0");
        assertThat(applied.parameters()).containsEntry("af_rls_0", List.of(1, 2));
    }

    @Test
    void failsClosedOnNonKeyColumn() {
        var statement = parser.parseStatement("SELECT * FROM users WHERE id = 1");
        assertThatThrownBy(() -> applier.apply(statement,
                List.of(directive("users", "email", RowSecurityOperator.EQUALS, List.of("a"))),
                KEY_COLUMNS))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_cassandra_unrewritable");
    }

    @Test
    void failsClosedOnUnsupportedOperators() {
        var statement = parser.parseStatement("SELECT * FROM users WHERE id = 1");
        assertThatThrownBy(() -> applier.apply(statement,
                List.of(directive("users", "tenant_id", RowSecurityOperator.NOT_EQUALS, List.of(7))),
                KEY_COLUMNS)).isInstanceOf(UnrewritableRowSecurityException.class);
        assertThatThrownBy(() -> applier.apply(statement,
                List.of(directive("users", "tenant_id", RowSecurityOperator.NOT_IN, List.of(7))),
                KEY_COLUMNS)).isInstanceOf(UnrewritableRowSecurityException.class);
    }

    @Test
    void failsClosedOnEmptyValues() {
        var statement = parser.parseStatement("SELECT * FROM users WHERE id = 1");
        assertThatThrownBy(() -> applier.apply(statement,
                List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of())),
                KEY_COLUMNS)).isInstanceOf(UnrewritableRowSecurityException.class);
    }

    @Test
    void rejectsInsertIntoPolicedTable() {
        var statement = parser.parseStatement("INSERT INTO users (id) VALUES (1)");
        assertThatThrownBy(() -> applier.apply(statement,
                List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7))),
                KEY_COLUMNS))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_cassandra_insert_unsupported");
    }

    @Test
    void splicesUpdateAndDeleteOnKeyColumn() {
        var update = parser.parseStatement("UPDATE users SET name = 'a' WHERE id = 1");
        assertThat(applier.apply(update,
                List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7))),
                KEY_COLUMNS).cql()).contains("\"tenant_id\" = :af_rls_0");
        var delete = parser.parseStatement("DELETE FROM users WHERE id = 1");
        assertThat(applier.apply(delete,
                List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7))),
                KEY_COLUMNS).cql()).contains("\"tenant_id\" = :af_rls_0");
    }

    @Test
    void ddlIsUnaffected() {
        var statement = parser.parseStatement("TRUNCATE users");
        var applied = applier.apply(statement,
                List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7))),
                KEY_COLUMNS);
        assertThat(applied.cql()).isEqualTo(statement.sql());
        assertThat(applied.parameters()).isEmpty();
    }

    // ---- offline classification (AF-630) --------------------------------------------------------
    //
    // Cassandra is the one engine that cannot always answer offline: splicing succeeds only when the
    // directive's column is a partition or clustering key, and the key set comes from a live
    // CqlSession. classify() therefore reports only what holds for ANY key set, and returns UNKNOWN
    // — never NOT_APPLICABLE — for the rest.

    private static final String ENGINE = "cassandra";

    @Test
    void classifyReportsNotApplicableWhenNoDirectiveTargetsTheTable() {
        var statement = parser.parseStatement("SELECT * FROM users WHERE id = 1");
        var result = applier.classify(ENGINE, statement,
                List.of(directive("orders", "tenant_id", RowSecurityOperator.EQUALS, List.of(7))));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
        assertThat(result.engineId()).isEqualTo(ENGINE);
    }

    @Test
    void classifyReportsNotApplicableForNoDirectivesAtAll() {
        var statement = parser.parseStatement("SELECT * FROM users WHERE id = 1");
        assertThat(applier.classify(ENGINE, statement, List.of()).outcome())
                .isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
    }

    @Test
    void classifyReportsNotApplicableForDdlEvenOnAPoliciedTable() {
        var statement = parser.parseStatement("CREATE TABLE users (id int PRIMARY KEY)");
        var result = applier.classify(ENGINE, statement,
                List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7))));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
    }

    @Test
    void classifyReportsFailClosedForAnInsertIntoAPoliciedTable() {
        var statement = parser.parseStatement("INSERT INTO users (id) VALUES (1)");
        var result = applier.classify(ENGINE, statement,
                List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7))));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
        assertThat(result.reason()).contains("error.row_security_cassandra_insert_unsupported");
    }

    @Test
    void classifyReportsFailClosedForADenyAllDirectiveWhateverTheKeys() {
        var statement = parser.parseStatement("SELECT * FROM users WHERE id = 1");
        var result = applier.classify(ENGINE, statement,
                List.of(directive("users", "tenant_id", RowSecurityOperator.IN, List.of())));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
        assertThat(result.reason()).contains("error.row_security_cassandra_unrewritable");
    }

    @Test
    void classifyReportsFailClosedForOperatorsCqlCannotFilter() {
        var statement = parser.parseStatement("SELECT * FROM users WHERE id = 1");
        for (var operator : List.of(RowSecurityOperator.NOT_EQUALS, RowSecurityOperator.NOT_IN,
                RowSecurityOperator.IS_NULL)) {
            var result = applier.classify(ENGINE, statement,
                    List.of(directive("users", "tenant_id", operator, List.of(7))));
            assertThat(result.outcome())
                    .as("operator %s", operator)
                    .isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
        }
    }

    @Test
    void classifyReportsUnknownWhenTheAnswerDependsOnTheKeyColumns() {
        var statement = parser.parseStatement("SELECT * FROM users WHERE id = 1");
        var result = applier.classify(ENGINE, statement,
                List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7))));
        // Whether tenant_id is a key column is only knowable from a live session, so the honest
        // answer is UNKNOWN — never NOT_APPLICABLE, which the simulator would read as "no impact".
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.UNKNOWN);
        assertThat(result.reason()).contains("error.row_security_cassandra_keys_unknown");
        assertThat(result.appliedPolicyIds()).isEmpty();
    }

    @Test
    void classifyIsConsistentWithApplyOnTheProvableBranches() {
        var statement = parser.parseStatement("INSERT INTO users (id) VALUES (1)");
        var directives = List.of(
                directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7)));
        assertThat(applier.classify(ENGINE, statement, directives).outcome())
                .isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
        assertThatThrownBy(() -> applier.apply(statement, directives, KEY_COLUMNS))
                .isInstanceOf(UnrewritableRowSecurityException.class);
    }

    @Test
    void classifyStampsTheCallerSuppliedEngineIdSoScyllaDbReportsItsOwn() {
        var statement = parser.parseStatement("SELECT * FROM users WHERE id = 1");
        var result = applier.classify("scylladb", statement,
                List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7))));
        assertThat(result.engineId()).isEqualTo("scylladb");
    }

    /**
     * A line comment runs to the end of its line. Appending the predicate to a line that ends in
     * one would comment the policy out, so the line break the splice trims off has to go back.
     */
    @Test
    void aLineCommentBeforeTheSplicePointDoesNotCommentThePolicyOut() {
        var policy = List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7)));

        var added = applier.apply(parser.parseStatement(
                "SELECT * FROM users -- everyone\nLIMIT 10"), policy, KEY_COLUMNS);
        var extended = applier.apply(parser.parseStatement(
                "SELECT * FROM users WHERE id = 1 // one row\nLIMIT 10"), policy, KEY_COLUMNS);

        assertThat(added.cql()).isEqualTo(
                "SELECT * FROM users -- everyone\nWHERE \"tenant_id\" = :af_rls_0 LIMIT 10");
        assertThat(extended.cql()).isEqualTo("SELECT * FROM users "
                + "WHERE id = 1 // one row\n AND \"tenant_id\" = :af_rls_0 LIMIT 10");
    }

    // ---- shape of the rewrite --------------------------------------------------------------------

    private List<RowSecurityDirective> tenantPolicy() {
        return List.of(directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7)));
    }

    private String rewrite(String cql) {
        return applier.apply(parser.parseStatement(cql), tenantPolicy(), KEY_COLUMNS).cql();
    }

    private void assertRefused(String cql) {
        var statement = parser.parseStatement(cql);
        assertThatThrownBy(() -> applier.apply(statement, tenantPolicy(), KEY_COLUMNS)).as(cql)
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_cassandra_unrewritable");
        assertThat(applier.classify(ENGINE, statement, tenantPolicy()).outcome()).as(cql)
                .isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
    }

    /**
     * A CQL condition is relations joined by AND, and the server rejects a parenthesised group of
     * them — so every policy relation is appended bare.
     */
    @Test
    void joinsPolicyRelationsToTheSubmittedOnesWithAndAndNoParentheses() {
        var statement = parser.parseStatement("SELECT * FROM users WHERE id > 1 AND id < 9 LIMIT 5");
        var applied = applier.apply(statement, List.of(
                directive("users", "tenant_id", RowSecurityOperator.EQUALS, List.of(7)),
                directive("users", "id", RowSecurityOperator.LESS_THAN, List.of(100))),
                Set.of("tenant_id", "id"));
        assertThat(applied.cql()).isEqualTo("SELECT * FROM users WHERE id > 1 AND id < 9 "
                + "AND \"tenant_id\" = :af_rls_0 AND \"id\" < :af_rls_1 LIMIT 5");
    }

    @Test
    void aClauseKeywordIsABoundaryOnlyWhereItOpensAClause() {
        // GROUP and PER are not reserved: on their own they are column names.
        assertThat(rewrite("SELECT group FROM users"))
                .isEqualTo("SELECT group FROM users WHERE \"tenant_id\" = :af_rls_0 ");
        assertThat(rewrite("SELECT * FROM users WHERE per = 1 PER PARTITION LIMIT 2")).isEqualTo(
                "SELECT * FROM users WHERE per = 1 AND \"tenant_id\" = :af_rls_0 "
                        + "PER PARTITION LIMIT 2");
        assertThat(rewrite("SELECT * FROM users WHERE id = 1 GROUP BY tenant_id ALLOW FILTERING"))
                .isEqualTo("SELECT * FROM users WHERE id = 1 AND \"tenant_id\" = :af_rls_0 "
                        + "GROUP BY tenant_id ALLOW FILTERING");
        assertRefused("SELECT * FROM users ALLOW");
        assertRefused("SELECT * FROM users WHERE id = 1 ORDER id");
    }

    @Test
    void scyllaTrailingClausesStayBehindThePredicate() {
        assertThat(rewrite("SELECT * FROM users BYPASS CACHE"))
                .isEqualTo("SELECT * FROM users WHERE \"tenant_id\" = :af_rls_0 BYPASS CACHE");
        assertThat(rewrite("SELECT * FROM users WHERE id = 1 USING TIMEOUT 5s")).isEqualTo(
                "SELECT * FROM users WHERE id = 1 AND \"tenant_id\" = :af_rls_0 USING TIMEOUT 5s");
        // UPDATE and DELETE carry USING in front of WHERE, where it is no boundary.
        assertThat(rewrite("DELETE FROM users USING TIMESTAMP 1")).isEqualTo(
                "DELETE FROM users USING TIMESTAMP 1 WHERE \"tenant_id\" = :af_rls_0 ");
        assertRefused("UPDATE users SET name = 'x' WHERE id = 1 USING TTL 5");
        assertRefused("SELECT * FROM users USING TTL 5");
    }

    @Test
    void refusesAConditionItCannotAppendTo() {
        assertRefused("SELECT * FROM users WHERE id = 1 OR id = 2");
        assertRefused("SELECT * FROM users WHERE id = 1 WHERE id = 2");
        assertRefused("SELECT * FROM users WHERE LIMIT 1");
    }

    /** The splice constrains the target reference only, so no other mention may slip by. */
    @Test
    void refusesAPoliciedTableNamedAnywhereButAsTheTarget() {
        assertRefused("SELECT * FROM events WHERE id IN (SELECT id FROM users)");
        assertRefused("SELECT * FROM users WHERE id IN (SELECT id FROM app.\"Users\")");
        assertRefused("SELECT name AS users FROM users");
        assertRefused("SELECT users FROM events");
        // A qualifier is not a reference: keyspace `users`, table `events`.
        var qualifier = parser.parseStatement("SELECT * FROM users.events");
        assertThat(applier.apply(qualifier, tenantPolicy(), KEY_COLUMNS).appliedPolicyIds())
                .isEmpty();
        assertThat(applier.classify(ENGINE, qualifier, tenantPolicy()).outcome())
                .isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
    }

    @Test
    void refusesDdlThatReadsRowsOfAPoliciedTableAndLetsPlainDdlPass() {
        assertRefused("CREATE MATERIALIZED VIEW by_name AS SELECT * FROM users "
                + "WHERE name IS NOT NULL PRIMARY KEY (name, tenant_id, id)");
        for (var ddl : new String[] {"TRUNCATE users", "DROP TABLE users",
                "CREATE INDEX users_email ON users (email)", "ALTER TABLE users ADD nick text"}) {
            var statement = parser.parseStatement(ddl);
            assertThat(applier.apply(statement, tenantPolicy(), KEY_COLUMNS).cql()).isEqualTo(ddl);
            assertThat(applier.classify(ENGINE, statement, tenantPolicy()).outcome())
                    .isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
        }
    }
}
