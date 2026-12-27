package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import org.junit.jupiter.api.Test;

import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ColumnMaskResolverTest {

    private record Col(String schema, String table, String label) {}

    private static ResultSetMetaData metadata(Col... cols) throws SQLException {
        var md = mock(ResultSetMetaData.class);
        when(md.getColumnCount()).thenReturn(cols.length);
        for (int i = 0; i < cols.length; i++) {
            int idx = i + 1;
            when(md.getSchemaName(idx)).thenReturn(cols[i].schema());
            when(md.getTableName(idx)).thenReturn(cols[i].table());
            when(md.getColumnLabel(idx)).thenReturn(cols[i].label());
        }
        return md;
    }

    @Test
    void restrictedColumnDefaultsToFullMaskWithNoPolicyId() throws SQLException {
        var md = metadata(new Col("public", "users", "ssn"));
        var resolver = ColumnMaskResolver.build(md, List.of("public.users.ssn"), List.of());

        assertThat(resolver.isMasked(1)).isTrue();
        assertThat(resolver.maskFor(1).strategy()).isEqualTo(MaskingStrategy.FULL);
        assertThat(resolver.maskFor(1).policyId()).isNull();
        assertThat(resolver.appliedPolicyIds()).isEmpty();
    }

    @Test
    void unmatchedColumnHasNoMask() throws SQLException {
        var md = metadata(new Col("public", "users", "name"));
        var resolver = ColumnMaskResolver.build(md, List.of("public.users.ssn"), List.of());

        assertThat(resolver.isMasked(1)).isFalse();
        assertThat(resolver.maskFor(1)).isNull();
    }

    @Test
    void directiveAppliesStrategyAndTracksPolicyId() throws SQLException {
        var md = metadata(new Col("public", "users", "email"));
        var policyId = UUID.randomUUID();
        var directive = new ColumnMaskDirective("public.users.email", MaskingStrategy.EMAIL,
                Map.of(), policyId);

        var resolver = ColumnMaskResolver.build(md, List.of(), List.of(directive));

        assertThat(resolver.maskFor(1).strategy()).isEqualTo(MaskingStrategy.EMAIL);
        assertThat(resolver.appliedPolicyIds()).containsExactly(policyId);
    }

    @Test
    void explicitDirectiveWinsOverRestrictedFullDefault() throws SQLException {
        var md = metadata(new Col("public", "users", "email"));
        var policyId = UUID.randomUUID();
        var directive = new ColumnMaskDirective("email", MaskingStrategy.EMAIL, Map.of(), policyId);

        var resolver = ColumnMaskResolver.build(md, List.of("public.users.email"),
                List.of(directive));

        assertThat(resolver.maskFor(1).strategy()).isEqualTo(MaskingStrategy.EMAIL);
        assertThat(resolver.maskFor(1).policyId()).isEqualTo(policyId);
    }

    @Test
    void mostSpecificDirectiveWinsAmongMatches() throws SQLException {
        var md = metadata(new Col("public", "users", "email"));
        var bareId = UUID.randomUUID();
        var fullId = UUID.randomUUID();
        var bare = new ColumnMaskDirective("email", MaskingStrategy.HASH, Map.of(), bareId);
        var full = new ColumnMaskDirective("public.users.email", MaskingStrategy.EMAIL, Map.of(),
                fullId);

        var resolver = ColumnMaskResolver.build(md, List.of(), List.of(bare, full));

        assertThat(resolver.maskFor(1).policyId()).isEqualTo(fullId);
        assertThat(resolver.maskFor(1).strategy()).isEqualTo(MaskingStrategy.EMAIL);
    }

    @Test
    void bareColumnMatchesWhenDriverOmitsTableMetadata() throws SQLException {
        var md = metadata(new Col(null, null, "email"));
        var directive = new ColumnMaskDirective("public.users.email", MaskingStrategy.HASH,
                Map.of(), UUID.randomUUID());

        var resolver = ColumnMaskResolver.build(md, List.of(), List.of(directive));

        assertThat(resolver.maskFor(1).strategy()).isEqualTo(MaskingStrategy.HASH);
    }

    @Test
    void blankColumnLabelIsSkipped() throws SQLException {
        var md = mock(ResultSetMetaData.class);
        when(md.getColumnCount()).thenReturn(1);
        when(md.getSchemaName(1)).thenReturn(null);
        when(md.getTableName(1)).thenReturn(null);
        when(md.getColumnLabel(1)).thenReturn("");
        when(md.getColumnName(1)).thenReturn("");

        var resolver = ColumnMaskResolver.build(md, List.of("anything"), List.of());

        assertThat(resolver.isMasked(1)).isFalse();
    }

    @Test
    void ignoresBlankAndNullEntries() throws SQLException {
        var md = metadata(new Col("public", "users", "email"));
        var directive = new ColumnMaskDirective("  ", MaskingStrategy.HASH, Map.of(),
                UUID.randomUUID());

        var resolver = ColumnMaskResolver.build(md, List.of("", "  "), List.of(directive));

        assertThat(resolver.isMasked(1)).isFalse();
    }

    // ---- statement-derived masks ---------------------------------------------------------------

    private static final UUID SSN_POLICY = UUID.randomUUID();
    private static final ColumnMaskDirective SSN_PARTIAL = new ColumnMaskDirective(
            "public.users.ssn", MaskingStrategy.PARTIAL, Map.of("visible_suffix", "2"), SSN_POLICY);

    private static ColumnMaskResolver resolve(String sql, List<String> restricted,
                                              List<ColumnMaskDirective> directives, Col... cols)
            throws SQLException {
        return ColumnMaskResolver.build(metadata(cols), restricted, directives,
                StatementMaskAnalyzer.plan(sql, restricted, directives));
    }

    @Test
    void anAliasedColumnTakesThePolicyOfTheColumnItReads() throws SQLException {
        var resolver = resolve("SELECT id, ssn AS x FROM users", List.of(), List.of(SSN_PARTIAL),
                new Col("public", "users", "id"), new Col("public", "users", "x"));

        assertThat(resolver.isMasked(1)).isFalse();
        assertThat(resolver.maskFor(2).strategy()).isEqualTo(MaskingStrategy.PARTIAL);
        assertThat(resolver.maskFor(2).params()).containsEntry("visible_suffix", "2");
        assertThat(resolver.appliedPolicyIds()).containsExactly(SSN_POLICY);
    }

    @Test
    void aComputedValueIsFullyMaskedAndStillNamesItsPolicy() throws SQLException {
        var resolver = resolve("SELECT upper(ssn) FROM users", List.of(), List.of(SSN_PARTIAL),
                new Col(null, null, "upper"));

        assertThat(resolver.maskFor(1).strategy()).isEqualTo(MaskingStrategy.FULL);
        assertThat(resolver.maskFor(1).policyId()).isNull();
        assertThat(resolver.appliedPolicyIds()).containsExactly(SSN_POLICY);
    }

    @Test
    void aComputedValueReturnedUnderTheColumnsOwnNameIsNotGivenItsStrategy() throws SQLException {
        var resolver = resolve("SELECT substr(ssn, 1, 5) AS ssn FROM users", List.of(),
                List.of(SSN_PARTIAL), new Col(null, null, "ssn"));

        assertThat(resolver.maskFor(1).strategy()).isEqualTo(MaskingStrategy.FULL);
    }

    @Test
    void aColumnUnderItsOwnNameKeepsTheMetadataMatch() throws SQLException {
        var hr = new ColumnMaskDirective("hr.users.ssn", MaskingStrategy.HASH, Map.of(),
                UUID.randomUUID());
        var resolver = resolve("SELECT ssn FROM users", List.of(), List.of(SSN_PARTIAL, hr),
                new Col("hr", "users", "ssn"));

        // The statement cannot say which schema's users it read; the driver can.
        assertThat(resolver.maskFor(1).strategy()).isEqualTo(MaskingStrategy.HASH);
        assertThat(resolver.appliedPolicyIds()).containsExactly(hr.policyId());
    }

    @Test
    void anAliasCannotBorrowALooserPolicy() throws SQLException {
        var phone = new ColumnMaskDirective("public.users.phone", MaskingStrategy.PARTIAL,
                Map.of("visible_suffix", "8"), UUID.randomUUID());
        var ssn = new ColumnMaskDirective("public.users.ssn", MaskingStrategy.FULL, Map.of(),
                SSN_POLICY);
        var resolver = resolve("SELECT ssn AS phone FROM users", List.of(), List.of(phone, ssn),
                new Col("public", "users", "phone"));

        assertThat(resolver.maskFor(1).strategy()).isEqualTo(MaskingStrategy.FULL);
        assertThat(resolver.appliedPolicyIds()).containsExactly(SSN_POLICY);
    }

    @Test
    void anAliasedRestrictedColumnIsFullyMasked() throws SQLException {
        var resolver = resolve("SELECT salary AS pay FROM users", List.of("public.users.salary"),
                List.of(), new Col("public", "users", "pay"));

        assertThat(resolver.maskFor(1).strategy()).isEqualTo(MaskingStrategy.FULL);
        assertThat(resolver.appliedPolicyIds()).isEmpty();
    }

    @Test
    void theMostSpecificDirectiveOnTheColumnReadWins() throws SQLException {
        var bare = new ColumnMaskDirective("ssn", MaskingStrategy.HASH, Map.of(), UUID.randomUUID());
        var resolver = resolve("SELECT ssn AS x FROM users", List.of("public.users.ssn"),
                List.of(bare, SSN_PARTIAL), new Col(null, null, "x"));

        assertThat(resolver.maskFor(1).strategy()).isEqualTo(MaskingStrategy.PARTIAL);
    }

    @Test
    void equallySpecificDirectivesThatDisagreeFallBackToFull() throws SQLException {
        var other = new ColumnMaskDirective("audit.users.ssn", MaskingStrategy.HASH, Map.of(),
                UUID.randomUUID());
        var same = new ColumnMaskDirective("hr.users.ssn", MaskingStrategy.PARTIAL,
                Map.of("visible_suffix", "2"), UUID.randomUUID());
        var disagreeing = resolve("SELECT ssn AS x FROM users", List.of(),
                List.of(SSN_PARTIAL, other), new Col(null, null, "x"));
        var agreeing = resolve("SELECT ssn AS x FROM users", List.of(), List.of(SSN_PARTIAL, same),
                new Col(null, null, "x"));

        assertThat(disagreeing.maskFor(1).strategy()).isEqualTo(MaskingStrategy.FULL);
        assertThat(disagreeing.appliedPolicyIds()).hasSize(2);
        assertThat(agreeing.maskFor(1).strategy()).isEqualTo(MaskingStrategy.PARTIAL);
    }

    @Test
    void aColumnThatMayBeEitherOfTwoMaskedColumnsIsFullyMasked() throws SQLException {
        var resolver = resolve("SELECT ssn FROM users UNION ALL SELECT salary FROM users",
                List.of("public.users.salary"), List.of(SSN_PARTIAL), new Col(null, null, "ssn"));

        assertThat(resolver.maskFor(1).strategy()).isEqualTo(MaskingStrategy.FULL);
        assertThat(resolver.appliedPolicyIds()).containsExactly(SSN_POLICY);
    }

    @Test
    void aColumnWithNoLabelIsStillMaskedByTheStatement() throws SQLException {
        var resolver = resolve("SELECT upper(ssn) FROM users", List.of(), List.of(SSN_PARTIAL),
                new Col(null, null, " "));

        assertThat(resolver.maskFor(1).strategy()).isEqualTo(MaskingStrategy.FULL);
    }

    /** A stored result keeps its labels, not the schema and table each column came from. */
    @Test
    void aStoredResultIsMaskedByTheStatementAndByItsLabels() {
        var plan = StatementMaskAnalyzer.plan("SELECT ssn AS x, name, ssn FROM users", List.of(),
                List.of(SSN_PARTIAL));

        var resolver = ColumnMaskResolver.build(java.util.Arrays.asList("X", "name", "SSN"),
                List.of(SSN_PARTIAL), plan);

        assertThat(resolver.maskFor(1).strategy()).isEqualTo(MaskingStrategy.PARTIAL);
        assertThat(resolver.isMasked(2)).isFalse();
        assertThat(resolver.maskFor(3).strategy()).isEqualTo(MaskingStrategy.PARTIAL);
        assertThat(resolver.appliedPolicyIds()).containsExactly(SSN_POLICY);
    }

    @Test
    void aStoredResultWithNoStatementIsMaskedByLabelAlone() {
        var resolver = ColumnMaskResolver.build(java.util.Arrays.asList("ssn", null, "x"),
                List.of(SSN_PARTIAL), StatementMaskPlan.NONE);

        assertThat(resolver.maskFor(1).strategy()).isEqualTo(MaskingStrategy.PARTIAL);
        assertThat(resolver.isMasked(2)).isFalse();
        assertThat(resolver.isMasked(3)).isFalse();
    }
}
