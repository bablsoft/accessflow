package com.bablsoft.accessflow.engine.neo4j;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class Neo4jResultMapperTest {

    private final Neo4jResultMapper mapper = new Neo4jResultMapper();
    private static final UUID POLICY = UUID.randomUUID();

    /** A node as {@link Neo4jValueConverter} hands it over. */
    private static Neo4jValueConverter.Entity node(String label, Map<String, Object> properties) {
        var node = new LinkedHashMap<String, Object>();
        node.put("_elementId", "4:abc:1");
        node.put(Neo4jResultMapper.LABELS_KEY, List.of(label));
        node.putAll(properties);
        return new Neo4jValueConverter.Entity(Set.of(label.toLowerCase(Locale.ROOT)), node);
    }

    @Test
    void labelQualifiedMaskRedactsOnlyMatchingPropertyInsideNode() {
        var user = node("User", Map.of("email", "alice@example.com", "name", "Alice"));
        var result = mapper.materialize(List.of("u"), List.of(List.of(user)), 100, Duration.ZERO,
                List.of(), List.of(new ColumnMaskDirective("User.email", MaskingStrategy.EMAIL,
                        Map.of(), POLICY)));

        @SuppressWarnings("unchecked")
        var masked = (Map<String, Object>) result.rows().get(0).get(0);
        assertThat(masked.get("email")).isEqualTo("a***@example.com");
        assertThat(masked.get("name")).isEqualTo("Alice");
        assertThat(result.columns().get(0).restricted()).isTrue();
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(POLICY);
    }

    @Test
    void doesNotMaskNodeOfADifferentLabel() {
        var account = node("Account", Map.of("email", "ops@example.com"));
        var result = mapper.materialize(List.of("a"), List.of(List.of(account)), 100, Duration.ZERO,
                List.of(), List.of(new ColumnMaskDirective("User.email", MaskingStrategy.FULL,
                        Map.of(), POLICY)));

        @SuppressWarnings("unchecked")
        var node = (Map<String, Object>) result.rows().get(0).get(0);
        assertThat(node.get("email")).isEqualTo("ops@example.com");
        assertThat(result.columns().get(0).restricted()).isFalse();
    }

    @Test
    void barePropertyMaskRedactsScalarColumnAndNestedProperty() {
        var profile = new LinkedHashMap<String, Object>();
        profile.put("ssn", "123-45-6789");
        var result = mapper.materialize(List.of("ssn", "p"),
                List.of(List.of("999-99-9999", profile)), 100, Duration.ZERO,
                List.of(), List.of(new ColumnMaskDirective("ssn", MaskingStrategy.FULL, Map.of(), POLICY)));

        assertThat(result.rows().get(0).get(0)).isEqualTo("***");
        @SuppressWarnings("unchecked")
        var nested = (Map<String, Object>) result.rows().get(0).get(1);
        assertThat(nested.get("ssn")).isEqualTo("***");
    }

    private static final List<ColumnMaskDirective> USER_EMAIL = List.of(
            new ColumnMaskDirective("User.email", MaskingStrategy.FULL, Map.of(), POLICY));

    private Object maskedCell(String column, Object value, List<ColumnMaskDirective> masks) {
        var result = mapper.materialize(List.of(column), List.of(List.of(value)), 100,
                Duration.ZERO, List.of(), masks);
        assertThat(result.columns().get(0).restricted()).as(column).isTrue();
        assertThat(result.appliedMaskingPolicyIds()).as(column).containsExactly(POLICY);
        return result.rows().get(0).get(0);
    }

    @Test
    void masksAScalarColumnNamedAfterThePropertyAccess() {
        // Neo4j names an unaliased RETURN u.email column "u.email".
        assertThat(List.of("u.email", "u . email", "u.`email`", "U.EMAIL", "toUpper(u.email)"))
                .allSatisfy(column -> {
                    assertThat(maskedCell(column, "ada@x.io", USER_EMAIL)).isEqualTo("***");
                    assertThat(maskedCell(column, "ada@x.io", List.of(new ColumnMaskDirective(
                            "email", MaskingStrategy.FULL, Map.of(), POLICY)))).isEqualTo("***");
                });
    }

    @Test
    void masksScalarsCollectedIntoAListUnderAColumnThatReadsTheProperty() {
        assertThat(maskedCell("collect(u.email)", List.of("ada@x.io", "bo@x.io"), USER_EMAIL))
                .isEqualTo(List.of("***", "***"));
        assertThat(maskedCell("[[u.email]]", List.of(List.of("ada@x.io")), USER_EMAIL))
                .isEqualTo(List.of(List.of("***")));
        assertThat(maskedCell("{a: u.email}", Map.of("a", "ada@x.io"), USER_EMAIL))
                .isEqualTo(Map.of("a", "***"));
    }

    @Test
    void aMapWithoutLabelsMayBeOfAnyLabel() {
        // properties(u) and u{.*} return the node's properties with nothing saying whose they are.
        var properties = new LinkedHashMap<String, Object>();
        properties.put("email", "ada@x.io");
        properties.put("name", "Ada");
        var expected = Map.of("email", "***", "name", "Ada");
        assertThat(maskedCell("properties(u)", properties, USER_EMAIL)).isEqualTo(expected);
        assertThat(maskedCell("u", properties, USER_EMAIL)).isEqualTo(expected);
        assertThat(maskedCell("collect(properties(u))", List.of(properties), USER_EMAIL))
                .isEqualTo(List.of(expected));
    }

    @Test
    void aMapThatClaimsLabelsIsStillAPlainMap() {
        // RETURN u{.*, _labels: ['Other']} — only the converter can say what a node is.
        var spoofed = new LinkedHashMap<String, Object>();
        spoofed.put(Neo4jResultMapper.LABELS_KEY, List.of("Other"));
        spoofed.put("email", "ada@x.io");
        assertThat(((Map<?, ?>) maskedCell("u", spoofed, USER_EMAIL)).get("email")).isEqualTo("***");
    }

    @Test
    void aPropertyCalledLabelsDoesNotChangeWhatANodeIs() {
        var node = new LinkedHashMap<String, Object>();
        node.put(Neo4jResultMapper.LABELS_KEY, List.of("Other"));
        node.put("email", "ada@x.io");
        var user = new Neo4jValueConverter.Entity(Set.of("user"), node);
        assertThat(((Map<?, ?>) maskedCell("u", user, USER_EMAIL)).get("email")).isEqualTo("***");
    }

    @Test
    void leavesColumnsThatDoNotReadTheMaskedPropertyAlone() {
        var result = mapper.materialize(List.of("u.name", "collect(u.name)", "email_count", "1.5"),
                List.of(List.of("Ada", List.of("Ada"), 3, 1.5)), 100, Duration.ZERO, List.of(),
                USER_EMAIL);
        assertThat(result.rows().get(0)).containsExactly("Ada", List.of("Ada"), 3, 1.5);
        assertThat(result.columns()).allSatisfy(column -> assertThat(column.restricted()).isFalse());
        assertThat(result.appliedMaskingPolicyIds()).isEmpty();
    }

    @Test
    void aNodeUnderAColumnThatReadsThePropertyKeepsItsOwnLabelRule() {
        var account = node("Account", Map.of("email", "ops@example.com"));
        var result = mapper.materialize(List.of("[a, u.email]"),
                List.of(List.of(List.of(account, "ada@x.io"))), 100, Duration.ZERO, List.of(),
                USER_EMAIL);
        var list = (List<?>) result.rows().get(0).get(0);
        assertThat(((Map<?, ?>) list.get(0)).get("email")).isEqualTo("ops@example.com");
        assertThat(list.get(1)).isEqualTo("***");
    }

    @Test
    void restrictedColumnsDefaultToFullMask() {
        var user = node("User", Map.of("email", "alice@example.com"));
        var result = mapper.materialize(List.of("u"), List.of(List.of(user)), 100, Duration.ZERO,
                List.of("User.email"), List.of());

        @SuppressWarnings("unchecked")
        var masked = (Map<String, Object>) result.rows().get(0).get(0);
        assertThat(masked.get("email")).isEqualTo("***");
    }

    @Test
    void leavesUnmatchedValuesUntouched() {
        var result = mapper.materialize(List.of("n"), List.of(List.of("Alice")), 100, Duration.ZERO,
                List.of(), List.of());
        assertThat(result.rows().get(0).get(0)).isEqualTo("Alice");
        assertThat(result.columns().get(0).restricted()).isFalse();
        assertThat(result.appliedMaskingPolicyIds()).isEmpty();
    }

    @Test
    void marksTruncationBeyondMaxRows() {
        var rows = List.of(List.<Object>of("a"), List.<Object>of("b"), List.<Object>of("c"));
        var result = mapper.materialize(List.of("n"), rows, 2, Duration.ZERO, List.of(), List.of());
        assertThat(result.truncated()).isTrue();
        assertThat(result.rows()).hasSize(2);
        assertThat(result.rowCount()).isEqualTo(2);
    }

    @Test
    void reportsColumnTypeNames() {
        var node = node("User", Map.of());
        var result = mapper.materialize(List.of("n", "u"),
                List.of(List.of(42, node)), 100, Duration.ZERO, List.of(), List.of());
        assertThat(result.columns().get(0).typeName()).isEqualTo("number");
        assertThat(result.columns().get(1).typeName()).isEqualTo("node");
    }

    @Test
    void aNullInsideAListOrAMapIsKeptAsNull() {
        var names = new ArrayList<Object>();
        names.add(null);
        names.add("Ada");
        var profile = new LinkedHashMap<String, Object>();
        profile.put("name", "Ada");
        profile.put("missing", null);
        profile.put("tags", names);
        var result = mapper.materialize(List.of("names", "profile"), List.of(List.of(names, profile)), 100,
                Duration.ZERO, List.of(), List.of());

        assertThat(result.rows().get(0).get(0)).isEqualTo(names);
        assertThat(result.rows().get(0).get(1)).isEqualTo(profile);
    }
}
