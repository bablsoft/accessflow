package com.bablsoft.accessflow.engine.snowflake;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.ColumnMasker;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.ResultColumn;
import org.junit.jupiter.api.Test;

import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SnowflakeResultMapperTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"),
            ZoneOffset.UTC);

    private final SnowflakeResultMapper mapper = new SnowflakeResultMapper();

    /** Mocked two-column result set with the given rows. */
    private static ResultSet resultSet(List<List<Object>> rows) throws SQLException {
        var metaData = mock(ResultSetMetaData.class);
        when(metaData.getColumnCount()).thenReturn(2);
        when(metaData.getColumnLabel(1)).thenReturn("ID");
        when(metaData.getColumnLabel(2)).thenReturn("EMAIL");
        when(metaData.getColumnType(1)).thenReturn(Types.NUMERIC);
        when(metaData.getColumnType(2)).thenReturn(Types.VARCHAR);
        when(metaData.getColumnTypeName(1)).thenReturn("NUMBER");
        when(metaData.getColumnTypeName(2)).thenReturn("VARCHAR");

        var resultSet = mock(ResultSet.class);
        when(resultSet.getMetaData()).thenReturn(metaData);
        var cursor = new int[]{-1};
        when(resultSet.next()).thenAnswer(inv -> ++cursor[0] < rows.size());
        when(resultSet.getObject(1)).thenAnswer(inv -> rows.get(cursor[0]).get(0));
        when(resultSet.getObject(2)).thenAnswer(inv -> rows.get(cursor[0]).get(1));
        return resultSet;
    }

    @Test
    void mapsColumnsAndRowsFromMetadata() throws SQLException {
        var result = mapper.materialize(
                resultSet(List.of(List.of(1, "a@x.io"), List.of(2, "b@x.io"))),
                10, CLOCK.instant(), CLOCK, List.of(), List.of());
        assertThat(result.columns()).containsExactly(
                new ResultColumn("ID", Types.NUMERIC, "NUMBER", false),
                new ResultColumn("EMAIL", Types.VARCHAR, "VARCHAR", false));
        assertThat(result.rows()).containsExactly(List.of(1, "a@x.io"), List.of(2, "b@x.io"));
        assertThat(result.rowCount()).isEqualTo(2);
        assertThat(result.truncated()).isFalse();
        assertThat(result.appliedMaskingPolicyIds()).isEmpty();
    }

    @Test
    void truncatesAtMaxRowsWhenASentinelRowExists() throws SQLException {
        var result = mapper.materialize(
                resultSet(List.of(List.of(1, "a"), List.of(2, "b"), List.of(3, "c"))),
                2, CLOCK.instant(), CLOCK, List.of(), List.of());
        assertThat(result.rows()).hasSize(2);
        assertThat(result.rowCount()).isEqualTo(2);
        assertThat(result.truncated()).isTrue();
    }

    @Test
    void masksColumnWithDirectiveAndFlagsIt() throws SQLException {
        var policyId = UUID.randomUUID();
        var result = mapper.materialize(
                resultSet(List.of(List.of(1, "alice@example.com"))),
                10, CLOCK.instant(), CLOCK, List.of(),
                List.of(new ColumnMaskDirective("email", MaskingStrategy.EMAIL, Map.of(), policyId)));
        assertThat(result.rows().get(0).get(1)).isEqualTo("a***@example.com");
        assertThat(result.columns().get(1).restricted()).isTrue();
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(policyId);
    }

    @Test
    void appliesPartialMaskParams() throws SQLException {
        var result = mapper.materialize(
                resultSet(List.of(List.of(1, "123456789"))),
                10, CLOCK.instant(), CLOCK, List.of(),
                List.of(new ColumnMaskDirective("email", MaskingStrategy.PARTIAL,
                        Map.of("visible_suffix", "2"), UUID.randomUUID())));
        assertThat(result.rows().get(0).get(1)).isEqualTo("*******89");
    }

    @Test
    void restrictedColumnWithoutDirectiveIsFullyMasked() throws SQLException {
        var result = mapper.materialize(
                resultSet(List.of(List.of(1, "secret"))),
                10, CLOCK.instant(), CLOCK, List.of("email"), List.of());
        assertThat(result.rows().get(0).get(1)).isEqualTo(ColumnMasker.FULL_MASK);
        assertThat(result.columns().get(1).restricted()).isTrue();
        assertThat(result.appliedMaskingPolicyIds()).isEmpty();
    }

    @Test
    void directiveWinsOverRestrictedEntryForTheSameColumn() throws SQLException {
        var result = mapper.materialize(
                resultSet(List.of(List.of(1, "alice@example.com"))),
                10, CLOCK.instant(), CLOCK, List.of("email"),
                List.of(new ColumnMaskDirective("email", MaskingStrategy.EMAIL, Map.of(),
                        UUID.randomUUID())));
        assertThat(result.rows().get(0).get(1)).isEqualTo("a***@example.com");
    }

    @Test
    void matchesMaskRefsByLastSegmentCaseInsensitively() throws SQLException {
        var result = mapper.materialize(
                resultSet(List.of(List.of(1, "secret"))),
                10, CLOCK.instant(), CLOCK, List.of("public.users.EMAIL"), List.of());
        assertThat(result.rows().get(0).get(1)).isEqualTo(ColumnMasker.FULL_MASK);
    }

    @Test
    void nullCellsPassThroughUnmasked() throws SQLException {
        var rows = new java.util.ArrayList<List<Object>>();
        rows.add(java.util.Arrays.asList(1, null));
        var result = mapper.materialize(resultSet(rows),
                10, CLOCK.instant(), CLOCK, List.of("email"), List.of());
        assertThat(result.rows().get(0).get(1)).isNull();
    }

    // ---- what the statement says (SnowflakeMaskScan) -------------------------------------------

    private static final SnowflakeQueryParser PARSER =
            new SnowflakeQueryParser(TestMessages.keyEcho());

    private SnowflakeMaskScan.Plan plan(String sql, List<String> restricted,
                                        List<ColumnMaskDirective> masks) {
        return SnowflakeMaskScan.plan(PARSER.parseStatement(sql), restricted, masks);
    }

    @Test
    void anAliasedColumnTakesTheMaskOfTheColumnItCarries() throws SQLException {
        var emailPolicy = UUID.randomUUID();
        var idPolicy = UUID.randomUUID();
        var masks = List.of(
                new ColumnMaskDirective("users.email", MaskingStrategy.EMAIL, Map.of(), emailPolicy),
                new ColumnMaskDirective("users.id", MaskingStrategy.FULL, Map.of(), idPolicy));
        // The result's labels are ID and EMAIL; the statement puts email under ID.
        var result = mapper.materialize(
                resultSet(List.of(List.of("alice@example.com", "x"))),
                10, CLOCK.instant(), CLOCK, List.of(), masks,
                plan("SELECT email AS id, name AS email FROM users", List.of(), masks));
        assertThat(result.rows().get(0)).containsExactly("a***@example.com", "***");
        assertThat(result.columns()).allSatisfy(c -> assertThat(c.restricted()).isTrue());
        assertThat(result.appliedMaskingPolicyIds()).containsExactlyInAnyOrder(emailPolicy);
    }

    /** A dynamic PIVOT's labels are the values it found, so the columns go by position. */
    @Test
    void aDynamicPivotOverAMaskedColumnShowsNeitherItsValuesNorItsLabels() throws SQLException {
        var policyId = UUID.randomUUID();
        var masks = List.of(new ColumnMaskDirective("users.email", MaskingStrategy.EMAIL, Map.of(),
                policyId));
        var result = mapper.materialize(
                resultSet(List.of(List.of(1, 2))),
                10, CLOCK.instant(), CLOCK, List.of(), masks,
                plan("SELECT * FROM users PIVOT(COUNT(id) FOR email IN (ANY))", List.of(), masks));

        assertThat(result.columns()).extracting(ResultColumn::name)
                .containsExactly("COLUMN_1", "COLUMN_2");
        assertThat(result.rows().get(0))
                .containsExactly(ColumnMasker.FULL_MASK, ColumnMasker.FULL_MASK);
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(policyId);
    }

    @Test
    void aComputedColumnIsFullyMaskedAndReportsThePolicy() throws SQLException {
        var policyId = UUID.randomUUID();
        var masks = List.of(new ColumnMaskDirective("users.email", MaskingStrategy.EMAIL, Map.of(),
                policyId));
        var result = mapper.materialize(
                resultSet(List.of(List.of(1, "ALICE@EXAMPLE.COM"))),
                10, CLOCK.instant(), CLOCK, List.of(), masks,
                plan("SELECT id, upper(email) AS email FROM users", List.of(), masks));
        assertThat(result.rows().get(0)).containsExactly(1, ColumnMasker.FULL_MASK);
        assertThat(result.columns().get(0).restricted()).isFalse();
        assertThat(result.columns().get(1).restricted()).isTrue();
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(policyId);
    }

    @Test
    void aCarriedRestrictedColumnIsFullyMaskedWithoutAPolicy() throws SQLException {
        var restricted = List.of("users.address");
        var result = mapper.materialize(
                resultSet(List.of(List.of("a@x.io", "b"))),
                10, CLOCK.instant(), CLOCK, restricted, List.of(),
                plan("SELECT address AS id, name AS email FROM users", restricted, List.of()));
        assertThat(result.rows().get(0)).containsExactly(ColumnMasker.FULL_MASK, "b");
        assertThat(result.appliedMaskingPolicyIds()).isEmpty();
    }

    @Test
    void aResultThePlanCannotPlaceIsFullyMaskedAndReportsEveryPolicy() throws SQLException {
        var policyId = UUID.randomUUID();
        var masks = List.of(new ColumnMaskDirective("users.email", MaskingStrategy.EMAIL, Map.of(),
                policyId));
        var plan = plan("SELECT * FROM (SELECT upper(email) FROM users) d", List.of(), masks);
        var rows = new java.util.ArrayList<List<Object>>();
        rows.add(java.util.Arrays.asList(null, "ALICE@EXAMPLE.COM"));
        var result = mapper.materialize(resultSet(rows), 10, CLOCK.instant(), CLOCK, List.of(),
                masks, plan);
        assertThat(result.rows().get(0)).containsExactly(null, ColumnMasker.FULL_MASK);
        assertThat(result.columns()).allSatisfy(c -> assertThat(c.restricted()).isTrue());
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(policyId);
    }

    @Test
    void aPlanThatSaysNothingLeavesTheLabelInCharge() throws SQLException {
        var policyId = UUID.randomUUID();
        var masks = List.of(new ColumnMaskDirective("users.email", MaskingStrategy.EMAIL, Map.of(),
                policyId));
        var result = mapper.materialize(
                resultSet(List.of(List.of(1, "alice@example.com"))),
                10, CLOCK.instant(), CLOCK, List.of(), masks,
                plan("SELECT * FROM users", List.of(), masks));
        assertThat(result.rows().get(0)).containsExactly(1, "a***@example.com");
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(policyId);
    }

    @Test
    void unmatchedRefsMaskNothing() throws SQLException {
        var result = mapper.materialize(
                resultSet(List.of(List.of(1, "plain"))),
                10, CLOCK.instant(), CLOCK, List.of("other_col"),
                List.of(new ColumnMaskDirective("also_other", MaskingStrategy.FULL, Map.of(),
                        UUID.randomUUID())));
        assertThat(result.rows().get(0)).containsExactly(1, "plain");
        assertThat(result.columns()).allSatisfy(c -> assertThat(c.restricted()).isFalse());
    }

    // ---- a field inside the column's value --------------------------------------------------------

    /** One row of one column called PROFILE, of the given type, holding {@code value}. */
    private static ResultSet profile(String typeName, Object value) throws SQLException {
        var metaData = mock(ResultSetMetaData.class);
        when(metaData.getColumnCount()).thenReturn(1);
        when(metaData.getColumnLabel(1)).thenReturn("PROFILE");
        when(metaData.getColumnType(1)).thenReturn(Types.VARCHAR);
        when(metaData.getColumnTypeName(1)).thenReturn(typeName);
        var resultSet = mock(ResultSet.class);
        when(resultSet.getMetaData()).thenReturn(metaData);
        when(resultSet.next()).thenReturn(true, false);
        when(resultSet.getObject(1)).thenReturn(value);
        return resultSet;
    }

    private Object profileCell(String typeName, Object value, List<String> restricted,
                               List<ColumnMaskDirective> masks) throws SQLException {
        return mapper.materialize(profile(typeName, value), 10, CLOCK.instant(), CLOCK,
                restricted, masks).rows().get(0).get(0);
    }

    @Test
    void aReferenceThatGoesOnPastTheColumnMasksTheFieldInsideItsValue() throws SQLException {
        var policyId = UUID.randomUUID();
        var masks = List.of(new ColumnMaskDirective("DB.PUBLIC.USERS.\"PROFILE\".ssn",
                MaskingStrategy.FULL, Map.of(), policyId));
        var result = mapper.materialize(
                profile("VARIANT", "{\n  \"name\": \"Ann\",\n  \"ssn\": \"123-45-6789\"\n}"),
                10, CLOCK.instant(), CLOCK, List.of(), masks);

        assertThat(result.rows().get(0)).containsExactly("{\"name\":\"Ann\",\"ssn\":\"***\"}");
        assertThat(result.columns().get(0).restricted()).isTrue();
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(policyId);
    }

    @Test
    void aRestrictedEntryMayNameAFieldToo() throws SQLException {
        assertThat(profileCell("VARIANT", "{\"ssn\":\"1\",\"n\":2}", List.of("users.profile.ssn"),
                List.of())).isEqualTo("{\"ssn\":\"***\",\"n\":2}");
    }

    @Test
    void aMaskOnTheColumnItselfWinsOverOneOnAFieldOfIt() throws SQLException {
        var masks = List.of(
                new ColumnMaskDirective("users.profile.ssn", MaskingStrategy.PARTIAL, Map.of(),
                        UUID.randomUUID()),
                new ColumnMaskDirective("users.profile", MaskingStrategy.FULL, Map.of(),
                        UUID.randomUUID()));
        assertThat(profileCell("VARIANT", "{\"ssn\":\"1\"}", List.of(), masks))
                .isEqualTo(ColumnMasker.FULL_MASK);
    }

    @Test
    void everyFieldMaskOnAColumnIsApplied() throws SQLException {
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        var masks = List.of(
                new ColumnMaskDirective("users.profile.ssn", MaskingStrategy.FULL, Map.of(), first),
                new ColumnMaskDirective("profile.card.number", MaskingStrategy.FULL, Map.of(),
                        second),
                new ColumnMaskDirective("users.profile.absent", MaskingStrategy.FULL, Map.of(),
                        UUID.randomUUID()));
        var result = mapper.materialize(
                profile("OBJECT", "{\"ssn\":\"1\",\"card\":{\"number\":\"4\",\"kind\":\"v\"}}"),
                10, CLOCK.instant(), CLOCK, List.of(), masks);

        assertThat(result.rows().get(0)).containsExactly(
                "{\"ssn\":\"***\",\"card\":{\"number\":\"***\",\"kind\":\"v\"}}");
        // The policy whose field is not in the value masked nothing and is not reported.
        assertThat(result.appliedMaskingPolicyIds()).containsExactlyInAnyOrder(first, second);
    }

    @Test
    void aValueWithoutTheFieldIsLeftAloneAndTheColumnIsNotFlagged() throws SQLException {
        var masks = List.of(new ColumnMaskDirective("users.profile.ssn", MaskingStrategy.FULL,
                Map.of(), UUID.randomUUID()));
        for (Object value : new Object[] {"{\"name\":\"Ann\"}", "plain text", "", 42, true,
                java.sql.Timestamp.from(CLOCK.instant()), new byte[] {1}}) {
            var result = mapper.materialize(profile("VARIANT", value), 10, CLOCK.instant(), CLOCK,
                    List.of(), masks);
            assertThat(result.rows().get(0).get(0)).isSameAs(value);
            assertThat(result.columns().get(0).restricted()).isFalse();
            assertThat(result.appliedMaskingPolicyIds()).isEmpty();
        }
        assertThat(profileCell("VARIANT", null, List.of(), masks)).isNull();
    }

    @Test
    void aValueThePathCannotBeFollowedThroughIsMaskedWhole() throws SQLException {
        var policyId = UUID.randomUUID();
        var masks = List.of(new ColumnMaskDirective("users.profile.ssn", MaskingStrategy.PARTIAL,
                Map.of(), policyId));
        // Not strict JSON, an object the driver did not render as text, and a structured column
        // whose text opens no document.
        assertThat(profileCell("VARIANT", "{ssn: 1}", List.of(), masks))
                .isEqualTo(ColumnMasker.FULL_MASK);
        assertThat(profileCell("OBJECT", Map.of("ssn", "1"), List.of(), masks))
                .isEqualTo(ColumnMasker.FULL_MASK);
        assertThat(profileCell("OBJECT", "ssn=1", List.of(), masks))
                .isEqualTo(ColumnMasker.FULL_MASK);
        assertThat(profileCell("ARRAY", "ssn=1", List.of(), masks))
                .isEqualTo(ColumnMasker.FULL_MASK);
        // A VARIANT built by PARSE_XML prints as markup; a text column holding markup is no document.
        assertThat(profileCell("VARIANT", "<profile><ssn>1</ssn></profile>", List.of(), masks))
                .isEqualTo(ColumnMasker.FULL_MASK);
        assertThat(profileCell("VARCHAR", "<p>ssn</p>", List.of(), masks)).isEqualTo("<p>ssn</p>");
        var result = mapper.materialize(profile("VARIANT", "{ssn: 1}"), 10, CLOCK.instant(), CLOCK,
                List.of(), masks);
        assertThat(result.columns().get(0).restricted()).isTrue();
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(policyId);
    }

    @Test
    void aColumnTheStatementRenamesKeepsTheMaskOnItsField() throws SQLException {
        var policyId = UUID.randomUUID();
        var masks = List.of(new ColumnMaskDirective("users.details.ssn", MaskingStrategy.FULL,
                Map.of(), policyId));
        var plan = plan("SELECT details AS profile FROM users", List.of(), masks);
        var result = mapper.materialize(profile("VARIANT", "{\"ssn\":\"1\"}"), 10, CLOCK.instant(),
                CLOCK, List.of(), masks, plan);

        assertThat(result.rows().get(0)).containsExactly("{\"ssn\":\"***\"}");
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(policyId);
    }
}
