package com.bablsoft.accessflow.engine.mongodb;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.ConnectionTestResult;
import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DatasourceConnectionTestException;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.QueryAffectedRowsResult;
import com.bablsoft.accessflow.core.api.QueryDryRunResult;
import com.bablsoft.accessflow.core.api.QueryEngineContext;
import com.bablsoft.accessflow.core.api.QueryEngineDryRunRequest;
import com.bablsoft.accessflow.core.api.QueryEngineExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryEngineSampleRequest;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.SampleTableRequest;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.bablsoft.accessflow.core.api.UpdateExecutionResult;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.mongodb.MongoDBContainer;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Drives the full engine through the {@link MongoQueryEngine} SPI facade — the exact surface the
 * host calls after ServiceLoader discovery (AF-414) — against a real MongoDB container, proving
 * the AF-411 behaviour (CRUD/DDL in both query syntaxes, {@code $match} row-level security, field
 * masking, introspection, connection probing, eviction) is preserved in the plugin.
 */
class MongoQueryEngineIntegrationTest {

    // mongod 8.0+ refuses to start on Linux kernels 6.19 through 7.0.13 (SERVER-121912, the
    // vendored TCMalloc's rseq usage), which the GitHub ubuntu-24.04 runners now ship. 7.0 predates
    // that allocator and exercises the same driver surface.
    static final MongoDBContainer MONGO = new MongoDBContainer("mongo:7.0");

    // MONGO is a standalone server, which cannot run transactions; they need a replica set.
    static final MongoDBContainer REPLICA_SET = new MongoDBContainer("mongo:7.0").withReplicaSet();

    @BeforeAll
    static void startContainer() {
        MONGO.start();
        REPLICA_SET.start();
    }

    @AfterAll
    static void stopContainer() {
        MONGO.stop();
        REPLICA_SET.stop();
    }

    private MongoQueryEngine engine;
    private DatasourceConnectionDescriptor descriptor;

    @BeforeEach
    void setUp() {
        engine = new MongoQueryEngine();
        engine.initialize(new QueryEngineContext(
                TestMessages.keyEcho(), ciphertext -> ciphertext, Map.of(), Clock.systemUTC()));
        descriptor = descriptor("itest_" + UUID.randomUUID().toString().replace("-", ""));
        seedPeople();
    }

    /** Seed a few documents through the engine itself. */
    private void seedPeople() {
        run("db.people.insertMany(["
                + "{ name: 'Ada', team: 'eng', salary: 100, email: 'ada@x.io' },"
                + "{ name: 'Bo', team: 'eng', salary: 90, email: 'bo@x.io' },"
                + "{ name: 'Cy', team: 'sales', salary: 80, email: 'cy@x.io' } ])");
    }

    /** Point the test at the replica-set container, with the same seed data. */
    private void useReplicaSet() {
        descriptor = descriptor(REPLICA_SET.getHost(), REPLICA_SET.getFirstMappedPort(),
                "itest_" + UUID.randomUUID().toString().replace("-", ""));
        seedPeople();
    }

    @Test
    void engineIdMatchesConnectorId() {
        assertThat(engine.engineId()).isEqualTo("mongodb");
    }

    @Test
    void insertManyReportsAffectedCount() {
        var result = run("db.t.insertMany([{ a: 1 }, { a: 2 }])");
        assertThat(result).isInstanceOf(UpdateExecutionResult.class);
        assertThat(((UpdateExecutionResult) result).rowsAffected()).isEqualTo(2);
    }

    @Test
    void findReturnsDocumentsAsColumnsAndRows() {
        var result = (SelectExecutionResult) run("db.people.find({ team: 'eng' })");
        assertThat(result.rowCount()).isEqualTo(2);
        assertThat(result.columns()).extracting("name").contains("name", "team", "salary");
    }

    @Test
    void findHonoursLimitAndDetectsTruncation() {
        var result = (SelectExecutionResult) execute("db.people.find({})", QueryType.SELECT, 2,
                List.of(), List.of());
        assertThat(result.rows()).hasSize(2);
        assertThat(result.truncated()).isTrue();
    }

    @Test
    void aggregateGroups() {
        var result = (SelectExecutionResult) run(
                "db.people.aggregate([{ $group: { _id: '$team', total: { $sum: '$salary' } } }])");
        assertThat(result.rowCount()).isEqualTo(2);
    }

    @Test
    void countAndDistinct() {
        var count = (SelectExecutionResult) run("db.people.countDocuments({ team: 'eng' })");
        assertThat(count.rows().get(0).get(0)).isEqualTo(2L);
        var distinct = (SelectExecutionResult) run("db.people.distinct('team', {})");
        assertThat(distinct.rowCount()).isEqualTo(2);
    }

    @Test
    void jsonCommandFormExecutesThroughTheSamePath() {
        var result = (SelectExecutionResult) run(
                "{ \"find\": \"people\", \"filter\": { \"team\": \"eng\" } }");
        assertThat(result.rowCount()).isEqualTo(2);
    }

    @Test
    void updateAndDeleteReportCounts() {
        assertThat(((UpdateExecutionResult) run(
                "db.people.updateMany({ team: 'eng' }, { $set: { bonus: 1 } })")).rowsAffected())
                .isEqualTo(2);
        assertThat(((UpdateExecutionResult) run("db.people.deleteOne({ name: 'Cy' })"))
                .rowsAffected()).isEqualTo(1);
    }

    @Test
    void ddlCreateIndexDropCollection() {
        assertThat(((UpdateExecutionResult) run("db.people.createIndex({ email: 1 })"))
                .rowsAffected()).isZero();
        assertThat(((UpdateExecutionResult) run("db.t2.drop()")).rowsAffected()).isZero();
    }

    @Test
    void ddlCreateNamedIndexThenDropIt() {
        assertThat(((UpdateExecutionResult) run("db.people.createIndex({ name: 1 }, { name: 'name_idx' })"))
                .rowsAffected()).isZero();
        assertThat(((UpdateExecutionResult) run("db.people.dropIndex('name_idx')"))
                .rowsAffected()).isZero();
    }

    @Test
    void replaceOneAndFindOneAndUpdateReportCounts() {
        assertThat(((UpdateExecutionResult) run(
                "db.people.replaceOne({ name: 'Bo' }, { name: 'Bo', team: 'eng', salary: 95 })"))
                .rowsAffected()).isEqualTo(1);
        assertThat(((UpdateExecutionResult) run(
                "db.people.findOneAndUpdate({ name: 'Ada' }, { $set: { salary: 110 } })"))
                .rowsAffected()).isEqualTo(1);
        assertThat(((UpdateExecutionResult) run(
                "db.people.findOneAndUpdate({ name: 'Nobody' }, { $set: { x: 1 } })"))
                .rowsAffected()).isZero();
    }

