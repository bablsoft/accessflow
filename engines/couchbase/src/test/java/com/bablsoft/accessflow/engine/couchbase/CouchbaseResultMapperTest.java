package com.bablsoft.accessflow.engine.couchbase;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.ColumnMasker;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class CouchbaseResultMapperTest {

    private final CouchbaseResultMapper mapper = new CouchbaseResultMapper();

    private static Map<String, Object> doc(Object... kv) {
        var map = new LinkedHashMap<String, Object>();
        for (int i = 0; i < kv.length; i += 2) {
            map.put((String) kv[i], kv[i + 1]);
        }
        return map;
    }

    @Test
    void columnsAreTheOrderedUnionAcrossRows() {
        var result = mapper.materialize(List.of(
                        doc("a", 1, "b", "x"),
                        doc("b", "y", "c", true)),
                null, 10, Duration.ZERO, List.of(), List.of());
        assertThat(result.columns()).extracting("name").containsExactly("a", "b", "c");
        assertThat(result.rows().get(0)).containsExactly(1, "x", null);
        assertThat(result.rows().get(1)).containsExactly(null, "y", true);
        assertThat(result.truncated()).isFalse();
    }

    @Test
    void detectsTruncationBeyondMaxRows() {
        var result = mapper.materialize(List.of(doc("a", 1), doc("a", 2), doc("a", 3)),
                null, 2, Duration.ZERO, List.of(), List.of());
        assertThat(result.rows()).hasSize(2);
        assertThat(result.truncated()).isTrue();
    }

    @Test
    void unwrapsSelectStarWrapperRows() {
        var result = mapper.materialize(List.of(
                        doc("users", doc("name", "Ada", "team", "eng")),
                        doc("users", doc("name", "Bo", "team", "ops"))),
                "users", 10, Duration.ZERO, List.of(), List.of());
        assertThat(result.columns()).extracting("name").containsExactly("name", "team");
        assertThat(result.rows().get(0)).containsExactly("Ada", "eng");
    }

    @Test
    void doesNotUnwrapProjectedOrMixedRows() {
        // Single-key rows whose value is not an object (projection of one scalar field).
        var projected = mapper.materialize(List.of(doc("users", "Ada")), "users", 10,
                Duration.ZERO, List.of(), List.of());
        assertThat(projected.columns()).extracting("name").containsExactly("users");

        // Key differs from the unwrap key.
        var otherKey = mapper.materialize(List.of(doc("address", doc("city", "Paris"))), "users",
                10, Duration.ZERO, List.of(), List.of());
        assertThat(otherKey.columns()).extracting("name").containsExactly("address");

        // Mixed pages never unwrap.
        var mixed = mapper.materialize(List.of(
                        doc("users", doc("name", "Ada")),
                        doc("users", doc("name", "Bo"), "extra", 1)),
                "users", 10, Duration.ZERO, List.of(), List.of());
        assertThat(mixed.columns()).extracting("name").containsExactly("users", "extra");
    }

    @Test
    void rawScalarRowsBecomeAValueColumn() {
        var result = mapper.materialize(java.util.Arrays.asList(1, "two", null, List.of(1, 2)),
                null, 10, Duration.ZERO, List.of(), List.of());
        assertThat(result.columns()).extracting("name").containsExactly("value");
        assertThat(result.rows()).extracting(r -> r.get(0))
                .containsExactly(1, "two", null, List.of(1, 2));
    }

    @Test
    void restrictedColumnsAreFullyMasked() {
        var result = mapper.materialize(List.of(doc("name", "Ada", "salary", 100)), null, 10,
                Duration.ZERO, List.of("salary"), List.of());
        assertThat(result.rows().get(0).get(1)).isEqualTo(ColumnMasker.FULL_MASK);
        assertThat(result.columns().get(1).restricted()).isTrue();
        assertThat(result.appliedMaskingPolicyIds()).isEmpty();
    }

    @Test
    void maskDirectiveWinsOverRestrictedAndRecordsPolicyId() {
        var policyId = UUID.randomUUID();
        var mask = new ColumnMaskDirective("users.email", MaskingStrategy.EMAIL, Map.of(), policyId);
        var result = mapper.materialize(List.of(doc("email", "ada@x.io")), null, 10,
                Duration.ZERO, List.of("email"), List.of(mask));
        assertThat(result.rows().get(0).get(0)).isEqualTo("a***@x.io");
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(policyId);
    }

    @Test
    void collectionQualifiedRefBeatsBareRef() {
        var bare = new ColumnMaskDirective("email", MaskingStrategy.FULL, Map.of(),
                UUID.randomUUID());
        var qualified = new ColumnMaskDirective("users.email", MaskingStrategy.EMAIL, Map.of(),
                UUID.randomUUID());
        var result = mapper.materialize(List.of(doc("email", "ada@x.io")), null, 10,
                Duration.ZERO, List.of(), List.of(bare, qualified));
        assertThat(result.rows().get(0).get(0)).isEqualTo("a***@x.io");
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(qualified.policyId());
    }

    @Test
    void masksApplyAfterTheSelectStarUnwrap() {
        var mask = new ColumnMaskDirective("users.email", MaskingStrategy.EMAIL, Map.of(),
                UUID.randomUUID());
        var result = mapper.materialize(
                List.of(doc("users", doc("name", "Ada", "email", "ada@x.io"))),
                "users", 10, Duration.ZERO, List.of(), List.of(mask));
        assertThat(result.rows().get(0).get(1)).isEqualTo("a***@x.io");
    }

    /** A strategy written for one value, run over the text of an object, shows part of it. */
    @Test
    void anObjectOrAnArrayUnderAPartialStrategyIsMaskedWhole() {
        var contactPolicy = UUID.randomUUID();
        var phonesPolicy = UUID.randomUUID();
        var masks = List.of(
                new ColumnMaskDirective("users.contact", MaskingStrategy.PARTIAL, Map.of(),
                        contactPolicy),
                new ColumnMaskDirective("users.phones", MaskingStrategy.KEEP_FIRST, Map.of(),
                        phonesPolicy));
        var result = mapper.materialize(
                List.of(doc("users", doc("name", "Ada",
                        "contact", doc("phone", "555-0199", "zip", "90210"),
                        "phones", List.of("555-0101", "555-0199")))),
                "users", 10, Duration.ZERO, List.of(), masks);

        assertThat(result.rows().get(0))
                .containsExactly("Ada", ColumnMasker.FULL_MASK, ColumnMasker.FULL_MASK);
        assertThat(result.appliedMaskingPolicyIds())
                .containsExactlyInAnyOrder(contactPolicy, phonesPolicy);
    }

    @Test
    void aSingleValueUnderAPartialStrategyKeepsTheStrategy() {
        var mask = new ColumnMaskDirective("users.phone", MaskingStrategy.PARTIAL, Map.of(),
                UUID.randomUUID());
        var result = mapper.materialize(
                List.of(doc("users", doc("name", "Ada", "phone", "555-0199"))),
                "users", 10, Duration.ZERO, List.of(), List.of(mask));

        assertThat(result.rows().get(0).get(1))
                .isEqualTo(ColumnMasker.apply(MaskingStrategy.PARTIAL, "555-0199", Map.of()));
    }

    @Test
    void nullValuesStayNullEvenWhenMasked() {
        var result = mapper.materialize(List.of(doc("email", null)), null, 10, Duration.ZERO,
                List.of("email"), List.of());
        assertThat(result.rows().get(0).get(0)).isNull();
    }

    @Test
    void typeNamesFollowJsonTypes() {
        var result = mapper.materialize(List.of(doc(
                        "s", "x", "n", 1, "b", true, "o", doc("k", 1), "a", List.of(1), "z", null)),
                null, 10, Duration.ZERO, List.of(), List.of());
        assertThat(result.columns()).extracting("typeName")
                .containsExactly("string", "number", "boolean", "object", "array", "null");
    }

    @Test
    void masksNestedFieldByDotPathLeavingSiblingsIntact() {
        var policyId = UUID.randomUUID();
        var mask = new ColumnMaskDirective("profile.ssn", MaskingStrategy.FULL, Map.of(), policyId);
        var result = mapper.materialize(
                List.of(doc("profile", doc("ssn", "123-45-6789", "city", "NYC"))),
                null, 10, Duration.ZERO, List.of(), List.of(mask));

        var profile = (Map<?, ?>) result.rows().get(0).get(0);
        assertThat(profile.get("ssn")).isEqualTo(ColumnMasker.FULL_MASK);
        assertThat(profile.get("city")).isEqualTo("NYC");
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(policyId);
    }

    @Test
    void keyspaceQualifiedRefMasksTheNestedLeaf() {
        // The form AF-447 tag derivation writes: <collection>.<dot-path>.
        var mask = new ColumnMaskDirective("users.profile.ssn", MaskingStrategy.FULL, Map.of(),
                null);
        var result = mapper.materialize(List.of(doc("profile", doc("ssn", "123-45-6789"))),
                null, 10, Duration.ZERO, List.of(), List.of(mask));

        assertThat(((Map<?, ?>) result.rows().get(0).get(0)).get("ssn"))
                .isEqualTo(ColumnMasker.FULL_MASK);
    }

    @Test
    void masksNestedFieldInsideEveryArrayElement() {
        var mask = new ColumnMaskDirective("contacts.email", MaskingStrategy.FULL, Map.of(), null);
        var result = mapper.materialize(
                List.of(doc("contacts", List.of(doc("email", "a@x.io"), doc("email", "b@x.io")))),
                null, 10, Duration.ZERO, List.of(), List.of(mask));

        assertThat((List<?>) result.rows().get(0).get(0)).allSatisfy(element ->
                assertThat(((Map<?, ?>) element).get("email"))
                        .isEqualTo(ColumnMasker.FULL_MASK));
    }

    @Test
    void fullMaskOnTheWholeFieldCollapsesTheSubtree() {
        var result = mapper.materialize(List.of(doc("profile", doc("ssn", "123-45-6789"))),
                null, 10, Duration.ZERO, List.of("profile"), List.of());

        // Never leak the nested keys or shape.
        assertThat(result.rows().get(0).get(0)).isEqualTo(ColumnMasker.FULL_MASK);
    }

    @Test
    void topLevelColumnIsRestrictedWhenOnlyADescendantIsMasked() {
        var mask = new ColumnMaskDirective("profile.ssn", MaskingStrategy.FULL, Map.of(), null);
        var result = mapper.materialize(List.of(doc("profile", doc("ssn", "1", "city", "NYC"))),
                null, 10, Duration.ZERO, List.of(), List.of(mask));

        assertThat(result.columns().get(0).restricted()).isTrue();
    }

    @Test
    void unmaskedNestedDocumentsAreUnchanged() {
        var result = mapper.materialize(List.of(doc("profile", doc("city", "NYC"),
                        "tags", List.of("a", "b"))),
                null, 10, Duration.ZERO, List.of(), List.of());

        assertThat(result.rows().get(0).get(0)).isEqualTo(Map.of("city", "NYC"));
        assertThat(result.rows().get(0).get(1)).isEqualTo(List.of("a", "b"));
        assertThat(result.columns().get(0).restricted()).isFalse();
    }

    @Test
    void aBareRefAlsoMasksAMatchingNestedLeaf() {
        // Deliberate widening (AF-658): before, a bare `ssn` masked only a top-level field. It now
        // also redacts profile.ssn — the fail-closed direction, matching Elasticsearch and Neo4j.
        var result = mapper.materialize(List.of(doc("profile", doc("ssn", "1", "city", "NYC"))),
                null, 10, Duration.ZERO, List.of("ssn"), List.of());

        var profile = (Map<?, ?>) result.rows().get(0).get(0);
        assertThat(profile.get("ssn")).isEqualTo(ColumnMasker.FULL_MASK);
        assertThat(profile.get("city")).isEqualTo("NYC");
    }

    // ---- with the statement's mask plan ---------------------------------------------------------

    private static final UUID SSN_POLICY = UUID.fromString("00000000-0000-0000-0000-0000000055e1");
    private static final ColumnMaskDirective SSN =
            new ColumnMaskDirective("users.ssn", MaskingStrategy.EMAIL, Map.of(), SSN_POLICY);
    private static final CouchbaseQueryParser PARSER =
            new CouchbaseQueryParser(TestMessages.keyEcho());

    /** Maps rows as the executor does: the plan of the statement, then the mapper. */
    private SelectExecutionResult run(String sql, List<Object> rows, List<String> restricted,
                                      List<ColumnMaskDirective> masks) {
        var statement = PARSER.parseStatement(sql);
        var plan = CouchbaseMaskScan.plan(statement, restricted, masks);
        var unwrapKey = statement.targetAlias() != null ? statement.targetAlias()
                : statement.target() != null ? statement.target().lastSegment() : null;
        return mapper.materialize(rows, unwrapKey, 10, Duration.ZERO, restricted, masks, plan);
    }

    private SelectExecutionResult run(String sql, Object... rows) {
        return run(sql, java.util.Arrays.asList(rows), List.of(), List.of(SSN));
    }

    @Test
    void aRenamedFieldIsMaskedWithItsOwnPolicy() {
        var result = run("SELECT u.name, u.ssn AS x FROM users u", doc("name", "Ada", "x", "ada@x.io"));
        assertThat(result.rows().get(0)).containsExactly("Ada", "a***@x.io");
        assertThat(result.columns()).extracting("restricted").containsExactly(false, true);
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(SSN_POLICY);
    }

    @Test
    void aRenamedFieldNeverTakesTheLooserPolicyOfItsNewName() {
        var phone = new ColumnMaskDirective("users.phone", MaskingStrategy.PARTIAL, Map.of(),
                UUID.randomUUID());
        var result = run("SELECT u.ssn AS phone, u.phone AS ssn FROM users u",
                List.of(doc("phone", "ada@x.io", "ssn", "555-0100")), List.of(),
                List.of(SSN, phone));
        assertThat(result.rows().get(0)).containsExactly("a***@x.io", "****0100");
        assertThat(result.appliedMaskingPolicyIds())
                .containsExactlyInAnyOrder(SSN_POLICY, phone.policyId());
    }

    @Test
    void onlyTheComputedValueIsFullyMasked() {
        var result = run("SELECT u.name, UPPER(u.ssn) AS s FROM users u",
                doc("name", "Ada", "s", "ADA@X.IO"));
        assertThat(result.rows().get(0)).containsExactly("Ada", ColumnMasker.FULL_MASK);
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(SSN_POLICY);
    }

    @Test
    void anUnnamedComputedValueIsFullyMasked() {
        var result = run("SELECT u.name, UPPER(u.ssn), {'x': u.ssn} FROM users u",
                doc("name", "Ada", "$1", "ADA@X.IO", "$2", doc("x", "ada@x.io")));
        assertThat(result.rows().get(0))
                .containsExactly("Ada", ColumnMasker.FULL_MASK, ColumnMasker.FULL_MASK);
    }

    @Test
    void aMovedDocumentIsFollowedByFieldNameAtAnyDepth() {
        var result = run("SELECT u AS doc, [u] AS docs FROM users u",
                doc("doc", doc("name", "Ada", "ssn", "ada@x.io"),
                        "docs", List.of(doc("name", "Ada", "ssn", "ada@x.io"))));
        assertThat(result.rows().get(0).get(0))
                .isEqualTo(Map.of("name", "Ada", "ssn", "a***@x.io"));
        assertThat(result.rows().get(0).get(1))
                .isEqualTo(List.of(Map.of("name", "Ada", "ssn", "a***@x.io")));
        assertThat(result.columns()).extracting("restricted").containsExactly(true, true);
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(SSN_POLICY);
    }

    @Test
    void aStarOverAJoinIsFollowedUnderEachAlias() {
        var result = run("SELECT * FROM users u JOIN orders o ON o.uid = META(u).id",
                doc("o", doc("item", "book"), "u", doc("name", "Ada", "ssn", "ada@x.io")));
        assertThat(result.columns()).extracting("name").containsExactly("o", "u");
        assertThat(result.rows().get(0).get(1))
                .isEqualTo(Map.of("name", "Ada", "ssn", "a***@x.io"));
    }

    @Test
    void aMovedDocumentOfAnotherKeyspaceIsLeftAlone() {
        var result = run("SELECT a AS doc FROM accounts a",
                doc("doc", doc("name", "Ada", "ssn", "ada@x.io")));
        assertThat(result.rows().get(0).get(0))
                .isEqualTo(Map.of("name", "Ada", "ssn", "ada@x.io"));
        assertThat(result.appliedMaskingPolicyIds()).isEmpty();
        // … while the field named there is masked like the plain form is
        var named = run("SELECT a.ssn AS x, a.ssn FROM accounts a",
                doc("x", "ada@x.io", "ssn", "ada@x.io"));
        assertThat(named.rows().get(0)).containsExactly("a***@x.io", "a***@x.io");
    }

    @Test
    void aNameGivenInASubqueryIsFollowedIntoItsRows() {
        var result = run("SELECT d, d.x AS y FROM (SELECT u.ssn AS x, u.name FROM users u) d",
                doc("d", doc("name", "Ada", "x", "ada@x.io"), "y", "ada@x.io"));
        assertThat(result.rows().get(0).get(0))
                .isEqualTo(Map.of("name", "Ada", "x", "a***@x.io"));
        assertThat(result.rows().get(0).get(1)).isEqualTo("a***@x.io");
    }

    @Test
    void aSelectItemCalledLikeTheAliasIsNotUnwrapped() {
        var result = run("SELECT {'copy': u.ssn} AS u FROM users u",
                doc("u", doc("copy", "ada@x.io")));
        assertThat(result.columns()).extracting("name").containsExactly("u");
        assertThat(result.rows().get(0)).containsExactly(ColumnMasker.FULL_MASK);
    }

    @Test
    void aBareStarStillUnwrapsAndIsMaskedInPlace() {
        var result = run("SELECT * FROM users u",
                doc("u", doc("name", "Ada", "ssn", "ada@x.io")));
        assertThat(result.columns()).extracting("name").containsExactly("name", "ssn");
        assertThat(result.rows().get(0)).containsExactly("Ada", "a***@x.io");
    }

    @Test
    void aStarThatCouldNotBeUnwrappedIsFollowedByName() {
        var plan = new CouchbaseMaskPlan(true, false, false, true, false, true, false, Map.of(),
                Map.of(), Map.of("ssn", new CouchbaseMaskPlan.Mask(MaskingStrategy.EMAIL,
                        Map.of(), java.util.Set.of(SSN_POLICY))), java.util.Set.of());
        var rows = List.<Object>of(doc("u", doc("ssn", "ada@x.io")),
                doc("u", doc("ssn", "bo@x.io"), "extra", 1));
        var result = mapper.materialize(rows, "u", 10, Duration.ZERO, List.of(), List.of(SSN),
                plan);
        assertThat(result.columns()).extracting("name").containsExactly("u", "extra");
        assertThat(result.rows().get(0).get(0)).isEqualTo(Map.of("ssn", "a***@x.io"));
        assertThat(result.rows().get(1).get(0)).isEqualTo(Map.of("ssn", "b***@x.io"));
    }

    @Test
    void aRawMaskedValueBecomesOneMaskedColumn() {
        var result = run("SELECT RAW u.ssn FROM users u", "ada@x.io", null, "bo@x.io");
        assertThat(result.columns()).extracting("name").containsExactly("value");
        assertThat(result.columns().get(0).restricted()).isTrue();
        assertThat(result.rows()).extracting(r -> r.get(0))
                .containsExactly(ColumnMasker.FULL_MASK, null, ColumnMasker.FULL_MASK);
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(SSN_POLICY);
    }

    @Test
    void aResultWhoseFieldNamesMayBeDataShowsNoFieldNames() {
        var result = run("SELECT OBJECT_ADD({}, u.ssn, 1).* FROM users u", doc("ada@x.io", 1));
        assertThat(result.columns()).extracting("name").containsExactly("value");
        assertThat(result.rows().get(0)).containsExactly(ColumnMasker.FULL_MASK);
    }

    @Test
    void aStatementThatCannotBeFollowedIsMaskedWhole() {
        var result = run("SELECT u.ssn AS x, u.name FROM users u, [1, 2]",
                doc("x", "ada@x.io", "name", "Ada"), doc("x", null, "name", "Bo"));
        assertThat(result.columns()).extracting("name").containsExactly("x", "name");
        assertThat(result.columns()).extracting("restricted").containsExactly(true, true);
        assertThat(result.rows().get(0))
                .containsExactly(ColumnMasker.FULL_MASK, ColumnMasker.FULL_MASK);
        assertThat(result.rows().get(1)).containsExactly(null, ColumnMasker.FULL_MASK);
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(SSN_POLICY);
    }

    @Test
    void aNestedRuleIsFoundAtTheEndOfAMovedPath() {
        var nested = new ColumnMaskDirective("profile.ssn", MaskingStrategy.EMAIL, Map.of(),
                SSN_POLICY);
        var result = run("SELECT a AS doc FROM accounts a",
                List.of(doc("doc", doc("profile", doc("ssn", "ada@x.io", "city", "X"),
                        "ssn", "top@x.io"))), List.of(), List.of(nested));
        assertThat(result.rows().get(0).get(0)).isEqualTo(Map.of(
                "profile", Map.of("ssn", "a***@x.io", "city", "X"), "ssn", "top@x.io"));
    }

    @Test
    void sourcesThatDisagreeOnTheStrategyGiveAFullMask() {
        // x is the alias of a masked field in the sub-query and a restricted path of its own
        var result = run("SELECT d FROM (SELECT u.ssn AS x FROM users u) d",
                List.of(doc("d", doc("x", "ada@x.io"))), List.of("d.x"), List.of(SSN));
        assertThat(result.rows().get(0).get(0))
                .isEqualTo(Map.of("x", ColumnMasker.FULL_MASK));
    }

    @Test
    void aNamedColumnThatAStarMayAlsoReturnTakesTheStricterOfTheTwo() {
        var phone = new ColumnMaskDirective("users.phone", MaskingStrategy.FULL, Map.of(),
                UUID.randomUUID());
        var result = run("SELECT u.ssn AS phone FROM users u UNION SELECT RAW u2 FROM users u2",
                List.of(doc("phone", "ada@x.io"), doc("phone", "555-0100", "name", "Ada")),
                List.of(), List.of(SSN, phone));
        assertThat(result.rows()).extracting(r -> r.get(0))
                .containsExactly(ColumnMasker.FULL_MASK, ColumnMasker.FULL_MASK);
    }

    @Test
    void aDocumentReturnedUnderTheMaskedFieldsNameIsMaskedWhole() {
        // EMAIL on the text of the document would keep everything after its first @
        var result = run("SELECT u AS ssn FROM users u",
                doc("ssn", doc("mail", "ada@x.io", "ssn", "secret@x.io")));
        assertThat(result.rows().get(0)).containsExactly(ColumnMasker.FULL_MASK);
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(SSN_POLICY);
    }

    @Test
    void aStatementThatReturnsNoMaskedFieldIsMappedAsBefore() {
        var rows = List.<Object>of(doc("name", "Ada", "profile", doc("ssn", "nested")));
        var withPlan = run("SELECT u.name, u.profile FROM users u", rows, List.of(),
                List.of(SSN));
        var without = mapper.materialize(rows, "u", 10, Duration.ZERO, List.of(), List.of(SSN));
        assertThat(withPlan).isEqualTo(without);
        assertThat(withPlan.rows().get(0).get(1)).isEqualTo(Map.of("ssn", "nested"));
    }
}
