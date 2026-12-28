package com.bablsoft.accessflow.sqlreview.internal.rules;

import com.bablsoft.accessflow.sqlreview.api.SqlReviewSeverity;
import com.bablsoft.accessflow.sqlreview.api.SqlRuleCategory;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.bablsoft.accessflow.sqlreview.internal.rules.RuleTestSupport.apply;
import static com.bablsoft.accessflow.sqlreview.internal.rules.RuleTestSupport.context;
import static org.assertj.core.api.Assertions.assertThat;

class ProtectedTableRuleTest {

    private final ProtectedTableRule rule = new ProtectedTableRule();

    @Test
    void describesItselfWithARequiredGlobsParam() {
        assertThat(rule.ruleId()).isEqualTo("protected_table");
        assertThat(rule.category()).isEqualTo(SqlRuleCategory.DATA_PROTECTION);
        assertThat(rule.defaultSeverity()).isEqualTo(SqlReviewSeverity.BLOCK);
        assertThat(rule.messageArgKeys()).containsExactly("table", "glob");
        assertThat(rule.params()).hasSize(1);
        assertThat(rule.params().get(0).key()).isEqualTo("globs");
        assertThat(rule.params().get(0).required()).isTrue();
        assertThat(rule.params().get(0).defaults()).isEmpty();
    }

    @Test
    void absentOrEmptyGlobsNeverFire() {
        assertThat(apply(rule, "SELECT * FROM payroll.salaries")).isEmpty();
        assertThat(rule.apply(context("SELECT * FROM payroll.salaries"), null)).isEmpty();
        assertThat(rule.apply(context("SELECT * FROM payroll.salaries"), Map.of("globs", List.of()))).isEmpty();
    }

    @Test
    void firesOncePerMatchedTableWithTheFirstMatchingGlob() {
        // "*.audit_log" needs a schema, so the bare "Audit_Log" is the first glob to match audit_log.
        var params = Map.of("globs", List.of("payroll.*", "*.audit_log", "Audit_Log"));
        var findings = rule.apply(context("SELECT s.amount\nFROM \"Payroll\".Salaries s\nJOIN audit_log a ON a.id = s.id"),
                params);
        assertThat(findings).hasSize(2);
        assertThat(findings).extracting(f -> f.args())
                .containsExactlyInAnyOrder(Map.of("table", "audit_log", "glob", "Audit_Log"),
                        Map.of("table", "payroll.salaries", "glob", "payroll.*"));
        assertThat(findings).extracting(f -> f.lineNumber()).containsExactlyInAnyOrder(2, 3);
    }

    @Test
    void aTableNamedLikeADerivedTableAliasIsStillProtected() {
        // The stock finder drops every name equal to any alias in the statement; the proxy
        // parser's set, carried on the context, does not.
        var sql = "SELECT * FROM salaries WHERE EXISTS (SELECT 1 FROM (SELECT 1) AS salaries)";
        var params = Map.of("globs", List.of("salaries"));
        assertThat(rule.apply(context(sql), params)).isEmpty();

        var findings = rule.apply(new SqlRuleContext(0, RuleTestSupport.parse(sql), false, true,
                Set.of("salaries")), params);

        assertThat(findings).singleElement().satisfies(finding -> {
            assertThat(finding.args()).isEqualTo(Map.of("table", "salaries", "glob", "salaries"));
            assertThat(finding.lineNumber()).isEqualTo(1);
        });
    }

    @Test
    void bareGlobMatchesSchemaQualifiedTableAndSubqueriesCount() {
        var params = Map.of("globs", List.of("audit_log"));
        assertThat(rule.apply(context("DELETE FROM public.audit_log"), params)).hasSize(1);
        assertThat(rule.apply(context("SELECT 1 FROM t WHERE EXISTS (SELECT 1 FROM audit_log)"), params)).hasSize(1);
        assertThat(rule.apply(context("SELECT 1 FROM t"), params)).isEmpty();
        assertThat(rule.apply(context("SELECT 1 FROM t"), Map.of("globs", java.util.Arrays.asList(" ", null, "t")))).hasSize(1);
    }

    /** {@code query_to_xml('select * from payroll.salaries', …)} names no table at all. */
    @Test
    void aStatementThatReachesATableItDoesNotNameIsReportedAgainstTheFirstGlob() {
        var sql = "SELECT query_to_xml('select * from payroll.salaries', true, false, '')";
        var params = Map.of("globs", java.util.Arrays.asList(" ", "payroll.*", "audit_log"));
        assertThat(rule.apply(context(sql), params)).isEmpty();

        var findings = rule.apply(new SqlRuleContext(0, RuleTestSupport.parse(sql), false, true,
                Set.of("*")), params);

        assertThat(findings).singleElement().satisfies(finding ->
                assertThat(finding.args()).isEqualTo(Map.of("table", "*", "glob", "payroll.*")));
        assertThat(rule.apply(new SqlRuleContext(0, RuleTestSupport.parse(sql), false, true,
                Set.of("*")), Map.of("globs", java.util.Arrays.asList(" ", null)))).isEmpty();
    }
}