    @Test
    void findHonoursSortSkipAndProjection() {
        var result = (SelectExecutionResult) run(
                "db.people.find({}, { name: 1, _id: 0 }).sort({ salary: -1 }).skip(1)");
        assertThat(result.columns()).extracting("name").containsExactly("name");
        assertThat(result.rowCount()).isEqualTo(2);
    }

    @Test
    void evictDatasourceClosesCachedClient() {
        run("db.people.find({})"); // opens + caches a client
        engine.evictDatasource(descriptor.id()); // close branch
        engine.evictDatasource(descriptor.id()); // no-op branch (already gone)
        // A subsequent query transparently reopens the client.
        assertThat(((SelectExecutionResult) run("db.people.find({})")).rowCount()).isEqualTo(3);
    }

    @Test
    void shutdownClosesAllClientsAndQueriesReopen() {
        run("db.people.find({})");
        engine.shutdown();
        assertThat(((SelectExecutionResult) run("db.people.find({})")).rowCount()).isEqualTo(3);
    }

    @Test
    void connectionProbeFailsForUnreachableHost() {
        assertThatThrownBy(() -> engine.testConnection(unreachableDescriptor()))
                .isInstanceOf(DatasourceConnectionTestException.class);
    }

    @Test
    void schemaIntrospectionFailsForUnreachableHost() {
        assertThatThrownBy(() -> engine.introspectSchema(unreachableDescriptor()))
                .isInstanceOf(DatasourceConnectionTestException.class);
    }

    private DatasourceConnectionDescriptor unreachableDescriptor() {
        // Override URI with a tiny server-selection timeout so the failure is fast.
        return new DatasourceConnectionDescriptor(UUID.randomUUID(), UUID.randomUUID(),
                DbType.MONGODB, null, null, "db", null, "", SslMode.DISABLE, 10, 1000, true, null,
                false, null, null, "mongodb://127.0.0.1:1/db?serverSelectionTimeoutMS=300", null,
                null, null, true);
    }

    @Test
    void rowSecurityFiltersDocuments() {
        var directive = new RowSecurityDirective(UUID.randomUUID(), "people", "team",
                RowSecurityOperator.EQUALS, List.of("sales"));
        var result = (SelectExecutionResult) execute("db.people.find({})", QueryType.SELECT, 100,
                List.of(directive), List.of());
        assertThat(result.rowCount()).isEqualTo(1);
        assertThat(result.appliedRowSecurityPolicyIds()).containsExactly(directive.policyId());
    }

    @Test
    void aPipelineCannotReadAPoliciedCollectionThroughAJoin() {
        var policy = List.of(salesOnly());
        // The union would add all three people, two of them outside the policy.
        var union = "db.notes.aggregate([{ $unionWith: 'people' }])";
        assertThat(engine.parse(union).referencedTables())
                .containsExactlyInAnyOrder("notes", "people");
        assertThat(((SelectExecutionResult) run(union)).rowCount()).isEqualTo(3);
        assertThatThrownBy(() -> execute(union, QueryType.SELECT, 100, policy, List.of()))
                .isInstanceOf(UnrewritableRowSecurityException.class);

        // The pipeline's own $match does not reach the copy of the collection it unions in.
        var selfUnion = "db.people.aggregate([{ $unionWith: 'people' }])";
        assertThatThrownBy(() -> execute(selfUnion, QueryType.SELECT, 100, policy, List.of()))
                .isInstanceOf(UnrewritableRowSecurityException.class);

        var lookup = "db.notes.aggregate([{ $lookup: { from: 'people', pipeline: [], as: 'p' } }])";
        assertThatThrownBy(() -> execute(lookup, QueryType.SELECT, 100, policy, List.of()))
                .isInstanceOf(UnrewritableRowSecurityException.class);
    }

    @Test
    void aNegatedPolicyOnANonStringFieldStillExcludesTheValue() {
        // MongoDB compares by BSON type: on its own, a string never equals the number 100, so a
        // $ne against the string matches every document.
        assertThat(count("people", "{ salary: { $ne: '100' } }")).isEqualTo(3);
        assertThat(count("people", "{ salary: { $nin: ['100', '90'] } }")).isEqualTo(3);

        var notEquals = new RowSecurityDirective(UUID.randomUUID(), "people", "salary",
                RowSecurityOperator.NOT_EQUALS, List.of("100"));
        var result = (SelectExecutionResult) execute("db.people.find({})", QueryType.SELECT, 100,
                List.of(notEquals), List.of());
        assertThat(result.rowCount()).isEqualTo(2);

        var notIn = new RowSecurityDirective(UUID.randomUUID(), "people", "salary",
                RowSecurityOperator.NOT_IN, List.of("100", "90"));
        result = (SelectExecutionResult) execute("db.people.find({})", QueryType.SELECT, 100,
                List.of(notIn), List.of());
        assertThat(result.rowCount()).isEqualTo(1);
    }

    @Test
    void aNegatedPolicyExcludesBooleanDecimalAndObjectIdValues() {
        run("db.flags.insertMany(["
                + "{ _id: ObjectId('65a000000000000000000001'), hidden: true, rate: NumberDecimal('0.1') },"
                + "{ _id: ObjectId('65a000000000000000000002'), hidden: false, rate: 0.1 },"
                + "{ _id: ObjectId('65a000000000000000000003'), rate: 2 } ])");

        assertThat(filteredCount("flags", "hidden", RowSecurityOperator.NOT_EQUALS, "true"))
                .isEqualTo(2);
        assertThat(filteredCount("flags", "rate", RowSecurityOperator.NOT_EQUALS, "0.1"))
                .isEqualTo(1);
        assertThat(filteredCount("flags", "_id", RowSecurityOperator.NOT_IN,
                "65a000000000000000000001", "65a000000000000000000003")).isEqualTo(1);
        // A string field keeps its plain comparison.
        assertThat(filteredCount("people", "team", RowSecurityOperator.NOT_EQUALS, "eng"))
                .isEqualTo(1);

        var owner = UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e");
        try (var client = com.mongodb.client.MongoClients.create(MONGO.getConnectionString())) {
            client.getDatabase(descriptor.databaseName()).getCollection("owned").insertMany(List.of(
                    new org.bson.Document("owner", new org.bson.BsonBinary(owner)),
                    new org.bson.Document("owner", new org.bson.BsonBinary(UUID.randomUUID()))));
        }
        assertThat(filteredCount("owned", "owner", RowSecurityOperator.NOT_EQUALS,
                owner.toString())).isEqualTo(1);
    }

    private long filteredCount(String collection, String field, RowSecurityOperator operator,
                               Object... values) {
        var directive = new RowSecurityDirective(UUID.randomUUID(), collection, field, operator,
                List.of(values));
        return ((SelectExecutionResult) execute("db." + collection + ".find({})",
                QueryType.SELECT, 100, List.of(directive), List.of())).rowCount();
    }

