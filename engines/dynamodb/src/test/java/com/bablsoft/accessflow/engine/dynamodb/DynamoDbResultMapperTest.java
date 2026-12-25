package com.bablsoft.accessflow.engine.dynamodb;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.ColumnMasker;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.ResultColumn;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class DynamoDbResultMapperTest {

    private final DynamoDbResultMapper mapper = new DynamoDbResultMapper();

    private static Map<String, AttributeValue> item(Object... pairs) {
        var map = new java.util.LinkedHashMap<String, AttributeValue>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((String) pairs[i], (AttributeValue) pairs[i + 1]);
        }
        return map;
    }

    private static int columnIndex(List<ResultColumn> columns, String name) {
        for (int i = 0; i < columns.size(); i++) {
            if (columns.get(i).name().equals(name)) {
                return i;
            }
        }
        throw new AssertionError("column not found: " + name);
    }

    @Test
    void convertsScalarsToJsonFriendlyValues() {
        var items = List.of(item("id", AttributeValue.fromS("1"),
                "plays", AttributeValue.fromN("5"),
                "active", AttributeValue.fromBool(true)));
        var result = mapper.materialize(items, 10, Duration.ZERO, List.of(), List.of());
        assertThat(result.columns()).extracting(ResultColumn::name)
                .containsExactly("id", "plays", "active");
        var row = result.rows().get(0);
        assertThat(row.get(columnIndex(result.columns(), "id"))).isEqualTo("1");
        assertThat(row.get(columnIndex(result.columns(), "plays"))).isEqualTo(new BigDecimal("5"));
        assertThat(row.get(columnIndex(result.columns(), "active"))).isEqualTo(true);
    }

    @Test
    void preservesNestedMapsAndLists() {
        var profile = AttributeValue.fromM(Map.of("ssn", AttributeValue.fromS("123"),
                "phone", AttributeValue.fromS("555")));
        var items = List.of(item("id", AttributeValue.fromS("1"), "profile", profile,
                "tags", AttributeValue.fromL(List.of(AttributeValue.fromS("a"), AttributeValue.fromS("b")))));
        var result = mapper.materialize(items, 10, Duration.ZERO, List.of(), List.of());
        var row = result.rows().get(0);
        assertThat(row.get(columnIndex(result.columns(), "profile"))).isInstanceOf(Map.class);
        @SuppressWarnings("unchecked")
        var profileValue = (Map<String, Object>) row.get(columnIndex(result.columns(), "profile"));
        assertThat(profileValue).containsEntry("ssn", "123").containsEntry("phone", "555");
        assertThat(row.get(columnIndex(result.columns(), "tags"))).isEqualTo(List.of("a", "b"));
    }

    @Test
    void restrictedColumnIsFullyMasked() {
        var items = List.of(item("email", AttributeValue.fromS("a@b.com")));
        var result = mapper.materialize(items, 10, Duration.ZERO, List.of("email"), List.of());
        assertThat(result.columns().get(0).restricted()).isTrue();
        assertThat(result.rows().get(0).get(0)).isEqualTo("***");
    }

    @Test
    void appliesEmailMaskDirectiveAndRecordsPolicy() {
        var policyId = UUID.randomUUID();
        var items = List.of(item("email", AttributeValue.fromS("john@example.com")));
        var result = mapper.materialize(items, 10, Duration.ZERO, List.of(),
                List.of(new ColumnMaskDirective("email", MaskingStrategy.EMAIL, Map.of(), policyId)));
        assertThat(result.rows().get(0).get(0)).isEqualTo("j***@example.com");
        assertThat(result.appliedMaskingPolicyIds()).contains(policyId);
    }

    @Test
    void masksNestedLeafByDotPathLeavingSiblingsIntact() {
        var policyId = UUID.randomUUID();
        var profile = AttributeValue.fromM(Map.of("ssn", AttributeValue.fromS("123456789"),
                "phone", AttributeValue.fromS("555-0100")));
        var items = List.of(item("id", AttributeValue.fromS("1"), "profile", profile));
        var result = mapper.materialize(items, 10, Duration.ZERO, List.of(),
                List.of(new ColumnMaskDirective("profile.ssn", MaskingStrategy.FULL, Map.of(), policyId)));
        @SuppressWarnings("unchecked")
        var masked = (Map<String, Object>) result.rows().get(0)
                .get(columnIndex(result.columns(), "profile"));
        assertThat(masked).containsEntry("ssn", "***").containsEntry("phone", "555-0100");
        assertThat(result.appliedMaskingPolicyIds()).contains(policyId);
    }

    @Test
    void tableQualifiedRefMasksTheNestedLeaf() {
        // The form AF-447 tag derivation writes: <table>.<dot-path> (AF-658).
        var profile = AttributeValue.fromM(Map.of("ssn", AttributeValue.fromS("123456789"),
                "phone", AttributeValue.fromS("555-0100")));
        var items = List.of(item("id", AttributeValue.fromS("1"), "profile", profile));
        var result = mapper.materialize(items, 10, Duration.ZERO, List.of(),
                List.of(new ColumnMaskDirective("users.profile.ssn", MaskingStrategy.FULL,
                        Map.of(), null)));
        @SuppressWarnings("unchecked")
        var masked = (Map<String, Object>) result.rows().get(0)
                .get(columnIndex(result.columns(), "profile"));
        assertThat(masked).containsEntry("ssn", "***").containsEntry("phone", "555-0100");
    }

    @Test
    void tableQualifiedRefMasksAWholeTopLevelAttribute() {
        var items = List.of(item("id", AttributeValue.fromS("1"),
                "email", AttributeValue.fromS("ada@example.com")));
        var result = mapper.materialize(items, 10, Duration.ZERO, List.of(),
                List.of(new ColumnMaskDirective("users.email", MaskingStrategy.FULL, Map.of(),
                        null)));
        assertThat(result.rows().get(0).get(columnIndex(result.columns(), "email")))
                .isEqualTo("***");
    }

    @Test
    void anAmbiguousQualifiedRefMasksBothReadings() {
        // orders.profile.email reads equally as (table orders -> profile -> email) and as
        // (schema orders, table profile, column email). The mapper does not know the table name,
        // so it resolves the ambiguity toward masking and redacts both.
        var profile = AttributeValue.fromM(Map.of("email", AttributeValue.fromS("nested@x.io")));
        var items = List.of(item("id", AttributeValue.fromS("1"), "profile", profile,
                "email", AttributeValue.fromS("top@x.io")));
        var result = mapper.materialize(items, 10, Duration.ZERO, List.of(),
                List.of(new ColumnMaskDirective("orders.profile.email", MaskingStrategy.FULL,
                        Map.of(), null)));
        @SuppressWarnings("unchecked")
        var masked = (Map<String, Object>) result.rows().get(0)
                .get(columnIndex(result.columns(), "profile"));
        assertThat(masked).containsEntry("email", "***");
        assertThat(result.rows().get(0).get(columnIndex(result.columns(), "email")))
                .isEqualTo("***");
    }

    @Test
    void aRefWithMoreThanASchemaTableQualifierIsIgnored() {
        var profile = AttributeValue.fromM(Map.of("ssn", AttributeValue.fromS("123456789")));
        var items = List.of(item("id", AttributeValue.fromS("1"), "profile", profile));
        var result = mapper.materialize(items, 10, Duration.ZERO, List.of(),
                List.of(new ColumnMaskDirective("a.b.c.profile.ssn", MaskingStrategy.FULL,
                        Map.of(), null)));
        @SuppressWarnings("unchecked")
        var masked = (Map<String, Object>) result.rows().get(0)
                .get(columnIndex(result.columns(), "profile"));
        assertThat(masked).containsEntry("ssn", "123456789");
    }

    @Test
    void anUnrelatedRefStillMasksNothing() {
        var items = List.of(item("id", AttributeValue.fromS("1"),
                "email", AttributeValue.fromS("ada@example.com")));
        var result = mapper.materialize(items, 10, Duration.ZERO, List.of(),
                List.of(new ColumnMaskDirective("orders.total", MaskingStrategy.FULL, Map.of(),
                        null)));
        assertThat(result.rows().get(0).get(columnIndex(result.columns(), "email")))
                .isEqualTo("ada@example.com");
    }

    @Test
    void detectsTruncationAtMaxRows() {
        var items = List.of(
                item("id", AttributeValue.fromS("1")),
                item("id", AttributeValue.fromS("2")),
                item("id", AttributeValue.fromS("3")));
        var result = mapper.materialize(items, 2, Duration.ZERO, List.of(), List.of());
        assertThat(result.truncated()).isTrue();
        assertThat(result.rowCount()).isEqualTo(2);
        assertThat(result.rows()).hasSize(2);
    }

    @Test
    void unionsHeterogeneousAttributeNames() {
        var items = List.of(
                item("id", AttributeValue.fromS("1"), "a", AttributeValue.fromS("x")),
                item("id", AttributeValue.fromS("2"), "b", AttributeValue.fromS("y")));
        var result = mapper.materialize(items, 10, Duration.ZERO, List.of(), List.of());
        assertThat(result.columns()).extracting(ResultColumn::name).containsExactly("id", "a", "b");
        // Absent attribute renders as null.
        assertThat(result.rows().get(0).get(columnIndex(result.columns(), "b"))).isNull();
    }

    // ---- the statement's plan -------------------------------------------------------------------

    private static final UUID SSN_POLICY = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    private static final UUID PHONE_POLICY = UUID.fromString("00000000-0000-0000-0000-0000000000b2");
    private static final ColumnMaskDirective SSN = new ColumnMaskDirective(
            "Users.ssn", MaskingStrategy.PARTIAL, Map.of("visible_suffix", "4"), SSN_POLICY);
    private static final ColumnMaskDirective PHONE = new ColumnMaskDirective(
            "Users.contact.phone", MaskingStrategy.HASH, Map.of(), PHONE_POLICY);

    private SelectExecutionResult run(String sql, Map<String, AttributeValue> item,
                                      List<String> restricted, ColumnMaskDirective... masks) {
        var statement = new PartiQlQueryParser(TestMessages.keyEcho()).parseStatement(sql);
        var plan = DynamoDbMaskScan.scan(statement, restricted, List.of(masks));
        return mapper.materialize(List.of(item), 10, Duration.ZERO, restricted, List.of(masks), plan);
    }

    private static Object cell(SelectExecutionResult result, String column) {
        return result.rows().get(0).get(columnIndex(result.columns(), column));
    }

    @Test
    void aPathBelowARestrictedAttributeIsMaskedUnderTheKeyItReturnsAs() {
        var result = run("SELECT profile.city, id FROM Users",
                item("city", AttributeValue.fromS("Paris"), "id", AttributeValue.fromS("u1")),
                List.of("Users.profile"));
        assertThat(cell(result, "city")).isEqualTo("***");
        assertThat(cell(result, "id")).isEqualTo("u1");
        assertThat(result.columns().get(columnIndex(result.columns(), "city")).restricted()).isTrue();
        assertThat(result.columns().get(columnIndex(result.columns(), "id")).restricted()).isFalse();
    }

    @Test
    void aPathBelowAMaskedAttributeTakesThatPolicysStrategy() {
        var parent = new ColumnMaskDirective("Users.profile", MaskingStrategy.PARTIAL,
                Map.of("visible_suffix", "2"), SSN_POLICY);
        var result = run("SELECT profile.deep FROM Users",
                item("deep", AttributeValue.fromM(Map.of("ssn", AttributeValue.fromS("123456")))),
                List.of(), parent);
        assertThat(cell(result, "deep")).isEqualTo(Map.of("ssn", ColumnMasker.apply(
                MaskingStrategy.PARTIAL, "123456", Map.of("visible_suffix", "2"))));
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(SSN_POLICY);
    }

    @Test
    void theStatementsMaskWinsOverTheOneTheReturnedKeyBorrows() {
        // The key "ssn" would take the PARTIAL policy on the top-level ssn; the path read is
        // inside the restricted profile.
        var result = run("SELECT profile.ssn FROM Users",
                item("ssn", AttributeValue.fromS("123-45-6789")), List.of("Users.profile"), SSN);
        assertThat(cell(result, "ssn")).isEqualTo("***");
        assertThat(result.appliedMaskingPolicyIds()).isEmpty();
    }

    @Test
    void aMaskBelowTheSelectedPathIsAppliedInsideOnce() {
        var contact = AttributeValue.fromM(Map.of("phone", AttributeValue.fromS("555-0100"),
                "email", AttributeValue.fromS("a@x.io")));
        var result = run("SELECT contact FROM Users", item("contact", contact), List.of(), PHONE);
        @SuppressWarnings("unchecked")
        var masked = (Map<String, Object>) cell(result, "contact");
        assertThat(masked).containsEntry("email", "a@x.io").containsEntry("phone",
                ColumnMasker.apply(MaskingStrategy.HASH,
                        "555-0100", Map.of()));
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(PHONE_POLICY);
    }

    @Test
    void aMaskBelowADeeperSelectedPathIsAppliedInside() {
        var deep = new ColumnMaskDirective("Users.a.b.c.d", MaskingStrategy.FULL, Map.of(),
                PHONE_POLICY);
        var value = AttributeValue.fromM(Map.of("d", AttributeValue.fromS("secret"),
                "e", AttributeValue.fromS("plain")));
        var result = run("SELECT a.b.c FROM Users", item("c", value), List.of(), deep);
        assertThat(cell(result, "c")).isEqualTo(Map.of("d", "***", "e", "plain"));
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(PHONE_POLICY);
    }

    @Test
    void aKeyNoPlainPathAccountsForIsFullyMaskedOnceTheStatementMasksAnything() {
        var result = run("SELECT scores[0], ssn, name FROM Users",
                item("scores[0]", AttributeValue.fromN("7"),
                        "ssn", AttributeValue.fromS("123-45-6789"),
                        "name", AttributeValue.fromS("Ada")), List.of(), SSN);
        assertThat(cell(result, "scores[0]")).isEqualTo("***");
        assertThat(cell(result, "ssn")).isEqualTo(ColumnMasker.apply(MaskingStrategy.PARTIAL, "123-45-6789",
                Map.of("visible_suffix", "4")));
        assertThat(cell(result, "name")).isEqualTo("Ada");
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(SSN_POLICY);
    }

    @Test
    void anIndexedPathThroughAMaskMasksEveryColumn() {
        var result = run("SELECT id, tags[0] FROM Users",
                item("id", AttributeValue.fromS("u1"), "tags[0]", AttributeValue.fromS("secret")),
                List.of("tags"), SSN);
        assertThat(result.rows().get(0)).containsOnly("***");
        assertThat(result.columns()).extracting(ResultColumn::restricted).containsOnly(true);
    }

    @Test
    void aPlanThatMasksAllKeepsNullsAndRecordsItsPolicies() {
        var plan = new DynamoDbMaskScan.Plan(true, null, java.util.Set.of(SSN_POLICY));
        var result = mapper.materialize(List.of(item("a", AttributeValue.fromS("x"),
                        "b", AttributeValue.fromNul(true))), 10, Duration.ZERO, List.of(), List.of(),
                plan);
        assertThat(cell(result, "a")).isEqualTo("***");
        assertThat(cell(result, "b")).isNull();
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(SSN_POLICY);
    }

    @Test
    void aStatementThatReadsNoMaskedAttributeChangesNothing() {
        var result = run("SELECT id, name, scores[0] FROM Users",
                item("id", AttributeValue.fromS("u1"), "name", AttributeValue.fromS("Ada"),
                        "scores[0]", AttributeValue.fromN("7")),
                List.of("Users.profile"), SSN, PHONE);
        assertThat(cell(result, "id")).isEqualTo("u1");
        assertThat(cell(result, "name")).isEqualTo("Ada");
        assertThat(cell(result, "scores[0]")).isEqualTo(new BigDecimal("7"));
        assertThat(result.columns()).extracting(ResultColumn::restricted).containsOnly(false);
        assertThat(result.appliedMaskingPolicyIds()).isEmpty();
    }

    @Test
    void aKeyTheStatementLeavesAloneIsStillMaskedByItsName() {
        // other.ssn is no masked path, but it returns under a masked attribute's name.
        var result = run("SELECT other.ssn, contact.phone FROM Users",
                item("ssn", AttributeValue.fromS("123-45-6789"),
                        "phone", AttributeValue.fromS("555-0100")), List.of(), SSN, PHONE);
        assertThat(cell(result, "ssn")).isEqualTo(ColumnMasker.apply(MaskingStrategy.PARTIAL, "123-45-6789",
                Map.of("visible_suffix", "4")));
        assertThat(result.appliedMaskingPolicyIds())
                .containsExactlyInAnyOrder(SSN_POLICY, PHONE_POLICY);
    }
}
