package com.bablsoft.accessflow.engine.mongodb;

import com.bablsoft.accessflow.core.api.RowSecurityClassification;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.RowSecurityOutcome;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import org.bson.Document;
import org.junit.jupiter.api.Test;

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
        // On _id, which every document has — never on the policy field, which a document may lack.
        assertThat(applied.command().filter())
                .isEqualTo(new Document("_id", new Document("$exists", false)));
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

    @Test
    void aJoinedCollectionIsMatchedToItsPolicyWhateverItsCase() {
        var command = parser.parseCommand("db.orders.aggregate([{ $graphLookup: { from: 'Users',"
                + " startWith: '$a', connectFromField: 'a', connectToField: 'b', as: 'x' } }])");
        assertThatThrownBy(() -> applier.apply(command, List.of(eq("users", "tenant", 7))))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageStartingWith("error.row_security_mongo_stage_unsupported [");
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

    // ---- negated operators ----------------------------------------------------------------------

    /** $ne / $nin alone match a document where the field is missing or holds another type. */
    @Test
    void negatedOperatorsRequireTheFieldToHoldTheComparedType() {
        var command = parser.parseCommand("db.users.find({})");

        var notEquals = applier.apply(command, List.of(new RowSecurityDirective(UUID.randomUUID(),
                "users", "level", RowSecurityOperator.NOT_EQUALS, List.of("5"))));
        var notIn = applier.apply(command, List.of(new RowSecurityDirective(UUID.randomUUID(),
                "users", "level", RowSecurityOperator.NOT_IN, List.of("5", "6"))));
        var mixed = applier.apply(command, List.of(new RowSecurityDirective(UUID.randomUUID(),
                "users", "level", RowSecurityOperator.NOT_IN, List.of("5", 6, true))));

        assertThat(notEquals.command().filter()).isEqualTo(new Document("level",
                new Document("$ne", "5").append("$type", "string")));
        assertThat(notIn.command().filter()).isEqualTo(new Document("level",
                new Document("$nin", List.of("5", "6")).append("$type", "string")));
        assertThat(mixed.command().filter()).isEqualTo(new Document("level",
                new Document("$nin", List.of("5", 6, true))
                        .append("$type", List.of("string", "number", "bool"))));
    }

    @Test
    void negatedOperatorOverAnUntypedValueRequiresTheFieldToExist() {
        var value = UUID.randomUUID();
        var applied = applier.apply(parser.parseCommand("db.users.find({})"),
                List.of(new RowSecurityDirective(UUID.randomUUID(), "users", "owner",
                        RowSecurityOperator.NOT_EQUALS, List.of(value))));

        assertThat(applied.command().filter()).isEqualTo(new Document("owner",
                new Document("$ne", value).append("$exists", true)));
    }

    // ---- collection names with dots -------------------------------------------------------------

    @Test
    void aPolicyOnACollectionWhoseNameHasDotsIsApplied() {
        var command = parser.parseCommand("db.getCollection(\"app.events\").find({})");

        assertThat(applier.apply(command, List.of(eq("app.events", "tenant", 7)))
                .appliedPolicyIds()).hasSize(1);
        assertThat(applier.apply(command, List.of(eq("mydb.app.events", "tenant", 7)))
                .appliedPolicyIds()).hasSize(1);
        assertThat(applier.apply(command, List.of(eq("events", "tenant", 7)))
                .appliedPolicyIds()).isEmpty();
        assertThat(MongoRowSecurityApplier.matchesCollection("mydb.users", "users")).isTrue();
        assertThat(MongoRowSecurityApplier.matchesCollection("superusers", "users")).isFalse();
        assertThat(MongoRowSecurityApplier.matchesCollection("users", "")).isFalse();
    }

    // ---- stages that read a collection on their own ---------------------------------------------

    /** The prepended $match filters the outer stream only; these stages read past it. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "db.orders.aggregate([{ $unionWith: 'orders' }])",
            "db.orders.aggregate([{ $unionWith: { coll: 'orders', pipeline: [] } }])",
            "db.orders.aggregate([{ $lookup: { from: 'orders', pipeline: [], as: 'all' } }])",
            "db.orders.aggregate([{ $graphLookup: { from: 'orders', startWith: '$p', "
                    + "connectFromField: 'p', connectToField: '_id', as: 'tree' } }])",
            "db.public.aggregate([{ $lookup: { from: 'orders', localField: 'a', "
                    + "foreignField: 'b', as: 'o' } }])",
            "db.public.aggregate([{ $facet: { x: [{ $unionWith: 'orders' }] } }])",
            "db.public.aggregate([{ $lookup: { from: 'other', as: 'o', pipeline: "
                    + "[{ $unionWith: 'orders' }] } }])",
            "db.public.aggregate([{ $unionWith: 'mydb.orders' }])"
    })
    void aStageThatReadsAPoliciedCollectionIsRejected(String shell) {
        var command = parser.parseCommand(shell);
        var policy = List.of(eq("orders", "tenant", 7), eq("mydb.orders", "tenant", 7));

        assertThatThrownBy(() -> applier.apply(command, policy))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageStartingWith("error.row_security_mongo_stage_unsupported [");
        assertThat(applier.classify("mongodb", command, policy).outcome())
                .isEqualTo(RowSecurityOutcome.FAIL_CLOSED);
    }

    @Test
    void aStageWhoseCollectionIsNotAPlainNameIsRejectedUnderAnyPolicy() {
        var command = parser.parseCommand(
                "db.public.aggregate([{ $lookup: { from: { db: 'x', coll: 'orders' }, as: 'o' } }])");

        assertThatThrownBy(() -> applier.apply(command, List.of(eq("orders", "tenant", 7))))
                .isInstanceOf(UnrewritableRowSecurityException.class);
        assertThat(applier.apply(command, List.of()).appliedPolicyIds()).isEmpty();
    }

    @Test
    void aStageThatReadsOnlyUnpoliciedCollectionsIsLeftInPlace() {
        var joined = parser.parseCommand(
                "db.orders.aggregate([{ $lookup: { from: 'items', localField: 'a', "
                        + "foreignField: 'b', as: 'i' } }])");
        var literal = parser.parseCommand(
                "db.public.aggregate([{ $lookup: { as: 'd', pipeline: "
                        + "[{ $documents: [{ a: 1 }] }] } }])");
        var policy = List.of(eq("orders", "tenant", 7));

        assertThat(applier.apply(joined, policy).command().pipeline()).hasSize(2)
                .first().isEqualTo(new Document("$match", new Document("tenant", 7)));
        assertThat(applier.apply(literal, policy).command()).isEqualTo(literal);
    }
}