    @Test
    void aFindProjectionCannotRunServerSideJavaScript() {
        // The server does evaluate $function in a find projection (aggregation expressions are
        // allowed there since MongoDB 4.4), so the parser has to refuse it like anywhere else.
        var function = new org.bson.Document("$function", new org.bson.Document("body",
                "function(name) { return name + '!'; }")
                .append("args", List.of("$name")).append("lang", "js"));
        try (var client = com.mongodb.client.MongoClients.create(MONGO.getConnectionString())) {
            var first = client.getDatabase(descriptor.databaseName()).getCollection("people")
                    .find(new org.bson.Document("name", "Ada"))
                    .projection(new org.bson.Document("shout", function)).first();
            assertThat(first).containsEntry("shout", "Ada!");
        }

        assertThatThrownBy(() -> run("db.people.find({ name: 'Ada' }, { shout: { $function: {"
                + " body: \"function(name) { return name + '!'; }\", args: ['$name'],"
                + " lang: 'js' } } })"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessage("error.mongo.forbidden_operator [$function]");
    }

    @Test
    void columnMaskRedactsField() {
        var mask = new ColumnMaskDirective("people.email", MaskingStrategy.EMAIL, Map.of(),
                UUID.randomUUID());
        var result = (SelectExecutionResult) execute("db.people.find({ name: 'Ada' })",
                QueryType.SELECT, 100, List.of(), List.of(mask));
        int emailIdx = result.columns().stream().map(c -> c.name()).toList().indexOf("email");
        assertThat(result.rows().get(0).get(emailIdx)).isEqualTo("a***@x.io");
    }

    private static ColumnMaskDirective emailMask() {
        return new ColumnMaskDirective("people.email", MaskingStrategy.EMAIL, Map.of(),
                UUID.randomUUID());
    }

    @Test
    void distinctValuesOfAMaskedFieldAreMasked() {
        var result = (SelectExecutionResult) execute("db.people.distinct('email')",
                QueryType.SELECT, 100, List.of(), List.of(emailMask()));
        assertThat(result.columns()).extracting("name").containsExactly("email");
        assertThat(result.rows()).hasSize(3).allSatisfy(row ->
                assertThat(row.get(0).toString()).endsWith("***@x.io"));
    }

    @Test
    void aMaskedFieldCannotComeBackUnderAnotherName() {
        for (var query : List.of(
                "db.people.aggregate([{ $project: { x: '$email' } }])",
                "db.people.aggregate([{ $group: { _id: '$email' } }])",
                "db.people.aggregate([{ $project: { x: { $toUpper: '$email' } } }])",
                "db.people.find({}, { x: '$email' })",
                "db.people.aggregate([{ $project: { x: { $objectToArray: '$$ROOT' } } }])")) {
            // The server does return the address under the other name, or as a k/v pair.
            assertThat(run(query).toString()).as(query).containsIgnoringCase("ada@x.io");
            assertThatThrownBy(() -> execute(query, QueryType.SELECT, 100, List.of(),
                    List.of(emailMask())))
                    .as(query)
                    .isInstanceOf(InvalidSqlException.class)
                    .hasMessageStartingWith("error.mongo.masked_field_reference");
        }
    }

    @Test
    void aMaskFollowsItsFieldThroughAPipelineThatMovesWholeDocuments() {
        run("db.notes.insertOne({ who: 'Ada' })");
        for (var query : List.of(
                "db.people.aggregate([{ $group: { _id: '$team', docs: { $push: '$$ROOT' } } }])",
                "db.people.aggregate([{ $replaceRoot: { newRoot: { person: '$$ROOT' } } }])",
                "db.notes.aggregate([{ $lookup: { from: 'people', localField: 'who',"
                        + " foreignField: 'name', as: 'person' } }])",
                "db.people.aggregate([{ $project: { name: 1, email: 1 } }])")) {
            assertThat(run(query).toString()).as(query).contains("ada@x.io");
            var masked = execute(query, QueryType.SELECT, 100, List.of(), List.of(emailMask()));
            assertThat(masked.toString()).as(query).contains("a***@x.io")
                    .doesNotContain("ada@x.io");
        }
    }

    @Test
    void aPipelineThatDoesNotReadTheMaskedFieldIsUnaffected() {
        var result = (SelectExecutionResult) execute(
                "db.people.aggregate([{ $group: { _id: '$team', total: { $sum: '$salary' } } }])",
                QueryType.SELECT, 100, List.of(), List.of(emailMask()));
        assertThat(result.rowCount()).isEqualTo(2);
    }

    @Test
    void sampleTableReturnsCollectionDocuments() {
        var result = sample("people", 100, List.of(), List.of());
        assertThat(result.rowCount()).isEqualTo(3);
        assertThat(result.columns()).extracting("name").contains("name", "team", "email");
    }

    @Test
    void sampleTableHonoursRowCap() {
        var result = sample("people", 2, List.of(), List.of());
        assertThat(result.rows()).hasSize(2);
        assertThat(result.truncated()).isTrue();
    }

    @Test
    void sampleTableAppliesRowSecurity() {
        var directive = new RowSecurityDirective(UUID.randomUUID(), "people", "team",
                RowSecurityOperator.EQUALS, List.of("sales"));
        var result = sample("people", 100, List.of(directive), List.of());
        assertThat(result.rowCount()).isEqualTo(1);
        assertThat(result.appliedRowSecurityPolicyIds()).containsExactly(directive.policyId());
    }

    @Test
    void sampleTableAppliesColumnMask() {
        var mask = new ColumnMaskDirective("people.email", MaskingStrategy.EMAIL, Map.of(),
                UUID.randomUUID());
        var result = sample("people", 100, List.of(), List.of(mask));
        int emailIdx = result.columns().stream().map(c -> c.name()).toList().indexOf("email");
        assertThat(result.rows()).allSatisfy(row ->
                assertThat(row.get(emailIdx).toString()).contains("***"));
    }

    @Test
    void connectionProbePings() {
        ConnectionTestResult result = engine.testConnection(descriptor);
        assertThat(result.ok()).isTrue();
    }

    @Test
    void schemaIntrospectionListsCollectionsAndFields() {
        var schema = engine.introspectSchema(descriptor);
        var collection = schema.schemas().get(0).tables().stream()
                .filter(t -> t.name().equals("people")).findFirst().orElseThrow();
        assertThat(collection.columns()).extracting("name").contains("_id", "name", "team");
        assertThat(collection.columns().stream().filter(c -> c.name().equals("_id"))
                .findFirst().orElseThrow().primaryKey()).isTrue();
    }

    @Test
    void dryRunFindReturnsQueryPlannerPlan() {
        var result = dryRun("db.people.find({ team: 'eng' })", List.of());
        assertThat(result.supported()).isTrue();
        assertThat(result.queryType()).isEqualTo(QueryType.SELECT);
        assertThat(result.plan()).isNotNull();
        assertThat(result.rawPlan()).isNotNull();
    }

    @Test
    void dryRunUpdatePlansWithoutMutating() {
        var result = dryRun("db.people.updateMany({ team: 'eng' }, { $set: { bonus: 5 } })", List.of());
        assertThat(result.supported()).isTrue();
        assertThat(result.queryType()).isEqualTo(QueryType.UPDATE);
        // No mutation occurred: no document gained the bonus field.
        var withBonus = (SelectExecutionResult) run("db.people.find({ bonus: 5 })");
        assertThat(withBonus.rowCount()).isZero();
    }

    @Test
    void dryRunInsertIsUnsupportedAndDoesNotInsert() {
        var result = dryRun("db.people.insertOne({ name: 'Zed' })", List.of());
        assertThat(result.supported()).isFalse();
        assertThat(((SelectExecutionResult) run("db.people.find({ name: 'Zed' })")).rowCount())
                .isZero();
    }

    @Test
    void dryRunAppliesRowSecurity() {
        var directive = new RowSecurityDirective(UUID.randomUUID(), "people", "team",
                RowSecurityOperator.EQUALS, List.of("sales"));
        var result = dryRun("db.people.find({})", List.of(directive));
        assertThat(result.supported()).isTrue();
        assertThat(result.appliedRowSecurityPolicyIds()).containsExactly(directive.policyId());
    }

    @Test
    void countAffectedRowsForDeleteManyCountsWithoutMutating() {
        var result = countAffectedRows("db.people.deleteMany({ team: 'eng' })", List.of());
        assertThat(result.supported()).isTrue();
        assertThat(result.engineId()).isEqualTo("mongodb");
        assertThat(result.affectedRows()).isEqualTo(2L);
        // No mutation occurred: all three documents survive.
        assertThat(((SelectExecutionResult) run("db.people.find({})")).rowCount()).isEqualTo(3);
    }

    @Test
    void countAffectedRowsForUpdateManyCountsMatchingDocuments() {
        var result = countAffectedRows(
                "db.people.updateMany({ salary: { $gte: 90 } }, { $set: { bonus: 1 } })", List.of());
        assertThat(result.supported()).isTrue();
        assertThat(result.affectedRows()).isEqualTo(2L);
        assertThat(((SelectExecutionResult) run("db.people.find({ bonus: 1 })")).rowCount())
                .isZero();
    }

    @Test
    void countAffectedRowsCapsSingleDocumentOperationsAtOne() {
        var result = countAffectedRows("db.people.deleteOne({ team: 'eng' })", List.of());
        assertThat(result.supported()).isTrue();
        assertThat(result.affectedRows()).isEqualTo(1L);
    }

    @Test
    void countAffectedRowsAppliesRowSecurity() {
        var directive = new RowSecurityDirective(UUID.randomUUID(), "people", "team",
                RowSecurityOperator.EQUALS, List.of("sales"));
        var result = countAffectedRows("db.people.deleteMany({})", List.of(directive));
        assertThat(result.supported()).isTrue();
        assertThat(result.affectedRows()).isEqualTo(1L);
    }

    @Test
    void countAffectedRowsIsUnsupportedForReads() {
        var result = countAffectedRows("db.people.find({})", List.of());
        assertThat(result.supported()).isFalse();
        assertThat(result.affectedRows()).isNull();
    }

    // ---- batches, bulkWrite, transactions, upsert (#1264) ---------------------------------------

    private long affected(String query) {
        return ((UpdateExecutionResult) run(query)).rowsAffected();
    }

    private long count(String collection, String filter) {
        return ((SelectExecutionResult) run("db." + collection + ".find(" + filter + ")"))
                .rowCount();
    }

    private static RowSecurityDirective salesOnly() {
        return new RowSecurityDirective(UUID.randomUUID(), "people", "team",
                RowSecurityOperator.EQUALS, List.of("sales"));
    }

    @Test
    void theIssueScriptRunsBothUpdates() {
        run("db.test_collection.insertMany([{ Id: \"25332\", total: 1 },"
                + " { Id: \"20261115\", total: 2 }])");

        long affected = affected("""
                db.test_collection.updateOne({ Id: "25332" }, { $set: { total: NumberLong("4957626553"), updatedAt: new Date() } });
                db.test_collection.updateOne({ Id: "20261115" }, { $set: { total: NumberLong("1597905496"), updatedAt: new Date() } });
                """);

        assertThat(affected).isEqualTo(2);
        assertThat(count("test_collection", "{ Id: \"25332\", total: 4957626553 }")).isEqualTo(1);
        assertThat(count("test_collection",
                "{ Id: \"20261115\", total: 1597905496, updatedAt: { $exists: true } }"))
                .isEqualTo(1);
    }

    @Test
    void bulkWriteAppliesMixedOperationsInOrder() {
        long affected = affected("""
                db.people.bulkWrite([
                  { insertOne: { document: { name: 'Di', team: 'ops', salary: 70 } } },
                  { updateOne: { filter: { name: 'Di' }, update: { $set: { salary: 75 } } } },
                  { updateMany: { filter: { team: 'eng' }, update: { $inc: { salary: 5 } } } },
                  { replaceOne: { filter: { name: 'Cy' }, replacement: { name: 'Cy', team: 'sales', salary: 1 } } },
                  { deleteOne: { filter: { name: 'Bo' } } }
                ])""");

        // 1 inserted + 1 matched + 2 matched + 1 matched + 1 deleted
        assertThat(affected).isEqualTo(6);
        // The second operation saw the document the first one inserted.
        assertThat(count("people", "{ name: 'Di', salary: 75 }")).isEqualTo(1);
        assertThat(count("people", "{ name: 'Ada', salary: 105 }")).isEqualTo(1);
        assertThat(count("people", "{ name: 'Cy', salary: 1 }")).isEqualTo(1);
        assertThat(count("people", "{ name: 'Bo' }")).isZero();
        assertThat(engine.parse("db.people.bulkWrite([{ insertOne: { document: { a: 1 } } },"
                + " { deleteOne: { filter: { a: 1 } } }])").type()).isEqualTo(QueryType.DELETE);
    }

    @Test
    void aBatchRunsAcrossCollectionsInSubmissionOrder() {
        long affected = affected("db.orders.insertOne({ _id: 1, status: 'new' });"
                + " db.ledger.insertOne({ order: 1 });"
                + " db.orders.updateOne({ _id: 1 }, { $set: { status: 'paid' } })");

        assertThat(affected).isEqualTo(3);
        assertThat(count("orders", "{ status: 'paid' }")).isEqualTo(1);
        assertThat(count("ledger", "{ order: 1 }")).isEqualTo(1);
    }

    @Test
    void everyElementOfAJsonUpdatesAndDeletesArrayIsApplied() {
        long updated = affected("""
                { "update": "people", "updates": [
                    { "q": { "name": "Ada" }, "u": { "$set": { "flag": 1 } } },
                    { "q": { "team": "eng" }, "u": { "$set": { "seen": true } }, "multi": true }
                ] }""");
        assertThat(updated).isEqualTo(3);
        assertThat(count("people", "{ flag: 1 }")).isEqualTo(1);
        assertThat(count("people", "{ seen: true }")).isEqualTo(2);

        long deleted = affected("""
                { "delete": "people", "deletes": [
                    { "q": { "name": "Ada" }, "limit": 1 },
                    { "q": { "team": "sales" }, "limit": 0 }
                ] }""");
        assertThat(deleted).isEqualTo(2);
        assertThat(count("people", "{}")).isEqualTo(1);
    }

    @Test
    void anOrderedBatchStopsAtTheFailureAndKeepsEarlierWrites() {
        assertThatThrownBy(() -> run("db.t.insertOne({ _id: 1 }); db.t.insertOne({ _id: 1 });"
                + " db.t.insertOne({ _id: 3 })"))
                .isInstanceOf(QueryExecutionFailedException.class)
                .hasMessage("error.mongo.batch_failed [2, 3, 1, 0]")
                .satisfies(ex -> {
                    var failed = (QueryExecutionFailedException) ex;
                    assertThat(failed.detail()).contains("#2: ", "E11000");
                    assertThat(failed.vendorCode()).isEqualTo(11000);
                });
        // Operation 1 stays applied; operation 3 never ran.
        assertThat(count("t", "{ _id: 1 }")).isEqualTo(1);
        assertThat(count("t", "{}")).isEqualTo(1);
    }

    @Test
    void anUnorderedBulkWriteAppliesEverythingThatCanBeApplied() {
        assertThatThrownBy(() -> run("db.t.bulkWrite([{ insertOne: { document: { _id: 1 } } },"
                + " { insertOne: { document: { _id: 1 } } },"
                + " { insertOne: { document: { _id: 3 } } }], { ordered: false })"))
                .isInstanceOf(QueryExecutionFailedException.class)
                .hasMessage("error.mongo.batch_failed [2, 3, 2, 0]");
        assertThat(count("t", "{}")).isEqualTo(2);
        assertThat(count("t", "{ _id: 3 }")).isEqualTo(1);
    }

    @Test
    void aFailedInsertManyInABatchReportsTheDocumentItAlreadyWrote() {
        assertThatThrownBy(() -> run(
                "db.t.insertMany([{ _id: 1 }, { _id: 1 }]); db.t.deleteOne({ _id: 9 })"))
                .isInstanceOf(QueryExecutionFailedException.class)
                // operation 1 of 2 failed, 0 other operations completed, 1 document already written
                .hasMessage("error.mongo.batch_failed [1, 2, 0, 1]");
        assertThat(count("t", "{}")).isEqualTo(1);
    }

    @Test
    void regexLiteralsFilterAsWritten() {
        assertThat(count("people", "{ name: /^A/ }")).isEqualTo(1);
        assertThat(count("people", "{ email: /@X\\.IO$/i }")).isEqualTo(3);
        run("db.pages.insertMany([{ url: 'https://a.io/x' }, { url: 'ftp://b.io/y' }])");
        // The "//" inside the pattern is part of the regex, not a comment.
        assertThat(count("pages", "{ url: /^https?:\\/\\// }")).isEqualTo(1);
        assertThat(affected("db.pages.deleteMany({ url: /^ftp:\\/\\// }); // tidy up\n"
                + "db.pages.updateOne({ url: /^https:\\/\\// }, { $set: { ok: true } })"))
                .isEqualTo(2);
        assertThat(count("pages", "{ ok: true }")).isEqualTo(1);
    }

    @Test
    void insertManyIsOrderedUnlessToldOtherwise() {
        assertThatThrownBy(() -> run(
                "db.t.insertMany([{ _id: 1 }, { _id: 1 }, { _id: 3 }], { ordered: false })"))
                .isInstanceOf(QueryExecutionFailedException.class);
        assertThat(count("t", "{}")).isEqualTo(2);

        assertThatThrownBy(() -> run("db.u.insertMany([{ _id: 1 }, { _id: 1 }, { _id: 3 }])"))
                .isInstanceOf(QueryExecutionFailedException.class);
        assertThat(count("u", "{}")).isEqualTo(1);
    }

    @Test
    void aTransactionAppliesEverythingOnCommitInEitherSpelling() {
        useReplicaSet();
        var sqlStyle = "BEGIN; db.orders.insertOne({ _id: 1, status: 'new' });"
                + " db.people.updateOne({ name: 'Ada' }, { $set: { orders: 1 } }); COMMIT;";
        assertThat(engine.parse(sqlStyle).transactional()).isTrue();
        assertThat(affected(sqlStyle)).isEqualTo(2);

        var shellStyle = "session.startTransaction();\n"
                + "db.orders.insertOne({ _id: 2, status: 'new' });\n"
                + "db.people.updateOne({ name: 'Bo' }, { $set: { orders: 1 } });\n"
                + "session.commitTransaction();";
        assertThat(affected(shellStyle)).isEqualTo(2);

        assertThat(count("orders", "{}")).isEqualTo(2);
        assertThat(count("people", "{ orders: 1 }")).isEqualTo(2);
    }

    @Test
    void aFailedTransactionLeavesNothingApplied() {
        useReplicaSet();
        assertThatThrownBy(() -> run("BEGIN; db.t.insertOne({ _id: 1 });"
                + " db.people.updateMany({}, { $set: { touched: true } });"
                + " db.t.insertOne({ _id: 1 }); COMMIT"))
                .isInstanceOf(QueryExecutionFailedException.class)
                .hasMessage("error.mongo.transaction_failed [3, 3]")
                .satisfies(ex -> assertThat(((QueryExecutionFailedException) ex).detail())
                        .contains("E11000"));
        assertThat(count("t", "{}")).isZero();
        assertThat(count("people", "{ touched: true }")).isZero();
    }

    @Test
    void aStandaloneServerRefusesATransactionButStillRunsAPlainBatch() {
        assertThatThrownBy(() -> run("BEGIN; db.t.insertOne({ _id: 1 }); COMMIT"))
                .isInstanceOf(QueryExecutionFailedException.class)
                .hasMessage("error.mongo.transactions_unsupported");
        assertThat(count("t", "{}")).isZero();

        assertThat(affected("db.t.insertOne({ _id: 1 }); db.t.insertOne({ _id: 2 })"))
                .isEqualTo(2);
    }

    @Test
    void aBatchOutsideATransactionBehavesTheSameOnAReplicaSet() {
        useReplicaSet();
        assertThatThrownBy(() -> run("db.t.insertOne({ _id: 1 }); db.t.insertOne({ _id: 1 });"
                + " db.t.insertOne({ _id: 3 })"))
                .hasMessage("error.mongo.batch_failed [2, 3, 1, 0]");
        // No envelope, no rollback — whatever the deployment could have offered.
        assertThat(count("t", "{}")).isEqualTo(1);
    }

    @Test
    void upsertInsertsWhenNothingMatchesAndCountsTheDocument() {
        var upsertZed = "db.people.updateOne({ name: 'Zed' }, { $set: { team: 'ops' } },"
                + " { upsert: true })";
        assertThat(affected(upsertZed)).isEqualTo(1);
        assertThat(count("people", "{ name: 'Zed', team: 'ops' }")).isEqualTo(1);
        // A second run matches the document it inserted and inserts nothing more.
        assertThat(affected(upsertZed)).isEqualTo(1);
        assertThat(count("people", "{ name: 'Zed' }")).isEqualTo(1);

        // Without the option nothing is inserted.
        assertThat(affected("db.people.updateOne({ name: 'Nobody' }, { $set: { team: 'x' } })"))
                .isZero();
        assertThat(count("people", "{ name: 'Nobody' }")).isZero();

        assertThat(affected("db.people.replaceOne({ name: 'Yan' }, { name: 'Yan', team: 'ops' },"
                + " { upsert: true })")).isEqualTo(1);
        assertThat(affected("db.people.findOneAndUpdate({ name: 'Xi' }, { $set: { team: 'ops' } },"
                + " { upsert: true })")).isEqualTo(1);
        assertThat(affected("db.people.bulkWrite([{ updateOne: { filter: { name: 'Wu' },"
                + " update: { $set: { team: 'ops' } }, upsert: true } },"
                + " { deleteOne: { filter: { name: 'Nobody' } } }])")).isEqualTo(1);
        assertThat(affected("{ \"update\": \"people\", \"updates\": [ { \"q\": { \"name\": \"Vi\" },"
                + " \"u\": { \"$set\": { \"team\": \"ops\" } }, \"upsert\": true } ] }"))
                .isEqualTo(1);
        assertThat(count("people", "{ team: 'ops' }")).isEqualTo(5);
    }

    @Test
    void upsertIsRefusedOnACollectionWithARowSecurityPolicy() {
        assertThatThrownBy(() -> execute("db.people.updateOne({ name: 'Zed' },"
                        + " { $set: { team: 'ops' } }, { upsert: true })",
                QueryType.UPDATE, 100, List.of(salesOnly()), List.of()))
                .isInstanceOf(UnrewritableRowSecurityException.class);
        assertThat(count("people", "{ name: 'Zed' }")).isZero();
    }

    @Test
    void upsertKeepsItsDryRunAndAffectedRowCountWithoutWriting() {
        var nothingMatches = "db.people.updateOne({ name: 'Zed' }, { $set: { team: 'ops' } },"
                + " { upsert: true })";
        assertThat(countAffectedRows(nothingMatches, List.of()).affectedRows()).isEqualTo(1L);
        assertThat(dryRun(nothingMatches, List.of()).supported()).isTrue();
        assertThat(count("people", "{ name: 'Zed' }")).isZero();

        var twoMatch = "db.people.updateMany({ team: 'eng' }, { $set: { x: 1 } },"
                + " { upsert: true })";
        assertThat(countAffectedRows(twoMatch, List.of()).affectedRows()).isEqualTo(2L);
    }

    @Test
    void rowSecurityIsMergedIntoEveryOperationOfABatch() {
        var directive = salesOnly();
        var result = (UpdateExecutionResult) execute(
                "db.people.updateMany({}, { $set: { seen: true } });"
                        + " db.people.deleteMany({ salary: { $gte: 90 } })",
                QueryType.DELETE, 100, List.of(directive), List.of());

        // Only Cy (sales) is visible: the update touches one document, and the delete matches
        // none, because both documents earning 90 or more are in eng.
        assertThat(result.rowsAffected()).isEqualTo(1);
        assertThat(result.appliedRowSecurityPolicyIds()).containsExactly(directive.policyId());
        assertThat(count("people", "{}")).isEqualTo(3);
        assertThat(count("people", "{ seen: true }")).isEqualTo(1);
    }

    @Test
    void aPoliciedInsertRejectsTheWholeBatchWithNothingWritten() {
        assertThatThrownBy(() -> execute("db.audit.insertOne({ note: 'x' });"
                        + " db.people.updateMany({}, { $set: { seen: true } });"
                        + " db.people.insertOne({ name: 'Zed' })",
                QueryType.UPDATE, 100, List.of(salesOnly()), List.of()))
                .isInstanceOf(UnrewritableRowSecurityException.class);
        assertThat(count("audit", "{}")).isZero();
        assertThat(count("people", "{ seen: true }")).isZero();
    }

    @Test
    void commentsAndBlankStatementsAreIgnored() {
        long affected = affected("""
                // fix-up — don't run twice
                db.people.updateOne({ name: 'Ada' }, { $set: { note: 'a // b' } }); /* first */

                /* second,
                   on two lines */
                db.people.updateOne({ name: 'Bo' }, { $set: { note: 'c' } });;
                """);

        assertThat(affected).isEqualTo(2);
        assertThat(count("people", "{ note: 'a // b' }")).isEqualTo(1);
        assertThat(count("people", "{ note: 'c' }")).isEqualTo(1);
    }

    @Test
    void aBatchHasNoDryRunOrCountButAOneOperationBulkWriteDoes() {
        var batch = "db.people.updateMany({ team: 'eng' }, { $set: { x: 1 } });"
                + " db.people.deleteMany({ team: 'sales' })";
        assertThat(dryRun(batch, List.of()).supported()).isFalse();
        assertThat(countAffectedRows(batch, List.of()).supported()).isFalse();
        assertThat(count("people", "{}")).isEqualTo(3);
        assertThat(count("people", "{ x: 1 }")).isZero();

        var oneOperation = "db.people.bulkWrite([{ deleteMany: { filter: { team: 'eng' } } }])";
        assertThat(dryRun(oneOperation, List.of()).supported()).isTrue();
        assertThat(countAffectedRows(oneOperation, List.of()).affectedRows()).isEqualTo(2L);
        assertThat(affected(oneOperation)).isEqualTo(2);
    }

    @Test
    void aWriteOptionTheEngineDoesNotHonourIsRefusedBeforeAnythingRuns() {
        assertThatThrownBy(() -> run("db.people.updateMany({ name: 'ada' }, { $set: { x: 1 } },"
                + " { collation: { locale: 'en', strength: 2 } })"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("error.mongo.unsupported_option");
        assertThat(count("people", "{ x: 1 }")).isZero();
    }

    // ---- feature combinations and failure paths against a real server (#1264) ------------------

    @Test
    void aTransactionMayHoldABulkWriteAndAnUpsert() {
        useReplicaSet();
        long affected = affected("""
                BEGIN;
                db.orders.bulkWrite([
                  { insertOne: { document: { _id: 1, status: 'new' } } },
                  { updateOne: { filter: { _id: 2 }, update: { $set: { status: 'new' } }, upsert: true } }
                ], { ordered: false });
                db.people.updateMany({ team: 'eng' }, { $set: { orders: 2 } });
                COMMIT;""");

        // 1 inserted + 1 upserted + 2 matched
        assertThat(affected).isEqualTo(4);
        assertThat(count("orders", "{ status: 'new' }")).isEqualTo(2);
        assertThat(count("people", "{ orders: 2 }")).isEqualTo(2);
    }

    @Test
    void orderedFalseHasNoEffectInsideATransaction() {
        useReplicaSet();
        // Outside a transaction the unordered call would keep _id 1 and _id 3 (see
        // anUnorderedBulkWriteAppliesEverythingThatCanBeApplied). Inside one, nothing survives.
        assertThatThrownBy(() -> run("BEGIN; db.t.bulkWrite(["
                + "{ insertOne: { document: { _id: 1 } } },"
                + "{ insertOne: { document: { _id: 1 } } },"
                + "{ insertOne: { document: { _id: 3 } } }], { ordered: false }); COMMIT"))
                .isInstanceOf(QueryExecutionFailedException.class)
                .hasMessage("error.mongo.transaction_failed [2, 3]");
        assertThat(count("t", "{}")).isZero();
    }

    @Test
    void aFailedTransactionRollsBackAnUpsertAsWell() {
        useReplicaSet();
        run("db.t.insertOne({ _id: 1 })");
        assertThatThrownBy(() -> run("session.startTransaction();"
                + " db.people.updateOne({ name: 'Zed' }, { $set: { team: 'ops' } }, { upsert: true });"
                + " db.t.insertOne({ _id: 1 }); session.commitTransaction()"))
                .isInstanceOf(QueryExecutionFailedException.class)
                .hasMessage("error.mongo.transaction_failed [2, 2]");
        assertThat(count("people", "{ name: 'Zed' }")).isZero();
    }

    @Test
    void rowSecurityAppliesToEveryOperationInsideATransaction() {
        useReplicaSet();
        var directive = salesOnly();
        var result = (UpdateExecutionResult) execute(
                "BEGIN; db.people.updateMany({}, { $set: { seen: true } });"
                        + " db.people.deleteMany({ salary: { $gte: 90 } }); COMMIT",
                QueryType.DELETE, 100, List.of(directive), List.of());

        // Only Cy (sales) is visible: one document updated, none deleted.
        assertThat(result.rowsAffected()).isEqualTo(1);
        assertThat(result.appliedRowSecurityPolicyIds()).containsExactly(directive.policyId());
        assertThat(count("people", "{}")).isEqualTo(3);
        assertThat(count("people", "{ seen: true }")).isEqualTo(1);
    }

    @Test
    void aPoliciedInsertOrUpsertRejectsATransactionBeforeItStarts() {
        useReplicaSet();
        for (var unfilterable : List.of(
                "db.people.insertOne({ name: 'Zed' })",
                "db.people.updateOne({ name: 'Zed' }, { $set: { team: 'ops' } }, { upsert: true })")) {
            assertThatThrownBy(() -> execute(
                    "BEGIN; db.audit.insertOne({ note: 'x' }); " + unfilterable + "; COMMIT",
                    QueryType.UPDATE, 100, List.of(salesOnly()), List.of()))
                    .as(unfilterable)
                    .isInstanceOf(UnrewritableRowSecurityException.class);
        }
        assertThat(count("audit", "{}")).isZero();
        assertThat(count("people", "{ name: 'Zed' }")).isZero();
    }

    @Test
    void aFailedUnorderedCallStopsTheBatchBeforeTheNextStatement() {
        assertThatThrownBy(() -> run("db.t.bulkWrite(["
                + "{ insertOne: { document: { _id: 1 } } },"
                + "{ insertOne: { document: { _id: 1 } } },"
                + "{ insertOne: { document: { _id: 3 } } }], { ordered: false });"
                + " db.t.insertOne({ _id: 4 })"))
                .isInstanceOf(QueryExecutionFailedException.class)
                // operation 2 of 4 failed, 2 others completed, the failed one wrote nothing
                .hasMessage("error.mongo.batch_failed [2, 4, 2, 0]");
        // Both writes of the unordered call that could run did; the statement after it did not.
        assertThat(count("t", "{}")).isEqualTo(2);
        assertThat(count("t", "{ _id: 4 }")).isZero();
    }

    @Test
    void anUnorderedInsertManyInsideABatchKeepsWhatDidNotCollide() {
        assertThatThrownBy(() -> run("db.t.insertOne({ _id: 0 });"
                + " db.t.insertMany([{ _id: 1 }, { _id: 1 }, { _id: 3 }], { ordered: false });"
                + " db.t.insertOne({ _id: 9 })"))
                .isInstanceOf(QueryExecutionFailedException.class)
                // operation 2 of 3 failed, 1 other completed, the failed one wrote 2 documents
                .hasMessage("error.mongo.batch_failed [2, 3, 1, 2]");
        assertThat(count("t", "{}")).isEqualTo(3);
        assertThat(count("t", "{ _id: 3 }")).isEqualTo(1);
        assertThat(count("t", "{ _id: 9 }")).isZero();
    }

    @Test
    void aJsonUpdateStopsAtAFailureUnlessItSaysOrderedFalse() {
        // $inc on a string fails on the server for that one element.
        var updates = """
                "updates": [
                  { "q": { "name": "Ada" }, "u": { "$set": { "%1$s": 1 } } },
                  { "q": { "name": "Bo" },  "u": { "$inc": { "name": 1 } } },
                  { "q": { "name": "Cy" },  "u": { "$set": { "%1$s": 1 } } } ]""";

        assertThatThrownBy(() -> run("{ \"update\": \"people\", " + updates.formatted("a") + " }"))
                .hasMessage("error.mongo.batch_failed [2, 3, 1, 0]");
        assertThat(count("people", "{ a: 1 }")).isEqualTo(1);

        assertThatThrownBy(() -> run("{ \"update\": \"people\", \"ordered\": false, "
                + updates.formatted("b") + " }"))
                .hasMessage("error.mongo.batch_failed [2, 3, 2, 0]");
        assertThat(count("people", "{ b: 1 }")).isEqualTo(2);
    }

    @Test
    void aJsonDeleteAndInsertHonourOrderedFalse() {
        // An unknown query operator fails the first delete on the server; the second still runs.
        assertThatThrownBy(() -> run("""
                { "delete": "people", "ordered": false, "deletes": [
                    { "q": { "$nope": 1 }, "limit": 0 },
                    { "q": { "name": "Cy" }, "limit": 1 } ] }"""))
                .hasMessage("error.mongo.batch_failed [1, 2, 1, 0]");
        assertThat(count("people", "{ name: 'Cy' }")).isZero();
        assertThat(count("people", "{}")).isEqualTo(2);

        run("db.t.insertOne({ _id: 2 })");
        assertThatThrownBy(() -> run("{ \"insert\": \"t\", \"ordered\": false,"
                + " \"documents\": [ { \"_id\": 1 }, { \"_id\": 2 }, { \"_id\": 3 } ] }"))
                .isInstanceOf(QueryExecutionFailedException.class);
        assertThat(count("t", "{}")).isEqualTo(3);
    }

    @Test
    void upsertThroughUpdateManyAndFindAndModifyInsertsToo() {
        var upsertOps = "db.people.updateMany({ team: 'ops' }, { $set: { seen: true } },"
                + " { upsert: true })";
        assertThat(affected(upsertOps)).isEqualTo(1);
        assertThat(count("people", "{ team: 'ops', seen: true }")).isEqualTo(1);
        run("db.people.insertOne({ name: 'Op', team: 'ops' })");
        // Now two documents match, so it is a plain multi-update and inserts nothing.
        assertThat(affected(upsertOps)).isEqualTo(2);
        assertThat(count("people", "{ team: 'ops' }")).isEqualTo(2);

        assertThat(affected("{ \"findAndModify\": \"people\", \"query\": { \"name\": \"Uma\" },"
                + " \"update\": { \"$set\": { \"team\": \"qa\" } }, \"upsert\": true }"))
                .isEqualTo(1);
        assertThat(count("people", "{ name: 'Uma', team: 'qa' }")).isEqualTo(1);
    }

    @Test
    void aDocumentTheDriverRefusesMidBatchStillReportsWhatRan() {
        // A NUL in a field name is refused by the driver before the write is sent. It is written
        // here as the JSON escape, split so this source file holds no unicode escape of its own.
        var nulKey = "\"a" + "\\" + "u0000b\"";
        assertThatThrownBy(() -> run("db.t.insertOne({ _id: 1 });"
                + " db.t.insertOne({ _id: 2, " + nulKey + ": 1 }); db.t.insertOne({ _id: 3 })"))
                .isInstanceOf(QueryExecutionFailedException.class)
                .hasMessage("error.mongo.batch_failed [2, 3, 1, 0]");
        assertThat(count("t", "{}")).isEqualTo(1);
    }

    @Test
    void anUnacknowledgedBatchRunsAndCountsNothing() {
        // w=0: the server does not report what it wrote, so there is nothing to count.
        var database = "itest_" + UUID.randomUUID().toString().replace("-", "");
        descriptor = new DatasourceConnectionDescriptor(UUID.randomUUID(), UUID.randomUUID(),
                DbType.MONGODB, null, null, database, null, "", SslMode.DISABLE, 10, 1000, true,
                null, false, null, null,
                "mongodb://" + MONGO.getHost() + ":" + MONGO.getFirstMappedPort() + "/" + database
                        + "?w=0", null, null, null, true);

        assertThat(affected("db.t.insertOne({ _id: 1 }); db.t.insertOne({ _id: 2 })")).isZero();

        // Fire-and-forget writes may land a moment after the call returns.
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (count("t", "{}") < 2 && System.nanoTime() < deadline) {
            java.util.concurrent.locks.LockSupport.parkNanos(Duration.ofMillis(50).toNanos());
        }
        assertThat(count("t", "{}")).isEqualTo(2);
    }

    @Test
    void aShardedClusterRunsATransactionThroughItsRouter() {
        try (var sharded = new MongoDBContainer("mongo:7.0").withSharding()) {
            sharded.start();
            descriptor = descriptor(sharded.getHost(), sharded.getFirstMappedPort(),
                    "itest_" + UUID.randomUUID().toString().replace("-", ""));
            run("db.t.insertOne({ _id: 0 })");

            assertThat(affected("BEGIN; db.t.insertOne({ _id: 1 });"
                    + " db.t.updateOne({ _id: 0 }, { $set: { seen: true } }); COMMIT")).isEqualTo(2);
            assertThat(count("t", "{}")).isEqualTo(2);

            assertThatThrownBy(() -> run("BEGIN; db.t.insertOne({ _id: 5 });"
                    + " db.t.insertOne({ _id: 1 }); COMMIT"))
                    .isInstanceOf(QueryExecutionFailedException.class)
                    .hasMessage("error.mongo.transaction_failed [2, 2]");
            assertThat(count("t", "{ _id: 5 }")).isZero();
            engine.evictDatasource(descriptor.id());
        }
    }

    private QueryAffectedRowsResult countAffectedRows(String query,
                                                      List<RowSecurityDirective> rls) {
        var type = engine.parse(query).type();
        var request = new QueryExecutionRequest(descriptor.id(), query, type, null, null,
                List.of(), List.of(), rls, false, List.of(query));
        return engine.countAffectedRows(new QueryEngineDryRunRequest(request, descriptor,
                Duration.ofSeconds(10)));
    }

    private QueryDryRunResult dryRun(String query, List<RowSecurityDirective> rls) {
        var type = engine.parse(query).type();
        var request = new QueryExecutionRequest(descriptor.id(), query, type, null, null,
                List.of(), List.of(), rls, false, List.of(query));
        return engine.dryRun(new QueryEngineDryRunRequest(request, descriptor,
                Duration.ofSeconds(10)));
    }

    private Object run(String query) {
        return execute(query, engine.parse(query).type(), 1000, List.of(), List.of());
    }

    private SelectExecutionResult sample(String table, int maxRows,
                                         List<RowSecurityDirective> rls,
                                         List<ColumnMaskDirective> masks) {
        var request = new SampleTableRequest(descriptor.id(), descriptor.databaseName(), table,
                List.of(), masks, rls, null, null);
        return (SelectExecutionResult) engine.sampleTable(new QueryEngineSampleRequest(request,
                descriptor, maxRows, Duration.ofSeconds(10)));
    }

    private Object execute(String query, QueryType type, int maxRows,
                           List<RowSecurityDirective> rls, List<ColumnMaskDirective> masks) {
        var request = new QueryExecutionRequest(descriptor.id(), query, type, null, null,
                List.of(), masks, rls, false, List.of(query));
        return engine.execute(new QueryEngineExecutionRequest(request, descriptor, maxRows,
                Duration.ofSeconds(10)));
    }

    private DatasourceConnectionDescriptor descriptor(String database) {
        return descriptor(MONGO.getHost(), MONGO.getFirstMappedPort(), database);
    }

    private static DatasourceConnectionDescriptor descriptor(String host, int port,
                                                             String database) {
        return new DatasourceConnectionDescriptor(UUID.randomUUID(), UUID.randomUUID(),
                DbType.MONGODB, host, port, database, null, "",
                SslMode.DISABLE, 10, 1000, true, null, false, null, null, null, null, null, null,
                true);
    }
}
