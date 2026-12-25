package com.bablsoft.accessflow.engine.mongodb;

import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class MongoResultMapperTest {

    private final MongoResultMapper mapper = new MongoResultMapper();

    @Test
    void buildsColumnUnionAcrossHeterogeneousDocuments() {
        var docs = List.of(
                new Document("_id", 1).append("name", "Ada"),
                new Document("_id", 2).append("age", 30));
        var result = mapper.materialize(docs, 100, Duration.ZERO, List.of(), List.of());
        assertThat(result.columns()).extracting("name").containsExactly("_id", "name", "age");
        // Missing fields align to null.
        assertThat(result.rows().get(1)).containsExactly(2, null, 30);
        assertThat(result.rowCount()).isEqualTo(2);
        assertThat(result.truncated()).isFalse();
    }

    @Test
    void truncatesWhenMoreThanMaxRows() {
        var docs = List.of(new Document("a", 1), new Document("a", 2), new Document("a", 3));
        var result = mapper.materialize(docs, 2, Duration.ZERO, List.of(), List.of());
        assertThat(result.rows()).hasSize(2);
        assertThat(result.truncated()).isTrue();
    }

    @Test
    void normalizesBsonScalarTypes() {
        var oid = new ObjectId();
        var date = new Date(0);
        var docs = List.of(new Document("id", oid)
                .append("amount", new Decimal128(new BigDecimal("9.99")))
                .append("when", date));
        var result = mapper.materialize(docs, 10, Duration.ZERO, List.of(), List.of());
        var row = result.rows().get(0);
        assertThat(row.get(0)).isEqualTo(oid.toHexString());
        assertThat(row.get(1)).isEqualTo(new BigDecimal("9.99"));
        assertThat(row.get(2)).isEqualTo("1970-01-01T00:00Z");
    }

    @Test
    void preservesNestedDocumentsAndArrays() {
        var docs = List.of(new Document("profile",
                new Document("city", "NYC")).append("tags", List.of("a", "b")));
        var result = mapper.materialize(docs, 10, Duration.ZERO, List.of(), List.of());
        assertThat(result.rows().get(0).get(0)).isInstanceOf(Map.class);
        assertThat(result.rows().get(0).get(1)).isEqualTo(List.of("a", "b"));
    }

    @Test
    void appliesFullMaskFromRestrictedColumns() {
        var docs = List.of(new Document("email", "ada@example.com"));
        var result = mapper.materialize(docs, 10, Duration.ZERO, List.of("email"), List.of());
        assertThat(result.columns().get(0).restricted()).isTrue();
        assertThat(result.rows().get(0).get(0)).isEqualTo("***");
    }

    @Test
    void appliesPartialMaskDirectiveAndRecordsPolicy() {
        var policyId = UUID.randomUUID();
        var docs = List.of(new Document("email", "ada@example.com"));
        var mask = new ColumnMaskDirective("users.email", MaskingStrategy.EMAIL, Map.of(), policyId);
        var result = mapper.materialize(docs, 10, Duration.ZERO, List.of(), List.of(mask));
        assertThat(result.rows().get(0).get(0)).isEqualTo("a***@example.com");
        assertThat(result.columns().get(0).restricted()).isTrue();
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(policyId);
    }

    @Test
    void masksNestedFieldByDotPathLeavingSiblingsIntact() {
        var policyId = UUID.randomUUID();
        var docs = List.of(new Document("profile",
                new Document("ssn", "123-45-6789").append("city", "NYC")));
        var mask = new ColumnMaskDirective("profile.ssn", MaskingStrategy.FULL, Map.of(), policyId);
        var result = mapper.materialize(docs, 10, Duration.ZERO, List.of(), List.of(mask));

        @SuppressWarnings("unchecked")
        var profile = (Map<String, Object>) result.rows().get(0).get(0);
        assertThat(profile).containsEntry("ssn", "***").containsEntry("city", "NYC");
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(policyId);
    }

    @Test
    void tableQualifiedRefMasksTheNestedLeaf() {
        // The form AF-447 tag derivation writes: <collection>.<dot-path>.
        var docs = List.of(new Document("profile", new Document("ssn", "123-45-6789")));
        var mask = new ColumnMaskDirective("users.profile.ssn", MaskingStrategy.FULL, Map.of(),
                null);
        var result = mapper.materialize(docs, 10, Duration.ZERO, List.of(), List.of(mask));

        @SuppressWarnings("unchecked")
        var profile = (Map<String, Object>) result.rows().get(0).get(0);
        assertThat(profile).containsEntry("ssn", "***");
    }

    @Test
    void masksNestedFieldInsideEveryArrayElement() {
        var docs = List.of(new Document("contacts", List.of(
                new Document("email", "a@example.com"), new Document("email", "b@example.com"))));
        var mask = new ColumnMaskDirective("contacts.email", MaskingStrategy.FULL, Map.of(), null);
        var result = mapper.materialize(docs, 10, Duration.ZERO, List.of(), List.of(mask));

        var contacts = (List<?>) result.rows().get(0).get(0);
        assertThat(contacts).allSatisfy(element ->
                assertThat(((Map<?, ?>) element).get("email")).isEqualTo("***"));
    }

    @Test
    void fullMaskOnTheWholeFieldCollapsesTheSubtree() {
        var docs = List.of(new Document("profile", new Document("ssn", "123-45-6789")));
        var result = mapper.materialize(docs, 10, Duration.ZERO, List.of("profile"), List.of());

        // Never leak the nested keys or shape.
        assertThat(result.rows().get(0).get(0)).isEqualTo("***");
    }

    @Test
    void topLevelColumnIsRestrictedWhenOnlyADescendantIsMasked() {
        var docs = List.of(new Document("profile",
                new Document("ssn", "123-45-6789").append("city", "NYC")));
        var mask = new ColumnMaskDirective("profile.ssn", MaskingStrategy.FULL, Map.of(), null);
        var result = mapper.materialize(docs, 10, Duration.ZERO, List.of(), List.of(mask));

        assertThat(result.columns().get(0).restricted()).isTrue();
    }

    @Test
    void unmaskedNestedDocumentsAreUnchanged() {
        var docs = List.of(new Document("profile", new Document("city", "NYC"))
                .append("tags", List.of("a", "b")));
        var result = mapper.materialize(docs, 10, Duration.ZERO, List.of(), List.of());

        assertThat(result.rows().get(0).get(0)).isEqualTo(Map.of("city", "NYC"));
        assertThat(result.rows().get(0).get(1)).isEqualTo(List.of("a", "b"));
        assertThat(result.columns().get(0).restricted()).isFalse();
    }

    @Test
    void aBareRefAlsoMasksAMatchingNestedLeaf() {
        // Deliberate widening (AF-658): before, a bare `ssn` masked only a top-level field. It now
        // also redacts profile.ssn — the fail-closed direction, matching Elasticsearch and Neo4j.
        var docs = List.of(new Document("profile",
                new Document("ssn", "123-45-6789").append("city", "NYC")));
        var result = mapper.materialize(docs, 10, Duration.ZERO, List.of("ssn"), List.of());

        @SuppressWarnings("unchecked")
        var profile = (Map<String, Object>) result.rows().get(0).get(0);
        assertThat(profile).containsEntry("ssn", "***").containsEntry("city", "NYC");
    }

    // ---- reshaped results: a mask follows its field name ----------------------------------------

    @Test
    void aReshapedResultKeepsAMaskOnItsFieldUnderAnotherParent() {
        var policyId = UUID.randomUUID();
        var mask = new ColumnMaskDirective("users.profile.ssn", MaskingStrategy.FULL, Map.of(),
                policyId);
        var docs = List.of(new Document("p", new Document("ssn", "123").append("city", "NYC"))
                .append("docs", List.of(new Document("profile", new Document("SSN", "456")))));

        var reshaped = mapper.materialize(docs, 10, Duration.ZERO, List.of(), List.of(mask), true);
        assertThat(reshaped.rows().get(0).get(0)).isEqualTo(Map.of("ssn", "***", "city", "NYC"));
        assertThat(reshaped.rows().get(0).get(1))
                .isEqualTo(List.of(Map.of("profile", Map.of("SSN", "***"))));
        assertThat(reshaped.appliedMaskingPolicyIds()).containsExactly(policyId);

        // A plain read keeps matching by path, as before.
        var plain = mapper.materialize(docs, 10, Duration.ZERO, List.of(), List.of(mask));
        assertThat(plain.rows().get(0).get(0)).isEqualTo(Map.of("ssn", "123", "city", "NYC"));
    }

    @Test
    void aReshapedResultKeepsARestrictedFieldHiddenUnderAnotherParent() {
        var docs = List.of(new Document("joined", List.of(new Document("salary", 5))));
        var result = mapper.materialize(docs, 10, Duration.ZERO, List.of("users.salary"),
                List.of(), true);
        assertThat(result.rows().get(0).get(0)).isEqualTo(List.of(Map.of("salary", "***")));
    }

    @Test
    void aReshapedResultPrefersTheRuleThatMatchesThePath() {
        var byName = new ColumnMaskDirective("users.email", MaskingStrategy.FULL, Map.of(),
                UUID.randomUUID());
        var byPath = new ColumnMaskDirective("leads.contact.email", MaskingStrategy.EMAIL,
                Map.of(), UUID.randomUUID());
        var docs = List.of(new Document("contact", new Document("email", "ada@example.com")));
        var result = mapper.materialize(docs, 10, Duration.ZERO, List.of(),
                List.of(byName, byPath), true);
        assertThat(result.rows().get(0).get(0)).isEqualTo(Map.of("email", "a***@example.com"));
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(byPath.policyId());
    }

    @Test
    void aColumnNamedAfterADottedPathIsMaskedByARuleOnItsParent() {
        var policyId = UUID.randomUUID();
        var mask = new ColumnMaskDirective("users.profile", MaskingStrategy.FULL, Map.of(),
                policyId);
        var docs = List.of(new Document("profile.city", "NYC"));
        var result = mapper.materialize(docs, 10, Duration.ZERO, List.of(), List.of(mask));
        assertThat(result.rows().get(0).get(0)).isEqualTo("***");
        assertThat(result.columns().get(0).restricted()).isTrue();
        assertThat(result.appliedMaskingPolicyIds()).containsExactly(policyId);
    }

    @Test
    void aColumnNamedAfterAnIndexedPathFollowsTheFieldName() {
        var mask = new ColumnMaskDirective("users.contacts.email", MaskingStrategy.FULL, Map.of(),
                null);
        var docs = List.of(new Document("contacts.0.email", "a@example.com"));
        var result = mapper.materialize(docs, 10, Duration.ZERO, List.of(), List.of(mask), true);
        assertThat(result.rows().get(0).get(0)).isEqualTo("***");
        assertThat(result.columns().get(0).restricted()).isTrue();
    }
}
