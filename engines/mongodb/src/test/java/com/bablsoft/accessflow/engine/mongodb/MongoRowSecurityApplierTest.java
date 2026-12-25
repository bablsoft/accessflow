package com.bablsoft.accessflow.engine.mongodb;

import com.bablsoft.accessflow.core.api.RowSecurityClassification;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.RowSecurityOutcome;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import org.bson.BsonBinary;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MongoRowSecurityApplierTest {

    private final MongoQueryParser parser = new MongoQueryParser(TestMessages.keyEcho());
    private final MongoRowSecurityApplier applier =
            new MongoRowSecurityApplier(TestMessages.keyEcho());

    private static RowSecurityDirective eq(String collection, String field, Object value) {
        return new RowSecurityDirective(UUID.randomUUID(), collection, field,
                RowSecurityOperator.EQUALS, List.of(value));
    }

    @Test
    void leavesCommandUnchangedWhenNoDirectiveMatchesCollection() {
        var command = parser.parseCommand("db.users.find({})");
        var applied = applier.apply(command, List.of(eq("orders", "tenant", 7)));
        assertThat(applied.command()).isSameAs(command);
        assertThat(applied.appliedPolicyIds()).isEmpty();
    }

    @Test
    void mergesEqualsFilterIntoFindAndRecordsPolicy() {
        var command = parser.parseCommand("db.users.find({ active: true })");
        var directive = eq("users", "tenant", 7);
        var applied = applier.apply(command, List.of(directive));
        assertThat(applied.command().filter())
                .isEqualTo(new Document("$and", List.of(new Document("active", true),
                        new Document("tenant", 7))));
        assertThat(applied.appliedPolicyIds()).containsExactly(directive.policyId());
    }

    @Test
    void usesRlsFilterDirectlyWhenNoExistingFilter() {
        var command = parser.parseCommand("db.users.find({})");
        var applied = applier.apply(command, List.of(eq("users", "tenant", 7)));
        assertThat(applied.command().filter()).isEqualTo(new Document("tenant", 7));
    }

    @Test
    void isNullOperatorMatchesNullOrMissingField() {
        var command = parser.parseCommand("db.users.find({})");
        var directive = new RowSecurityDirective(UUID.randomUUID(), "users", "deleted_at",
                RowSecurityOperator.IS_NULL, List.of());
        var applied = applier.apply(command, List.of(directive));
        assertThat(applied.command().filter()).isEqualTo(new Document("deleted_at", null));
        assertThat(applied.appliedPolicyIds()).containsExactly(directive.policyId());
    }

    @Test
    void emptyValueListProducesDenyAll() {
        var command = parser.parseCommand("db.users.find({})");
        var directive = new RowSecurityDirective(UUID.randomUUID(), "users", "tenant",
                RowSecurityOperator.IN, List.of());
        var applied = applier.apply(command, List.of(directive));
        assertThat(applied.command().filter())
                .isEqualTo(new Document("tenant", new Document("$exists", false)));
    }

    @Test
    void inOperatorUsesInDocument() {
        var command = parser.parseCommand("db.users.find({})");
        var directive = new RowSecurityDirective(UUID.randomUUID(), "users", "team",
                RowSecurityOperator.IN, List.of("a", "b"));
        var applied = applier.apply(command, List.of(directive));
        assertThat(applied.command().filter())
                .isEqualTo(new Document("team", new Document("$in", List.of("a", "b"))));
    }

    @Test
    void prependsMatchStageToAggregatePipeline() {
        var command = parser.parseCommand("db.users.aggregate([{ $group: { _id: '$t' } }])");
        var applied = applier.apply(command, List.of(eq("users", "tenant", 7)));
        assertThat(applied.command().pipeline()).hasSize(2);
        assertThat(applied.command().pipeline().get(0))
                .isEqualTo(new Document("$match", new Document("tenant", 7)));
    }

    @Test
    void mergesFilterIntoUpdate() {
        var command = parser.parseCommand("db.users.updateMany({ active: true }, { $set: { x: 1 } })");
        var applied = applier.apply(command, List.of(eq("users", "tenant", 7)));
        assertThat(applied.command().filter()).containsKey("$and");
    }

    @Test
    void rejectsInsertIntoPoliciedCollection() {
        var command = parser.parseCommand("db.users.insertOne({ name: 'x' })");
        assertThatThrownBy(() -> applier.apply(command, List.of(eq("users", "tenant", 7))))
                .isInstanceOf(UnrewritableRowSecurityException.class);
    }

    @Test
    void matchesCollectionIgnoringSchemaPrefixAndCase() {
        assertThat(MongoRowSecurityApplier.matchesCollection("MyDb.Users", "users")).isTrue();
        assertThat(MongoRowSecurityApplier.matchesCollection("users", "users")).isTrue();
        assertThat(MongoRowSecurityApplier.matchesCollection("orders", "users")).isFalse();
        assertThat(MongoRowSecurityApplier.matchesCollection(null, "users")).isFalse();
    }

    @Test
    void matchesACollectionWhoseNameHasDots() {
        assertThat(MongoRowSecurityApplier.matchesCollection("fs.files", "fs.files")).isTrue();
        assertThat(MongoRowSecurityApplier.matchesCollection("MyDb.fs.files", "FS.Files")).isTrue();
        assertThat(MongoRowSecurityApplier.matchesCollection("files", "fs.files")).isFalse();
        assertThat(MongoRowSecurityApplier.matchesCollection("xfs.files", "fs.files")).isFalse();
    }

    @Test
    void filtersACollectionWhoseNameHasDots() {
        var command = parser.parseCommand("db.getCollection('crm.customers').find({})");
        var directive = eq("crm.customers", "tenant", 7);
        var applied = applier.apply(command, List.of(directive));
        assertThat(applied.command().filter()).isEqualTo(new Document("tenant", 7));
        assertThat(applied.appliedPolicyIds()).containsExactly(directive.policyId());
    }

    // ---- negated operators and BSON types -----------------------------------------------------

    private Document negated(RowSecurityOperator operator, Object... values) {
        var command = parser.parseCommand("db.users.find({})");
        var directive = new RowSecurityDirective(UUID.randomUUID(), "users", "f", operator,
                List.of(values));
        return applier.apply(command, List.of(directive)).command().filter();
    }

    @Test
    void aNegatedPlainStringKeepsItsSimpleForm() {
        assertThat(negated(RowSecurityOperator.NOT_EQUALS, "eng"))
                .isEqualTo(new Document("f", new Document("$ne", "eng")));
        assertThat(negated(RowSecurityOperator.NOT_IN, "a", "b"))
                .isEqualTo(new Document("f", new Document("$nin", List.of("a", "b"))));
    }

    @Test
    void aNegatedValueIsAlsoExcludedInTheOtherBsonTypesItCanStandFor() {
        assertThat(negated(RowSecurityOperator.NOT_EQUALS, "5"))
                .isEqualTo(new Document("f", new Document("$nin", List.of("5", 5L))));
        assertThat(negated(RowSecurityOperator.NOT_EQUALS, "-12.50"))
                .isEqualTo(new Document("f", new Document("$nin", List.of("-12.50",
                        new Decimal128(new BigDecimal("-12.50")), -12.5d))));
        assertThat(negated(RowSecurityOperator.NOT_EQUALS, "TRUE"))
                .isEqualTo(new Document("f", new Document("$nin", List.of("TRUE", true))));
        assertThat(negated(RowSecurityOperator.NOT_EQUALS, "65a000000000000000000001"))
                .isEqualTo(new Document("f", new Document("$nin", List.of(
                        "65a000000000000000000001", new ObjectId("65a000000000000000000001")))));
        var uuid = UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e");
        assertThat(negated(RowSecurityOperator.NOT_EQUALS, uuid.toString()))
                .isEqualTo(new Document("f", new Document("$nin", List.of(uuid.toString(),
                        new BsonBinary(uuid)))));
    }

    @Test
    void notInExpandsEveryValue() {
        assertThat(negated(RowSecurityOperator.NOT_IN, "5", "eng", "false"))
                .isEqualTo(new Document("f", new Document("$nin",
                        List.of("5", 5L, "eng", "false", false))));
    }

    @Test
    void aValueThatIsBothADigitStringAndAnObjectIdIsExcludedAsBoth() {
        var digits = "123456789012345678901234";
        assertThat(negated(RowSecurityOperator.NOT_EQUALS, digits))
                .isEqualTo(new Document("f", new Document("$nin", List.of(digits,
                        new Decimal128(new BigDecimal(digits)), 1.2345678901234568E23,
                        new ObjectId(digits)))));
    }

    @Test
    void aNumberTooLargeToStoreAddsNoNumericForm() {
        assertThat(negated(RowSecurityOperator.NOT_EQUALS, "1e999999999"))
                .isEqualTo(new Document("f", new Document("$ne", "1e999999999")));
    }

    @Test
    void aNumberTooSmallToStoreIsExcludedAsTheZeroADoubleHoldsForIt() {
        assertThat(negated(RowSecurityOperator.NOT_EQUALS, "1e-999999999"))
                .isEqualTo(new Document("f", new Document("$nin", List.of("1e-999999999", 0.0d))));
    }

    @Test
    void aNegatedValueThatIsNotTextIsUsedAsItIs() {
        assertThat(negated(RowSecurityOperator.NOT_EQUALS, 7))
                .isEqualTo(new Document("f", new Document("$ne", 7)));
    }

    @Test
    void positiveOperatorsStillCompareThePolicyValueAsText() {
        var command = parser.parseCommand("db.users.find({})");
        assertThat(applier.apply(command, List.of(eq("users", "f", "5"))).command().filter())
                .isEqualTo(new Document("f", "5"));
        var in = new RowSecurityDirective(UUID.randomUUID(), "users", "f",
                RowSecurityOperator.IN, List.of("5", "true"));
        assertThat(applier.apply(command, List.of(in)).command().filter())
                .isEqualTo(new Document("f", new Document("$in", List.of("5", "true"))));
    }

    // ---- collections a pipeline joins ---------------------------------------------------------

    private static final String UNFILTERABLE = "error.row_security_subselect_unsupported";

    @Test
    void rejectsAPipelineThatJoinsAPoliciedCollection() {
        var policy = List.of(eq("users", "tenant", 7));
        for (var pipeline : List.of(
                "[{ $lookup: { from: 'users', localField: 'u', foreignField: '_id', as: 'x' } }]",
                "[{ $graphLookup: { from: 'Users', startWith: '$a', connectFromField: 'a',"
                        + " connectToField: 'b', as: 'x' } }]",
                "[{ $unionWith: 'users' }]",
                "[{ $unionWith: { coll: 'users', pipeline: [{ $match: { a: 1 } }] } }]",
                "[{ $facet: { a: [{ $lookup: { from: 'users', as: 'x', pipeline: [] } }] } }]")) {
            var command = parser.parseCommand("db.orders.aggregate(" + pipeline + ")");
            assertThatThrownBy(() -> applier.apply(command, policy))
                    .as(pipeline)
                    .isInstanceOf(UnrewritableRowSecurityException.class)
                    .hasMessage(UNFILTERABLE);
        }
    }

    @Test
    void rejectsAPipelineThatJoinsItsOwnPoliciedCollection() {
        var command = parser.parseCommand("db.users.aggregate([{ $unionWith: 'users' }])");
        assertThatThrownBy(() -> applier.apply(command, List.of(eq("users", "tenant", 7))))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessage(UNFILTERABLE);
    }

    @Test
    void rejectsAPipelineThatDoesNotNameWhatItJoinsUnderAnyPolicy() {
        var command = parser.parseCommand(
                "db.orders.aggregate([{ $lookup: { from: { db: 'x', coll: 'y' }, as: 'o' } }])");
        assertThatThrownBy(() -> applier.apply(command, List.of(eq("users", "tenant", 7))))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessage(UNFILTERABLE);
        assertThat(applier.apply(command, List.of()).command()).isSameAs(command);
    }

    @Test
    void aJoinOfACollectionWithoutAPolicyStillFiltersThePipelinesOwnCollection() {
        var command = parser.parseCommand("db.orders.aggregate([{ $lookup: { from: 'items',"
                + " localField: 'i', foreignField: '_id', as: 'x' } }])");
        var directive = eq("orders", "tenant", 7);
        var applied = applier.apply(command, List.of(directive, eq("users", "tenant", 7)));
        assertThat(applied.command().pipeline().get(0))
                .isEqualTo(new Document("$match", new Document("tenant", 7)));
        assertThat(applied.appliedPolicyIds()).containsExactly(directive.policyId());
    }

    @Test
    void classifyFailsClosedForAJoinOfAPoliciedCollection() {
        var command = parser.parseCommand("db.orders.aggregate([{ $unionWith: 'users' }])");
        var result = applier.classify("mongodb", command, List.of(eq("users", "tenant", 7)));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
        assertThat(result.reason()).isEqualTo(UNFILTERABLE);
    }

    // ---- offline classification (AF-630) --------------------------------------------------------

    @Test
    void classifyReportsNotApplicableWhenNoDirectiveTargetsTheCollection() {
        var command = parser.parseCommand("db.users.find({})");
        var result = applier.classify("mongodb", command, List.of(eq("orders", "tenant", 7)));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
        assertThat(result.engineId()).isEqualTo("mongodb");
        assertThat(result.appliedPolicyIds()).isEmpty();
    }

    @Test
    void classifyReportsNotApplicableForNoDirectivesAtAll() {
        var command = parser.parseCommand("db.users.find({})");
        assertThat(applier.classify("mongodb", command, List.of()).outcome())
                .isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
    }

    @Test
    void classifyReportsAppliedWithThePolicyIdsThatWouldTakeEffect() {
        var command = parser.parseCommand("db.users.find({ active: true })");
        var directive = eq("users", "tenant", 7);
        var result = applier.classify("mongodb", command, List.of(directive));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.APPLIED);
        assertThat(result.appliedPolicyIds()).containsExactly(directive.policyId());
        assertThat(result.reason()).isNull();
    }

    @Test
    void classifyReportsDenyAllWhenADirectiveResolvedToNoValues() {
        var command = parser.parseCommand("db.users.find({})");
        var directive = new RowSecurityDirective(UUID.randomUUID(), "users", "tenant",
                RowSecurityOperator.IN, List.of());
        var result = applier.classify("mongodb", command, List.of(directive));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.DENY_ALL);
        assertThat(result.appliedPolicyIds()).containsExactly(directive.policyId());
    }

    @Test
    void classifyTreatsUnaryIsNullAsAppliedNotDenyAll() {
        var command = parser.parseCommand("db.users.find({})");
        var directive = new RowSecurityDirective(UUID.randomUUID(), "users", "deleted_at",
                RowSecurityOperator.IS_NULL, List.of());
        assertThat(applier.classify("mongodb", command, List.of(directive)).outcome())
                .isEqualTo(RowSecurityOutcome.APPLIED);
    }

    @Test
    void classifyReportsFailClosedForAnInsertIntoAPoliciedCollection() {
        var command = parser.parseCommand("db.users.insertOne({ name: \"ada\" })");
        var result = applier.classify("mongodb", command, List.of(eq("users", "tenant", 7)));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
        assertThat(result.reason()).contains("error.row_security_mongo_insert_unsupported");
        assertThat(result.appliedPolicyIds()).isEmpty();
    }

    @Test
    void classifyNeverMutatesTheCommandItInspects() {
        var command = parser.parseCommand("db.users.find({ active: true })");
        var before = command.filter();
        RowSecurityClassification result =
                applier.classify("mongodb", command, List.of(eq("users", "tenant", 7)));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.APPLIED);
        assertThat(command.filter()).isEqualTo(before);
    }

    @Test
    void classifyReportsNotApplicableForDdlAgainstAPoliciedCollection() {
        var command = parser.parseCommand("db.users.createIndex({ tenant: 1 })");
        var result = applier.classify("mongodb", command, List.of(eq("users", "tenant", 7)));
        // A createIndex reads and affects no documents, so nothing is filtered. Reporting APPLIED
        // would land every historical DDL row in the simulator's "newly filtered" count.
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
    }

    // ---- upsert (#1264) ----

    @Test
    void rejectsAnUpsertIntoAPoliciedCollectionInEveryUpdateForm() {
        for (var query : List.of(
                "db.users.updateOne({ id: 1 }, { $set: { a: 1 } }, { upsert: true })",
                "db.users.updateMany({ id: 1 }, { $set: { a: 1 } }, { upsert: true })",
                "db.users.replaceOne({ id: 1 }, { a: 1 }, { upsert: true })",
                "db.users.findOneAndUpdate({ id: 1 }, { $set: { a: 1 } }, { upsert: true })")) {
            var command = parser.parseCommand(query);
            assertThatThrownBy(() -> applier.apply(command, List.of(eq("users", "tenant", 7))))
                    .as(query)
                    .isInstanceOf(UnrewritableRowSecurityException.class)
                    .hasMessageContaining("error.row_security_mongo_upsert_unsupported")
                    .hasMessageContaining("users");
        }
    }

    @Test
    void anUpsertIntoACollectionWithoutAPolicyIsUntouched() {
        var command = parser.parseCommand(
                "db.users.updateOne({ id: 1 }, { $set: { a: 1 } }, { upsert: true })");
        var applied = applier.apply(command, List.of(eq("orders", "tenant", 7)));
        assertThat(applied.command()).isSameAs(command);
    }

    @Test
    void theRewriteKeepsAnUpdatesOptions() {
        var command = parser.parseCommand(
                "db.users.updateOne({ id: 1 }, { $set: { a: 1 } }, { upsert: false })");
        var applied = applier.apply(command, List.of(eq("users", "tenant", 7)));
        assertThat(applied.command().options()).isEqualTo(command.options());
        assertThat(applied.command().isUpsert()).isFalse();
    }

    @Test
    void classifyReportsFailClosedForAnUpsertIntoAPoliciedCollection() {
        var command = parser.parseCommand(
                "db.users.updateOne({ id: 1 }, { $set: { a: 1 } }, { upsert: true })");
        var result = applier.classify("mongodb", command, List.of(eq("users", "tenant", 7)));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
        assertThat(result.reason()).contains("error.row_security_mongo_upsert_unsupported");
    }

    // ---- batches (#1264) ----

    @Test
    void applyAllRewritesEveryOperationAndUnionsThePolicyIds() {
        var batch = parser.parseBatch("db.users.updateOne({ id: 1 }, { $set: { a: 1 } });"
                + " db.orders.deleteMany({ old: true }); db.logs.deleteOne({ id: 9 })");
        var users = eq("users", "tenant", 7);
        var orders = eq("orders", "region", "eu");

        var applied = applier.applyAll(batch, List.of(users, orders));

        var operations = applied.batch().operations();
        assertThat(operations.get(0).filter()).isEqualTo(new Document("$and",
                List.of(new Document("id", 1), new Document("tenant", 7))));
        assertThat(operations.get(1).filter()).isEqualTo(new Document("$and",
                List.of(new Document("old", true), new Document("region", "eu"))));
        assertThat(operations.get(2).filter()).isEqualTo(new Document("id", 9));
        assertThat(applied.appliedPolicyIds())
                .containsExactly(users.policyId(), orders.policyId());
        // The submitted batch itself is never mutated.
        assertThat(batch.operations().get(0).filter()).isEqualTo(new Document("id", 1));
    }

    @Test
    void applyAllKeepsStepsAndTheTransactionFlag() {
        var batch = parser.parseBatch("BEGIN; db.users.bulkWrite([{ deleteOne: { filter:"
                + " { id: 1 } } }, { deleteOne: { filter: { id: 2 } } }], { ordered: false });"
                + " COMMIT");
        var applied = applier.applyAll(batch, List.of(eq("users", "tenant", 7))).batch();
        assertThat(applied.transactional()).isTrue();
        assertThat(applied.steps()).hasSize(1);
        assertThat(applied.steps().get(0).ordered()).isFalse();
    }

    @Test
    void applyAllRejectsTheWholeBatchForAnUnfilterableOperationAnywhereInIt() {
        var insertLast = parser.parseBatch("db.logs.deleteOne({ id: 1 });"
                + " db.users.updateOne({ id: 1 }, { $set: { a: 1 } }); db.users.insertOne({ a: 1 })");
        assertThatThrownBy(() -> applier.applyAll(insertLast, List.of(eq("users", "tenant", 7))))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_mongo_insert_unsupported");

        var upsertInBulk = parser.parseBatch("db.users.bulkWrite([{ deleteOne: { filter:"
                + " { id: 1 } } }, { updateOne: { filter: { id: 2 }, update: { $set: { a: 1 } },"
                + " upsert: true } }])");
        assertThatThrownBy(() -> applier.applyAll(upsertInBulk, List.of(eq("users", "tenant", 7))))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("error.row_security_mongo_upsert_unsupported");
    }

    @Test
    void applyAllLeavesABatchWithNoMatchingPolicyUnchanged() {
        var batch = parser.parseBatch("db.a.deleteOne({ id: 1 }); db.b.deleteOne({ id: 2 })");
        var applied = applier.applyAll(batch, List.of(eq("users", "tenant", 7)));
        assertThat(applied.batch().operations()).isEqualTo(batch.operations());
        assertThat(applied.appliedPolicyIds()).isEmpty();
    }

    @Test
    void classifyBatchIsAppliedWhenAnyOperationRunsFiltered() {
        var batch = parser.parseBatch(
                "db.logs.deleteOne({ id: 1 }); db.users.deleteOne({ id: 1 })");
        var directive = eq("users", "tenant", 7);
        var result = applier.classify("mongodb", batch, List.of(directive));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.APPLIED);
        assertThat(result.appliedPolicyIds()).containsExactly(directive.policyId());
    }

    @Test
    void classifyBatchFailsClosedWhenOneOperationCannotBeFiltered() {
        var batch = parser.parseBatch(
                "db.users.deleteOne({ id: 1 }); db.users.insertOne({ a: 1 })");
        var result = applier.classify("mongodb", batch, List.of(eq("users", "tenant", 7)));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
        assertThat(result.reason()).contains("error.row_security_mongo_insert_unsupported");
        assertThat(result.appliedPolicyIds()).isEmpty();
    }

    @Test
    void classifyBatchIsDenyAllOnlyWhenNoOperationRunsFiltered() {
        var denyUsers = new RowSecurityDirective(UUID.randomUUID(), "users", "tenant",
                RowSecurityOperator.IN, List.of());
        var allDenied = parser.parseBatch(
                "db.users.deleteOne({ id: 1 }); db.users.deleteOne({ id: 2 })");
        assertThat(applier.classify("mongodb", allDenied, List.of(denyUsers)).outcome())
                .isEqualTo(RowSecurityOutcome.DENY_ALL);

        var mixed = parser.parseBatch(
                "db.users.deleteOne({ id: 1 }); db.orders.deleteOne({ id: 2 })");
        var orders = eq("orders", "region", "eu");
        var result = applier.classify("mongodb", mixed, List.of(denyUsers, orders));
        assertThat(result.outcome()).isEqualTo(RowSecurityOutcome.APPLIED);
        assertThat(result.appliedPolicyIds())
                .containsExactlyInAnyOrder(denyUsers.policyId(), orders.policyId());
    }

    @Test
    void classifyBatchIsNotApplicableWhenNoPolicyTargetsItsCollections() {
        var batch = parser.parseBatch("db.a.deleteOne({ id: 1 }); db.b.deleteOne({ id: 2 })");
        assertThat(applier.classify("mongodb", batch, List.of(eq("users", "tenant", 7))).outcome())
                .isEqualTo(RowSecurityOutcome.NOT_APPLICABLE);
    }

    @Test
    void classifyBatchOfOneOperationMatchesTheCommandVerdict() {
        var batch = parser.parseBatch("db.users.find({})");
        var directive = eq("users", "tenant", 7);
        assertThat(applier.classify("mongodb", batch, List.of(directive)))
                .isEqualTo(applier.classify("mongodb", batch.single(), List.of(directive)));
    }
}
