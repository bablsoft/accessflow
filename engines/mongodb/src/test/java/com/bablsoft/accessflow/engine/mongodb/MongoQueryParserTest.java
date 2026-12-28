package com.bablsoft.accessflow.engine.mongodb;

import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MongoQueryParserTest {

    private final MongoQueryParser parser = new MongoQueryParser(
            TestMessages.of(Map.of("error.mongo.argument_required", "missing {0}")));

    // ---- shell form ----

    @Test
    void parsesShellFindWithFilter() {
        var result = parser.parse("db.users.find({ age: { $gt: 21 } })");
        assertThat(result.type()).isEqualTo(QueryType.SELECT);
        assertThat(result.referencedTables()).containsExactly("users");
        assertThat(result.hasWhereClause()).isTrue();
    }

    @Test
    void parsesShellFindWithProjectionAndChainedModifiers() {
        var command = parser.parseCommand(
                "db.orders.find({ status: 'open' }, { _id: 0 }).limit(10).sort({ createdAt: -1 }).skip(5)");
        assertThat(command.operation()).isEqualTo(MongoOperation.FIND);
        assertThat(command.collection()).isEqualTo("orders");
        assertThat(command.projection()).containsEntry("_id", 0);
        assertThat(command.limit()).isEqualTo(10);
        assertThat(command.skip()).isEqualTo(5);
        assertThat(command.sort()).containsEntry("createdAt", -1);
    }

    @Test
    void parsesGetCollectionForm() {
        var command = parser.parseCommand("db.getCollection(\"audit log\").find({})");
        assertThat(command.collection()).isEqualTo("audit log");
        assertThat(command.operation()).isEqualTo(MongoOperation.FIND);
    }

    @Test
    void parsesAggregatePipeline() {
        var command = parser.parseCommand(
                "db.sales.aggregate([{ $match: { region: 'EU' } }, { $group: { _id: '$sku', n: { $sum: 1 } } }])");
        assertThat(command.operation()).isEqualTo(MongoOperation.AGGREGATE);
        assertThat(command.pipeline()).hasSize(2);
    }

    @Test
    void parsesInsertOneAsInsert() {
        var command = parser.parseCommand("db.users.insertOne({ name: 'Ada', age: 36 })");
        assertThat(command.operation()).isEqualTo(MongoOperation.INSERT_ONE);
        assertThat(command.operation().queryType()).isEqualTo(QueryType.INSERT);
        assertThat(command.documents()).hasSize(1);
    }

    @Test
    void parsesInsertManyWithShellConstructors() {
        var command = parser.parseCommand(
                "db.users.insertMany([{ _id: ObjectId(\"507f1f77bcf86cd799439011\"), name: 'Ada',"
                        + " joined: ISODate(\"2020-01-02T03:04:05Z\") },"
                        + " { _id: ObjectId(\"507f191e810c19729de860ea\"), name: 'Grace' }])");
        assertThat(command.operation()).isEqualTo(MongoOperation.INSERT_MANY);
        assertThat(command.collection()).isEqualTo("users");
        assertThat(command.documents()).hasSize(2);
        assertThat(command.documents().get(0).get("_id"))
                .isInstanceOf(org.bson.types.ObjectId.class);
        assertThat(command.documents().get(0).get("joined")).isInstanceOf(java.util.Date.class);
    }

    @Test
    void parsesUpdateManyAsUpdate() {
        var result = parser.parse("db.users.updateMany({ active: true }, { $set: { tier: 'gold' } })");
        assertThat(result.type()).isEqualTo(QueryType.UPDATE);
    }

    @Test
    void parsesDeleteOneAsDelete() {
        assertThat(parser.parse("db.users.deleteOne({ _id: 1 })").type()).isEqualTo(QueryType.DELETE);
    }

    @Test
    void parsesCreateIndexAsDdl() {
        var command = parser.parseCommand("db.users.createIndex({ email: 1 }, { name: 'email_idx' })");
        assertThat(command.operation().queryType()).isEqualTo(QueryType.DDL);
        assertThat(command.indexKeys()).containsEntry("email", 1);
        assertThat(command.options()).containsEntry("name", "email_idx");
    }

    @Test
    void parsesDbLevelCreateCollection() {
        var command = parser.parseCommand("db.createCollection('events')");
        assertThat(command.operation()).isEqualTo(MongoOperation.CREATE_COLLECTION);
        assertThat(command.collection()).isEqualTo("events");
    }

    @Test
    void parsesDropCollection() {
        assertThat(parser.parseCommand("db.temp.drop()").operation())
                .isEqualTo(MongoOperation.DROP_COLLECTION);
    }

    @Test
    void stripsTrailingSemicolon() {
        assertThat(parser.parse("db.users.find({});").type()).isEqualTo(QueryType.SELECT);
    }

    // ---- JSON command form ----

    @Test
    void parsesJsonFindCommand() {
        var command = parser.parseCommand(
                "{ \"find\": \"users\", \"filter\": { \"age\": { \"$gt\": 21 } }, \"limit\": 5 }");
        assertThat(command.operation()).isEqualTo(MongoOperation.FIND);
        assertThat(command.collection()).isEqualTo("users");
        assertThat(command.limit()).isEqualTo(5);
    }

    @Test
    void parsesJsonUpdateCommandNarrowsToSingleWhenNotMulti() {
        var command = parser.parseCommand(
                "{ \"update\": \"users\", \"updates\": [ { \"q\": { \"id\": 1 }, \"u\": { \"$set\": { \"x\": 2 } } } ] }");
        assertThat(command.operation()).isEqualTo(MongoOperation.UPDATE_ONE);
    }

    @Test
    void parsesJsonDeleteCommandMultiWhenLimitZero() {
        var command = parser.parseCommand(
                "{ \"delete\": \"users\", \"deletes\": [ { \"q\": { \"active\": false }, \"limit\": 0 } ] }");
        assertThat(command.operation()).isEqualTo(MongoOperation.DELETE_MANY);
    }

    @Test
    void parsesJsonInsertCommand() {
        var command = parser.parseCommand(
                "{ \"insert\": \"users\", \"documents\": [ { \"name\": \"a\" }, { \"name\": \"b\" } ] }");
        assertThat(command.operation()).isEqualTo(MongoOperation.INSERT_MANY);
        assertThat(command.documents()).hasSize(2);
    }

    // ---- rejections ----

    @Test
    void rejectsBlank() {
        assertThatThrownBy(() -> parser.parse("  ")).isInstanceOf(InvalidSqlException.class);
    }

    @Test
    void rejectsUnrecognizedForm() {
        assertThatThrownBy(() -> parser.parse("SELECT 1")).isInstanceOf(InvalidSqlException.class);
    }

    @Test
    void rejectsUnsupportedOperation() {
        assertThatThrownBy(() -> parser.parse("db.users.mapReduce({})"))
                .isInstanceOf(InvalidSqlException.class);
    }

    @Test
    void rejectsAForbiddenOperatorInAFindProjection() {
        var keyEcho = new MongoQueryParser(TestMessages.keyEcho());
        assertThatThrownBy(() -> keyEcho.parse("db.users.find({}, { x: { $function: {"
                + " body: 'function() { return 1; }', args: [], lang: 'js' } } })"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessage("error.mongo.forbidden_operator [$function]");
        assertThatThrownBy(() -> keyEcho.parse("{ \"find\": \"users\", \"projection\":"
                + " { \"x\": { \"$function\": { \"body\": \"function() {}\", \"args\": [],"
                + " \"lang\": \"js\" } } } }"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessage("error.mongo.forbidden_operator [$function]");
    }

    @Test
    void rejectsAForbiddenOperatorInASortOrInOptions() {
        var keyEcho = new MongoQueryParser(TestMessages.keyEcho());
        assertThatThrownBy(() -> keyEcho.parse(
                "db.users.find({}).sort({ x: { $function: { body: 'f', args: [], lang: 'js' } } })"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessage("error.mongo.forbidden_operator [$function]");
        assertThatThrownBy(() -> keyEcho.parse(
                "db.createCollection('v', { viewOn: 'users', pipeline: [{ $out: 'copy' }] })"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessage("error.mongo.forbidden_operator [$out]");
    }

    @Test
    void rejectsForbiddenWhereOperator() {
        assertThatThrownBy(() -> parser.parse("db.users.find({ $where: 'this.x > 1' })"))
                .isInstanceOf(InvalidSqlException.class);
    }

    @Test
    void rejectsAggregateOutStage() {
        assertThatThrownBy(() -> parser.parse("db.users.aggregate([{ $out: 'leak' }])"))
                .isInstanceOf(InvalidSqlException.class);
    }

    @Test
    void rejectsInvalidJson() {
        assertThatThrownBy(() -> parser.parse("db.users.find({ not json )"))
                .isInstanceOf(InvalidSqlException.class);
    }

    @Test
    void rejectsMissingUpdateArgument() {
        assertThatThrownBy(() -> parser.parse("db.users.updateOne({ id: 1 })"))
                .isInstanceOf(InvalidSqlException.class);
    }

    @Test
    void rejectsUnsupportedModifier() {
        assertThatThrownBy(() -> parser.parse("db.users.find({}).hint({ x: 1 })"))
                .isInstanceOf(InvalidSqlException.class);
    }

    @Test
    void rejectsCreateCollectionWithChainedMethod() {
        assertThatThrownBy(() -> parser.parse("db.createCollection('x').find({})"))
                .isInstanceOf(InvalidSqlException.class);
    }

    @Test
    void rejectsMissingOperationAfterCollection() {
        assertThatThrownBy(() -> parser.parse("db.users"))
                .isInstanceOf(InvalidSqlException.class);
    }

    @Test
    void rejectsJsonCommandWithoutKnownOperationKey() {
        assertThatThrownBy(() -> parser.parse("{ \"explain\": \"users\" }"))
                .isInstanceOf(InvalidSqlException.class);
    }

    @Test
    void rejectsModifierOnNonReadOperation() {
        assertThatThrownBy(() -> parser.parse("db.users.deleteOne({ id: 1 }).limit(5)"))
                .isInstanceOf(InvalidSqlException.class);
    }

    @Test
    void parsesJsonAggregateAndCountAndDistinctAndCreate() {
        assertThat(parser.parseCommand("{ \"aggregate\": \"u\", \"pipeline\": [{ \"$count\": \"n\" }] }")
                .operation()).isEqualTo(MongoOperation.AGGREGATE);
        assertThat(parser.parseCommand("{ \"count\": \"u\", \"query\": { \"a\": 1 } }").operation())
                .isEqualTo(MongoOperation.COUNT_DOCUMENTS);
        assertThat(parser.parseCommand("{ \"distinct\": \"u\", \"key\": \"team\" }").operation())
                .isEqualTo(MongoOperation.DISTINCT);
        assertThat(parser.parseCommand("{ \"create\": \"events\" }").operation())
                .isEqualTo(MongoOperation.CREATE_COLLECTION);
        assertThat(parser.parseCommand("{ \"drop\": \"events\" }").operation())
                .isEqualTo(MongoOperation.DROP_COLLECTION);
        assertThat(parser.parseCommand(
                "{ \"createIndexes\": \"u\", \"indexes\": [{ \"key\": { \"a\": 1 }, \"name\": \"a_idx\" }] }")
                .operation()).isEqualTo(MongoOperation.CREATE_INDEX);
    }

    @Test
    void parsesShellReplaceOneAndFindOneAndUpdateAndDropIndex() {
        assertThat(parser.parseCommand("db.u.replaceOne({ a: 1 }, { a: 2 })").operation())
                .isEqualTo(MongoOperation.REPLACE_ONE);
        assertThat(parser.parseCommand("db.u.findOneAndUpdate({ a: 1 }, { $set: { b: 2 } })")
                .operation()).isEqualTo(MongoOperation.FIND_ONE_AND_UPDATE);
        assertThat(parser.parseCommand("db.u.dropIndex('a_idx')").operation())
                .isEqualTo(MongoOperation.DROP_INDEX);
    }

    // ---- batches (#1264) ----

    /** Echoes {@code key [args]} so a rejection can be pinned to its key and its arguments. */
    private final MongoQueryParser strict = new MongoQueryParser(TestMessages.keyEcho());

    private static final String ISSUE_SCRIPT = """
            db.test_collection.updateOne({ Id: "25332" }, { $set: { total: NumberLong("4957626553"), updatedAt: new Date() } });
            db.test_collection.updateOne({ Id: "20261115" }, { $set: { total: NumberLong("1597905496"), updatedAt: new Date() } });
            """;

    private void assertRejected(String query, String expectedMessage) {
        assertThatThrownBy(() -> strict.parse(query))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessage(expectedMessage);
    }

    @Test
    void parsesTheIssueScriptAsAnOrderedBatchOfTwoUpdates() {
        var batch = parser.parseBatch(ISSUE_SCRIPT);
        assertThat(batch.isSingle()).isFalse();
        assertThat(batch.transactional()).isFalse();
        assertThat(batch.operations()).extracting(MongoCommand::operation)
                .containsExactly(MongoOperation.UPDATE_ONE, MongoOperation.UPDATE_ONE);
        assertThat(batch.operations()).extracting(c -> c.filter().get("Id"))
                .containsExactly("25332", "20261115");
        var set = (org.bson.Document) batch.operations().get(0).update().get("$set");
        assertThat(set.get("total")).isEqualTo(4_957_626_553L);
        assertThat(set.get("updatedAt")).isInstanceOf(java.util.Date.class);
    }

    @Test
    void theIssueScriptClassifiesAsOneNonTransactionalUpdate() {
        var result = parser.parse(ISSUE_SCRIPT);
        assertThat(result.type()).isEqualTo(QueryType.UPDATE);
        assertThat(result.transactional()).isFalse();
        assertThat(result.statements()).containsExactly(ISSUE_SCRIPT);
        assertThat(result.referencedTables()).containsExactly("test_collection");
        assertThat(result.hasWhereClause()).isTrue();
        assertThat(result.hasLimitClause()).isFalse();
    }

    @Test
    void aBatchReportsEveryCollectionAndTheStrongestWriteKind() {
        var result = parser.parse(
                "db.Orders.insertOne({ a: 1 }); db.users.updateMany({ a: 1 }, { $set: { b: 2 } });"
                        + " db.audit.deleteOne({ a: 1 })");
        assertThat(result.type()).isEqualTo(QueryType.DELETE);
        assertThat(result.statementTypes()).containsExactlyInAnyOrder(
                QueryType.INSERT, QueryType.UPDATE, QueryType.DELETE);
        assertThat(result.referencedTables()).containsExactlyInAnyOrder("orders", "users", "audit");
    }

    @Test
    void aSingleOperationReportsItsOwnTypeOnly() {
        assertThat(parser.parse("db.users.deleteOne({ _id: 1 })").statementTypes())
                .containsExactly(QueryType.DELETE);
    }

    @Test
    void anUpsertReportsTheInsertItCanMakeInEverySpelling() {
        var both = new QueryType[] {QueryType.UPDATE, QueryType.INSERT};
        for (var query : List.of(
                "db.users.updateOne({ _id: 1 }, { $set: { admin: true } }, { upsert: true })",
                "db.users.updateMany({ a: 1 }, { $set: { admin: true } }, { upsert: true })",
                "db.users.replaceOne({ _id: 1 }, { admin: true }, { upsert: true })",
                "db.users.findOneAndUpdate({ _id: 1 }, { $set: { admin: true } }, { upsert: true })",
                "db.users.bulkWrite([{ updateOne: { filter: { _id: 1 },"
                        + " update: { $set: { admin: true } }, upsert: true } }])",
                "{ \"update\": \"users\", \"updates\": [{ \"q\": { \"_id\": 1 },"
                        + " \"u\": { \"$set\": { \"admin\": true } }, \"upsert\": true }] }",
                "{ \"findAndModify\": \"users\", \"query\": { \"_id\": 1 },"
                        + " \"update\": { \"$set\": { \"admin\": true } }, \"upsert\": true }")) {
            var result = parser.parse(query);
            assertThat(result.type()).as(query).isEqualTo(QueryType.UPDATE);
            assertThat(result.statementTypes()).as(query).containsExactlyInAnyOrder(both);
        }
    }

    @Test
    void anUpdateWithoutUpsertStaysAnUpdate() {
        assertThat(parser.parse("db.users.updateOne({ _id: 1 }, { $set: { a: 1 } })")
                .statementTypes()).containsExactly(QueryType.UPDATE);
        assertThat(parser.parse(
                "db.users.updateOne({ _id: 1 }, { $set: { a: 1 } }, { upsert: false })")
                .statementTypes()).containsExactly(QueryType.UPDATE);
    }

    @Test
    void anUpsertInsideABatchAddsTheInsert() {
        assertThat(parser.parse("db.audit.deleteOne({ a: 1 });"
                + " db.users.updateOne({ _id: 1 }, { $set: { a: 1 } }, { upsert: true })")
                .statementTypes()).containsExactlyInAnyOrder(
                        QueryType.DELETE, QueryType.UPDATE, QueryType.INSERT);
    }

    @Test
    void aBatchWithAnUnfilteredWriteHasNoWhereClause() {
        assertThat(parser.parse(
                "db.a.updateMany({ x: 1 }, { $set: { y: 2 } }); db.a.deleteMany({})")
                .hasWhereClause()).isFalse();
        assertThat(parser.parse("db.a.insertOne({ x: 1 }); db.a.insertOne({ x: 2 })")
                .hasWhereClause()).isFalse();
    }

    @Test
    void aBatchMayMixShellAndJsonCommandStatements() {
        var batch = parser.parseBatch("db.a.insertOne({ x: 1 });"
                + " { \"delete\": \"a\", \"deletes\": [ { \"q\": { \"x\": 1 }, \"limit\": 1 } ] }");
        assertThat(batch.operations()).extracting(MongoCommand::operation)
                .containsExactly(MongoOperation.INSERT_ONE, MongoOperation.DELETE_ONE);
    }

    @Test
    void rejectsReadsDdlAndFindOneAndUpdateInsideABatch() {
        assertRejected("db.a.find({}); db.a.deleteOne({ x: 1 })",
                "error.mongo.batch_unsupported_operation [find]");
        assertRejected("db.a.find({}); db.b.find({})",
                "error.mongo.batch_unsupported_operation [find]");
        assertRejected("db.a.insertOne({ x: 1 }); db.a.createIndex({ x: 1 })",
                "error.mongo.batch_unsupported_operation [createIndex]");
        assertRejected("db.a.insertOne({ x: 1 }); db.createCollection('b')",
                "error.mongo.batch_unsupported_operation [createCollection]");
        assertRejected(
                "db.a.insertOne({ x: 1 }); db.a.findOneAndUpdate({ x: 1 }, { $set: { y: 2 } })",
                "error.mongo.batch_unsupported_operation [findOneAndUpdate]");
    }

    @Test
    void rejectsStatementsSeparatedOnlyByANewline() {
        assertRejected("db.a.deleteOne({ x: 1 })\ndb.a.deleteOne({ x: 2 })",
                "error.mongo.unrecognized_form");
    }

    @Test
    void oneBadStatementRejectsTheWholeBatch() {
        assertRejected("db.a.deleteOne({ x: 1 }); db.a.find({ $where: 'true' })",
                "error.mongo.forbidden_operator [$where]");
        assertRejected("db.a.deleteOne({ x: 1 }); SELECT 1", "error.mongo.unrecognized_form");
    }

    // ---- bulkWrite ----

    @Test
    void parsesBulkWriteWithEveryOperationKind() {
        var batch = parser.parseBatch("""
                db.c.bulkWrite([
                  { insertOne: { document: { _id: 1, a: 1 } } },
                  { updateOne: { filter: { _id: 1 }, update: { $set: { a: 2 } } } },
                  { updateMany: { filter: { a: 2 }, update: { $inc: { n: 1 } } } },
                  { replaceOne: { filter: { _id: 1 }, replacement: { a: 3 } } },
                  { deleteOne: { filter: { _id: 1 } } },
                  { deleteMany: { filter: { a: 3 } } }
                ])""");
        assertThat(batch.steps()).hasSize(1);
        assertThat(batch.steps().get(0).ordered()).isTrue();
        assertThat(batch.operations()).extracting(MongoCommand::operation).containsExactly(
                MongoOperation.INSERT_ONE, MongoOperation.UPDATE_ONE, MongoOperation.UPDATE_MANY,
                MongoOperation.REPLACE_ONE, MongoOperation.DELETE_ONE, MongoOperation.DELETE_MANY);
        assertThat(batch.operations()).allSatisfy(c -> assertThat(c.collection()).isEqualTo("c"));
        assertThat(batch.operations().get(0).documents()).hasSize(1);
        assertThat(batch.operations().get(3).update()).containsEntry("a", 3);
        assertThat(parser.parse("db.c.bulkWrite([{ insertOne: { document: { a: 1 } } },"
                + " { deleteMany: { filter: { a: 1 } } }])").type()).isEqualTo(QueryType.DELETE);
    }

    @Test
    void bulkWriteOperationNamesAreCaseInsensitiveLikeTheShell() {
        var batch = parser.parseBatch("db.c.BULKWRITE([{ UpdateOne: { filter: { a: 1 },"
                + " update: { $set: { b: 2 } } } }, { deleteone: { filter: { a: 1 } } }])");
        assertThat(batch.operations()).extracting(MongoCommand::operation)
                .containsExactly(MongoOperation.UPDATE_ONE, MongoOperation.DELETE_ONE);
    }

    @Test
    void aOneOperationBulkWriteIsThePlainSingleCommand() {
        var batch = parser.parseBatch(
                "db.getCollection('c').bulkWrite([{ deleteOne: { filter: { a: 1 } } }])");
        assertThat(batch.isSingle()).isTrue();
        assertThat(batch.single().operation()).isEqualTo(MongoOperation.DELETE_ONE);
        assertThat(batch.single().collection()).isEqualTo("c");
    }

    @Test
    void bulkWriteOrderedFalseMakesAnUnorderedStep() {
        var unordered = parser.parseBatch("db.c.bulkWrite([{ insertOne: { document: { a: 1 } } },"
                + " { insertOne: { document: { a: 2 } } }], { ordered: false })");
        assertThat(unordered.steps().get(0).ordered()).isFalse();
        var ordered = parser.parseBatch("db.c.bulkWrite([{ insertOne: { document: { a: 1 } } },"
                + " { insertOne: { document: { a: 2 } } }], { ordered: true })");
        assertThat(ordered.steps().get(0).ordered()).isTrue();
    }

    @Test
    void rejectsMalformedBulkWrites() {
        assertRejected("db.c.bulkWrite()", "error.mongo.argument_required [operations]");
        assertRejected("db.c.bulkWrite([])", "error.mongo.argument_required [operations]");
        assertRejected("db.c.bulkWrite({ deleteOne: { filter: {} } })",
                "error.mongo.expected_array");
        assertRejected("db.c.bulkWrite([1, 2])", "error.mongo.expected_object");
        assertRejected("db.c.bulkWrite([{}])", "error.mongo.argument_required [operation]");
        assertRejected("db.c.bulkWrite([{ deleteOne: { filter: { a: 1 } },"
                        + " insertOne: { document: { a: 1 } } }])",
                "error.mongo.argument_required [operation]");
        assertRejected("db.c.bulkWrite([{ deleteOne: 5 }])", "error.mongo.expected_object");
        assertRejected("db.c.bulkWrite([{ deleteOne: { filter: { a: 1 } } }]).limit(1)",
                "error.mongo.unsupported_modifier [limit]");
    }

    @Test
    void rejectsOperationsBulkWriteDoesNotHave() {
        assertRejected("db.c.bulkWrite([{ insertMany: { documents: [{ a: 1 }] } }])",
                "error.mongo.unsupported_operation [insertMany]");
        assertRejected("db.c.bulkWrite([{ find: { filter: {} } }])",
                "error.mongo.unsupported_operation [find]");
        assertRejected("db.c.bulkWrite([{ findOneAndUpdate: { filter: {}, update: {} } }])",
                "error.mongo.unsupported_operation [findOneAndUpdate]");
        assertRejected("db.c.bulkWrite([{ drop: {} }])", "error.mongo.unsupported_operation [drop]");
    }

    @Test
    void aBulkWriteFilterIsRequiredAndNeverDefaultsToMatchAll() {
        assertRejected("db.c.bulkWrite([{ deleteMany: {} }])",
                "error.mongo.argument_required [filter]");
        assertRejected("db.c.bulkWrite([{ updateMany: { update: { $set: { a: 1 } } } }])",
                "error.mongo.argument_required [filter]");
        assertRejected("db.c.bulkWrite([{ replaceOne: { filter: { a: 1 } } }])",
                "error.mongo.argument_required [replacement]");
        assertRejected("db.c.bulkWrite([{ insertOne: {} }])",
                "error.mongo.argument_required [document]");
        // An explicit empty filter is the user's own choice and is reported as unfiltered.
        assertThat(parser.parse("db.c.bulkWrite([{ deleteMany: { filter: {} } },"
                + " { deleteMany: { filter: {} } }])").hasWhereClause()).isFalse();
    }

    @Test
    void forbiddenOperatorsAreRejectedInsideABulkOperation() {
        assertRejected("db.c.bulkWrite([{ deleteOne: { filter: { a: 1 } } },"
                        + " { deleteMany: { filter: { $where: 'true' } } }])",
                "error.mongo.forbidden_operator [$where]");
    }

    // ---- JSON update / delete arrays ----

    @Test
    void everyElementOfAJsonUpdatesArrayBecomesAnOperation() {
        var batch = parser.parseBatch("""
                { "update": "users", "updates": [
                    { "q": { "id": 1 }, "u": { "$set": { "x": 1 } } },
                    { "q": { "team": "eng" }, "u": { "$set": { "x": 2 } }, "multi": true }
                ] }""");
        assertThat(batch.operations()).extracting(MongoCommand::operation)
                .containsExactly(MongoOperation.UPDATE_ONE, MongoOperation.UPDATE_MANY);
        assertThat(batch.operations().get(1).filter()).containsEntry("team", "eng");
        assertThat(batch.steps().get(0).ordered()).isTrue();
    }

    @Test
    void everyElementOfAJsonDeletesArrayBecomesAnOperation() {
        var batch = parser.parseBatch("""
                { "delete": "users", "ordered": false, "deletes": [
                    { "q": { "id": 1 }, "limit": 1 },
                    { "q": { "active": false }, "limit": 0 }
                ] }""");
        assertThat(batch.operations()).extracting(MongoCommand::operation)
                .containsExactly(MongoOperation.DELETE_ONE, MongoOperation.DELETE_MANY);
        assertThat(batch.steps().get(0).ordered()).isFalse();
    }

    // ---- transactions ----

    @Test
    void aBeginCommitEnvelopeIsATransactionOfItsInnerStatements() {
        var query = "BEGIN;\n db.a.updateOne({ x: 1 }, { $set: { y: 2 } });\n"
                + " db.b.insertOne({ z: 3 });\nCOMMIT;";
        var batch = parser.parseBatch(query);
        assertThat(batch.transactional()).isTrue();
        assertThat(batch.operations()).extracting(MongoCommand::operation)
                .containsExactly(MongoOperation.UPDATE_ONE, MongoOperation.INSERT_ONE);

        var result = parser.parse(query);
        assertThat(result.transactional()).isTrue();
        assertThat(result.type()).isEqualTo(QueryType.UPDATE);
        assertThat(result.statements()).containsExactly(
                "db.a.updateOne({ x: 1 }, { $set: { y: 2 } })", "db.b.insertOne({ z: 3 })");
        assertThat(result.referencedTables()).containsExactlyInAnyOrder("a", "b");
    }

    @Test
    void everyEnvelopeSpellingIsRecognised() {
        var body = " db.a.deleteOne({ x: 1 }); ";
        for (var open : List.of("BEGIN", "begin transaction", "Begin  Work", "START TRANSACTION",
                "session.startTransaction()", "session . startTransaction ( )")) {
            for (var close : List.of("COMMIT", "commit transaction", "Commit Work", "END",
                    "session.commitTransaction()")) {
                assertThat(parser.parseBatch(open + ";" + body + close).transactional())
                        .as("%s … %s", open, close).isTrue();
            }
        }
    }

    @Test
    void aTransactionOfOneOperationIsStillATransaction() {
        var batch = parser.parseBatch("BEGIN; db.a.deleteOne({ x: 1 }); COMMIT");
        assertThat(batch.transactional()).isTrue();
        assertThat(batch.isSingle()).isFalse();
    }

    @Test
    void aBulkWriteInsideAnEnvelopeJoinsTheTransaction() {
        var batch = parser.parseBatch("session.startTransaction();"
                + " db.a.bulkWrite([{ insertOne: { document: { x: 1 } } },"
                + " { deleteOne: { filter: { x: 2 } } }], { ordered: false });"
                + " session.commitTransaction();");
        assertThat(batch.transactional()).isTrue();
        assertThat(batch.operations()).hasSize(2);
    }

    @Test
    void rejectsMalformedEnvelopes() {
        assertRejected("BEGIN; db.a.deleteOne({ x: 1 })", "error.transaction_unmatched_begin");
        assertRejected("db.a.deleteOne({ x: 1 }); COMMIT", "error.transaction_unmatched_commit");
        assertRejected("BEGIN; COMMIT", "error.transaction_empty_body");
        assertRejected("BEGIN", "error.transaction_unmatched_begin");
        assertRejected("session.commitTransaction()", "error.transaction_unmatched_commit");
        assertRejected("BEGIN; BEGIN; db.a.deleteOne({ x: 1 }); COMMIT",
                "error.transaction_nested_not_allowed");
        assertRejected("BEGIN; db.a.deleteOne({ x: 1 }); COMMIT; db.a.deleteOne({ x: 2 }); COMMIT",
                "error.transaction_nested_not_allowed");
        assertRejected("BEGIN; db.a.deleteOne({ x: 1 }); ROLLBACK; COMMIT",
                "error.transaction_rollback_not_allowed");
        assertRejected("db.a.deleteOne({ x: 1 }); session.abortTransaction()",
                "error.transaction_rollback_not_allowed");
        assertRejected("db.a.deleteOne({ x: 1 }); BEGIN; db.a.deleteOne({ x: 2 })",
                "error.transaction_unmatched_begin");
    }

    @Test
    void rejectsReadsAndDdlInsideATransaction() {
        assertRejected("BEGIN; db.a.find({}); COMMIT",
                "error.mongo.batch_unsupported_operation [find]");
        assertRejected("BEGIN; db.a.drop(); COMMIT",
                "error.mongo.batch_unsupported_operation [drop]");
    }

    // ---- comments ----

    @Test
    void commentsAreIgnoredAnywhereOutsideStrings() {
        var batch = parser.parseBatch("""
                // nightly totals fix-up — don't run twice
                db.a.updateOne({ id: 1 }, { $set: { note: "keep // this" } }); /* first */
                /* second,
                   spanning lines */
                db.a.updateOne({ id: 2 }, { /* inline */ $set: { total: NumberLong("5") } });
                // done
                """);
        assertThat(batch.operations()).hasSize(2);
        var first = (org.bson.Document) batch.operations().get(0).update().get("$set");
        assertThat(first.get("note")).isEqualTo("keep // this");
        var second = (org.bson.Document) batch.operations().get(1).update().get("$set");
        assertThat(second.get("total")).isEqualTo(5L);
    }

    @Test
    void aSubmissionOfOnlyCommentsIsBlank() {
        assertRejected("// nothing here\n/* at all */", "error.mongo.blank");
        assertRejected("db.a.find({}) /* open", "error.mongo.unbalanced");
    }

    // ---- write options ----

    @Test
    void upsertIsHonouredInEverySyntax() {
        assertThat(parser.parseCommand(
                "db.a.updateOne({ x: 1 }, { $set: { y: 2 } }, { upsert: true })").isUpsert())
                .isTrue();
        assertThat(parser.parseCommand(
                "db.a.updateMany({ x: 1 }, { $set: { y: 2 } }, { upsert: true })").isUpsert())
                .isTrue();
        assertThat(parser.parseCommand("db.a.replaceOne({ x: 1 }, { y: 2 }, { upsert: true })")
                .isUpsert()).isTrue();
        assertThat(parser.parseCommand(
                "db.a.findOneAndUpdate({ x: 1 }, { $set: { y: 2 } }, { upsert: true })")
                .isUpsert()).isTrue();
        assertThat(parser.parseCommand("db.a.bulkWrite([{ updateOne: { filter: { x: 1 },"
                + " update: { $set: { y: 2 } }, upsert: true } }])").isUpsert()).isTrue();
        assertThat(parser.parseCommand("db.a.bulkWrite([{ replaceOne: { filter: { x: 1 },"
                + " replacement: { y: 2 }, upsert: true } }])").isUpsert()).isTrue();
        assertThat(parser.parseCommand("{ \"update\": \"a\", \"updates\": [ { \"q\": { \"x\": 1 },"
                + " \"u\": { \"$set\": { \"y\": 2 } }, \"upsert\": true } ] }").isUpsert())
                .isTrue();
        assertThat(parser.parseCommand("{ \"findAndModify\": \"a\", \"query\": { \"x\": 1 },"
                + " \"update\": { \"$set\": { \"y\": 2 } }, \"upsert\": true }").isUpsert())
                .isTrue();
    }

    @Test
    void upsertDefaultsToFalseAndAnExplicitFalseIsAccepted() {
        assertThat(parser.parseCommand("db.a.updateOne({ x: 1 }, { $set: { y: 2 } })").isUpsert())
                .isFalse();
        assertThat(parser.parseCommand(
                "db.a.updateOne({ x: 1 }, { $set: { y: 2 } }, { upsert: false })").isUpsert())
                .isFalse();
        assertThat(parser.parseCommand("db.a.updateOne({ x: 1 }, { $set: { y: 2 } }, {})")
                .isUpsert()).isFalse();
    }

    @Test
    void insertManyOrderedFalseIsHonouredInBothForms() {
        assertThat(parser.parseCommand("db.a.insertMany([{ x: 1 }], { ordered: false })")
                .isOrdered()).isFalse();
        assertThat(parser.parseCommand("db.a.insertMany([{ x: 1 }], { ordered: true })")
                .isOrdered()).isTrue();
        assertThat(parser.parseCommand("db.a.insertMany([{ x: 1 }])").isOrdered()).isTrue();
        assertThat(parser.parseCommand(
                "{ \"insert\": \"a\", \"documents\": [ { \"x\": 1 } ], \"ordered\": false }")
                .isOrdered()).isFalse();
    }

    @Test
    void rejectsShellWriteOptionsTheEngineDoesNotHonour() {
        assertRejected("db.a.updateOne({ x: 1 }, { $set: { y: 2 } }, { collation: { locale: 'en' } })",
                "error.mongo.unsupported_option [collation, updateOne]");
        assertRejected("db.a.updateMany({ x: 1 }, { $set: { 'y.$[e]': 2 } },"
                        + " { arrayFilters: [{ 'e.z': 1 }] })",
                "error.mongo.unsupported_option [arrayFilters, updateMany]");
        assertRejected("db.a.replaceOne({ x: 1 }, { y: 2 }, { hint: { x: 1 } })",
                "error.mongo.unsupported_option [hint, replaceOne]");
        assertRejected("db.a.findOneAndUpdate({ x: 1 }, { $set: { y: 2 } }, { sort: { x: 1 } })",
                "error.mongo.unsupported_option [sort, findOneAndUpdate]");
        assertRejected("db.a.insertOne({ x: 1 }, { writeConcern: { w: 1 } })",
                "error.mongo.unsupported_option [writeConcern, insertOne]");
        assertRejected("db.a.insertMany([{ x: 1 }], { bypassDocumentValidation: true })",
                "error.mongo.unsupported_option [bypassDocumentValidation, insertMany]");
        assertRejected("db.a.deleteOne({ x: 1 }, { collation: { locale: 'en' } })",
                "error.mongo.unsupported_option [collation, deleteOne]");
        assertRejected("db.a.deleteMany({ x: 1 }, { hint: 'x_1' })",
                "error.mongo.unsupported_option [hint, deleteMany]");
        // upsert means nothing on an insert or a delete, so it is not silently accepted there.
        assertRejected("db.a.insertMany([{ x: 1 }], { upsert: true })",
                "error.mongo.unsupported_option [upsert, insertMany]");
    }

    @Test
    void rejectsBulkWriteOptionsTheEngineDoesNotHonour() {
        assertRejected("db.a.bulkWrite([{ deleteOne: { filter: { x: 1 } } }], { writeConcern: {} })",
                "error.mongo.unsupported_option [writeConcern, bulkWrite]");
        assertRejected("db.a.bulkWrite([{ updateOne: { filter: { x: 1 }, update: { $set: { y: 2 } },"
                        + " arrayFilters: [] } }])",
                "error.mongo.unsupported_option [arrayFilters, updateOne]");
        assertRejected("db.a.bulkWrite([{ deleteOne: { filter: { x: 1 }, collation: {} } }])",
                "error.mongo.unsupported_option [collation, deleteOne]");
        assertRejected("db.a.bulkWrite([{ insertOne: { document: { x: 1 }, upsert: true } }])",
                "error.mongo.unsupported_option [upsert, insertOne]");
    }

    @Test
    void rejectsJsonCommandWriteKeysTheEngineDoesNotHonour() {
        assertRejected("{ \"insert\": \"a\", \"documents\": [ { \"x\": 1 } ],"
                        + " \"bypassDocumentValidation\": true }",
                "error.mongo.unsupported_option [bypassDocumentValidation, insert]");
        assertRejected("{ \"update\": \"a\", \"updates\": [ { \"q\": {}, \"u\": { \"$set\":"
                        + " { \"y\": 2 } } } ], \"writeConcern\": { \"w\": 1 } }",
                "error.mongo.unsupported_option [writeConcern, update]");
        assertRejected("{ \"update\": \"a\", \"updates\": [ { \"q\": {}, \"u\": { \"$set\":"
                        + " { \"y\": 2 } }, \"collation\": {} } ] }",
                "error.mongo.unsupported_option [collation, update]");
        assertRejected("{ \"delete\": \"a\", \"deletes\": [ { \"q\": {}, \"limit\": 1,"
                        + " \"hint\": \"x\" } ] }",
                "error.mongo.unsupported_option [hint, delete]");
        assertRejected("{ \"findAndModify\": \"a\", \"query\": {}, \"remove\": true,"
                        + " \"update\": { \"$set\": { \"y\": 2 } } }",
                "error.mongo.unsupported_option [remove, findAndModify]");
    }

    @Test
    void anOptionValueMustBeABoolean() {
        assertRejected("db.a.updateOne({ x: 1 }, { $set: { y: 2 } }, { upsert: 1 })",
                "error.mongo.argument_required [upsert]");
        assertRejected("db.a.insertMany([{ x: 1 }], { ordered: 'no' })",
                "error.mongo.argument_required [ordered]");
        assertRejected("db.a.bulkWrite([{ updateOne: { filter: {}, update: { $set: { y: 2 } },"
                        + " upsert: 'yes' } }])",
                "error.mongo.argument_required [upsert]");
        assertRejected("{ \"insert\": \"a\", \"documents\": [ { \"x\": 1 } ], \"ordered\": 0 }",
                "error.mongo.argument_required [ordered]");
        assertRejected("db.a.updateOne({ x: 1 }, { $set: { y: 2 } }, true)",
                "error.mongo.expected_object");
    }

    @Test
    void readOperationsStillIgnoreExtraArguments() {
        assertThat(parser.parseCommand("db.a.aggregate([{ $match: { x: 1 } }], { allowDiskUse: true })")
                .operation()).isEqualTo(MongoOperation.AGGREGATE);
        assertThat(parser.parseCommand("db.a.countDocuments({ x: 1 }, { limit: 5 })").operation())
                .isEqualTo(MongoOperation.COUNT_DOCUMENTS);
    }

    // ---- update document shape ----

    @Test
    void anUpdateMustBeANonEmptyDocumentOfOperators() {
        assertRejected("db.a.updateOne({ x: 1 }, { y: 2 })",
                "error.mongo.argument_required [update]");
        assertRejected("db.a.updateMany({ x: 1 }, {})", "error.mongo.argument_required [update]");
        assertRejected("db.a.updateOne({ x: 1 }, { $set: { y: 2 }, z: 3 })",
                "error.mongo.argument_required [update]");
        assertRejected("db.a.findOneAndUpdate({ x: 1 }, { y: 2 })",
                "error.mongo.argument_required [update]");
        assertRejected("{ \"update\": \"a\", \"updates\": [ { \"q\": { \"x\": 1 } } ] }",
                "error.mongo.argument_required [update]");
        assertRejected("db.a.bulkWrite([{ updateOne: { filter: { x: 1 }, update: { y: 2 } } }])",
                "error.mongo.argument_required [update]");
    }

    @Test
    void aReplacementMayNotCarryUpdateOperators() {
        assertRejected("db.a.replaceOne({ x: 1 }, { $set: { y: 2 } })",
                "error.mongo.argument_required [replacement]");
        assertRejected("db.a.bulkWrite([{ replaceOne: { filter: { x: 1 },"
                        + " replacement: { $inc: { n: 1 } } } }])",
                "error.mongo.argument_required [replacement]");
        // An empty replacement and DBRef fields are legal MongoDB and stay accepted.
        assertThat(parser.parseCommand("db.a.replaceOne({ x: 1 }, {})").operation())
                .isEqualTo(MongoOperation.REPLACE_ONE);
        assertThat(parser.parseCommand(
                "db.a.replaceOne({ x: 1 }, { $ref: 'users', $id: 7, $db: 'app' })").operation())
                .isEqualTo(MongoOperation.REPLACE_ONE);
    }

    // ---- regex literals and the lexer (#1264 review) ----

    @Test
    void aRegexContainingCommentMarkersStillParses() {
        var url = parser.parseCommand("db.pages.find({ url: /^https?:\\/\\// })");
        assertThat(((org.bson.BsonRegularExpression) url.filter().get("url")).getPattern())
                .isEqualTo("^https?:\\/\\/");
        assertThat(parser.parse("db.pages.deleteMany({ path: /^tmp\\// })").type())
                .isEqualTo(QueryType.DELETE);
        assertThat(parser.parseCommand("db.c.find({ a: /\\/*x/ })").operation())
                .isEqualTo(MongoOperation.FIND);
    }

    @Test
    void aRegexCannotHideOrInventPartsOfAFilter() {
        // Read as JavaScript, the regex ends at its second unescaped slash and "reason" is a
        // string. A scanner that took the "\//" for a comment would drop tenant and promote the
        // text inside the string to a real "archived" key.
        var command = parser.parseCommand("""
                db.users.deleteMany({ status: /^stale|\\//, tenant: "acme",
                  reason: "n/, archived: true }}" })""");
        assertThat(command.filter().keySet()).containsExactly("status", "tenant", "reason");
        assertThat(command.filter().get("tenant")).isEqualTo("acme");
        assertThat(command.filter().get("reason")).isEqualTo("n/, archived: true }}");
    }

    @Test
    void aQuoteInsideARegexDoesNotSwallowTheNextStatement() {
        // The stray "}" must be an error; it must not turn the visible second statement into
        // inert text inside a string.
        assertRejected("db.c.updateOne({ a: /\"/ }}); db.audit.insertOne({ note: \"}, { $set: { b: 2 } })",
                "error.mongo.unbalanced");
        var batch = parser.parseBatch(
                "db.c.deleteOne({ a: /\"/ }); db.audit.insertOne({ note: \"x\" })");
        assertThat(batch.operations()).extracting(MongoCommand::collection)
                .containsExactly("c", "audit");
    }

    @Test
    void textAfterAJsonCommandCannotReplaceIt() {
        // Without the single-value check the fallback reader would take the second document.
        assertThatThrownBy(() -> strict.parse("{ \"find\": \"users\" }, \"__af_value__\":"
                + " { \"delete\": \"users\", \"deletes\": [ { \"q\": {}, \"limit\": 0 } ] }"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageStartingWith("error.mongo.invalid_json");
    }

    @Test
    void aLongOrOddlySpacedMarkerIsStillAMarker() {
        var spaced = "BEGIN" + " ".repeat(80) + "TRANSACTION; db.a.deleteOne({ x: 1 }); COMMIT";
        assertThat(parser.parseBatch(spaced).transactional()).isTrue();
    }

    // ---- JSON delete / update elements say exactly what runs ----

    @Test
    void aJsonDeleteLimitMustBeZeroOrOne() {
        assertRejected("{ \"delete\": \"users\", \"deletes\": [ { \"q\": { \"s\": 1 }, \"limit\": 10 } ] }",
                "error.mongo.argument_required [limit]");
        assertRejected("{ \"delete\": \"users\", \"deletes\": [ { \"q\": { \"s\": 1 }, \"limit\": \"1\" } ] }",
                "error.mongo.argument_required [limit]");
        assertRejected("{ \"delete\": \"users\", \"deletes\": [ { \"q\": { \"s\": 1 } } ] }",
                "error.mongo.argument_required [limit]");
        assertThat(parser.parseCommand(
                "{ \"delete\": \"users\", \"deletes\": [ { \"q\": { \"s\": 1 }, \"limit\": 1 } ] }")
                .operation()).isEqualTo(MongoOperation.DELETE_ONE);
    }

    @Test
    void aJsonElementFilterIsRequiredAndNeverDefaultsToMatchAll() {
        assertRejected("{ \"delete\": \"users\", \"deletes\": [ { \"limit\": 0 } ] }",
                "error.mongo.argument_required [q]");
        assertRejected("{ \"update\": \"users\", \"updates\": [ { \"u\": { \"$set\": { \"a\": 1 } } } ] }",
                "error.mongo.argument_required [q]");
        // An explicit empty filter is the submitter's own choice, and is reported as unfiltered.
        assertThat(parser.parse("{ \"delete\": \"users\", \"deletes\": [ { \"q\": {}, \"limit\": 0 } ] }")
                .hasWhereClause()).isFalse();
    }

    @Test
    void aJsonUpdateMultiMustBeABoolean() {
        assertRejected("{ \"update\": \"users\", \"updates\": [ { \"q\": { \"a\": 1 },"
                + " \"u\": { \"$set\": { \"b\": 2 } }, \"multi\": 1 } ] }",
                "error.mongo.argument_required [multi]");
        assertThat(parser.parseCommand("{ \"update\": \"users\", \"updates\": [ { \"q\": { \"a\": 1 },"
                + " \"u\": { \"$set\": { \"b\": 2 } }, \"multi\": false } ] }").operation())
                .isEqualTo(MongoOperation.UPDATE_ONE);
    }

    @Test
    void parseCommandRefusesABatch() {
        assertThatThrownBy(() -> parser.parseCommand(ISSUE_SCRIPT))
                .isInstanceOf(IllegalStateException.class);
    }

    // ---- the re-review probes: a comment, a regex or a missing comma cannot change the filter ----

    @Test
    void aCarriageReturnEndsALineCommentSoItCannotSwallowTheNextLine() {
        var filter = parser.parseCommand(
                "db.c.deleteMany({ a: 1, // note\r tenant: \"acme\"\n })").filter();
        assertThat(filter.keySet()).containsExactly("a", "tenant");

        assertThat(parser.parseCommand(
                "db.c.updateOne({ _id: 1 }, { $set: { a: 1 } }, // opts\r { upsert: true }\n)")
                .isUpsert()).isTrue();

        var batch = parser.parseBatch(
                "db.c.deleteMany({ a: 1 }); // then\rdb.d.deleteMany({});\ndb.e.deleteOne({ x: 1 })");
        assertThat(batch.operations()).extracting(MongoCommand::collection)
                .containsExactly("c", "d", "e");
    }

    @Test
    void textWrittenBesideAnArgumentCannotReplaceOrExtendIt() {
        assertRejectedAs("db.users.deleteMany({ tenant: \"acme\" } \"__af_value__\": {})",
                "error.mongo.invalid_json");
        assertRejectedAs("db.users.updateOne({ _id: 1 }, { $set: { note: \"x\" } }"
                + " \"__af_value__\": { $set: { role: \"admin\" } })", "error.mongo.invalid_json");
        assertRejectedAs("db.users.deleteMany({ status: \"stale\" } tenant: \"acme\")",
                "error.mongo.invalid_json");
        assertRejectedAs("db.users.deleteMany({ $comment: Date({) }, tenant: \"acme\" })",
                "error.mongo.invalid_json");
        assertRejectedAs("{ \"find\": \"users\" } \"__af_value__\": { \"delete\": \"users\","
                + " \"deletes\": [ { \"q\": {}, \"limit\": 0 } ] }", "error.mongo.invalid_json");
    }

    @Test
    void anEmptyArgumentCannotPushTheOptionsOutOfPlace() {
        // Read leniently, the empty third argument would be "no options" and upsert would vanish.
        assertRejectedAs("db.users.updateOne({ a: 1 }, { $set: { b: 1 } }, , { upsert: true })",
                "error.mongo.invalid_json");
        assertRejectedAs("db.c.find(, { b: 1 })", "error.mongo.invalid_json");
    }

    @Test
    void aMissingCommaIsNotReadAsTwoValues() {
        assertRejectedAs("db.c.deleteMany({ _id: { $in: [100 -90] } })",
                "error.mongo.invalid_json");
        assertRejectedAs("db.c.deleteMany({ role: { $in: [\"admin\" [0]] } })",
                "error.mongo.invalid_json");
    }

    @Test
    void aRegexThatJavaScriptAndMongoDbWouldSplitDifferentlyIsRefused() {
        // To JavaScript the first regex runs to the last slash, leaving one $or branch. MongoDB's
        // reader stops at the second slash and finds three, one of them the match-all "{ }".
        assertRejectedAs("db.users.deleteMany({ $or: [ { tenant: \"acme\", name: /\\Q[/ }, { },"
                + " { x: /]/ } ] })", "error.mongo.invalid_regex");
        // A regex cannot run across a line and take the predicate on the next one with it —
        // with or without a backslash before the line break.
        assertRejectedAs("db.c.deleteMany({ a: /x \n , tenant: \"acme\", b: / })",
                "error.mongo.invalid_regex");
        assertRejectedAs("db.users.deleteMany({ a: /x|\\\n, tenant: \"acme\", b: /i })",
                "error.mongo.invalid_regex");
        assertThat(parser.parseCommand("db.c.find({ a: /^[^\\/]+$/ })").operation())
                .isEqualTo(MongoOperation.FIND);
    }

    private void assertRejectedAs(String query, String expectedKey) {
        assertThatThrownBy(() -> strict.parse(query)).as(query)
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageStartingWith(expectedKey);
    }

    /** The host checks these against the allow-list and the deny-list. */
    @Test
    void reportsTheCollectionsAPipelineStageReadsOnItsOwn() {
        assertThat(parser.parse("db.orders.aggregate([{ $lookup: { from: 'Users', localField: 'u', "
                + "foreignField: '_id', as: 'user' } }])").referencedTables())
                .containsExactlyInAnyOrder("orders", "users");
        assertThat(parser.parse("db.orders.aggregate([{ $unionWith: 'archive' }, "
                + "{ $graphLookup: { from: 'tree', startWith: '$p', connectFromField: 'p', "
                + "connectToField: '_id', as: 't' } }])").referencedTables())
                .containsExactlyInAnyOrder("orders", "archive", "tree");
        assertThat(parser.parse("db.orders.aggregate([{ $facet: { a: [{ $lookup: { from: 'items', "
                + "as: 'i', pipeline: [{ $unionWith: { coll: 'salaries', pipeline: [] } }] } }] } }])")
                .referencedTables())
                .containsExactlyInAnyOrder("orders", "items", "salaries");
        assertThat(parser.parse("db.orders.aggregate([{ $match: { a: 1 } }])").referencedTables())
                .containsExactly("orders");
    }

    @Test
    void reportsAnyCollectionWhenAStageDoesNotNameItsCollectionPlainly() {
        assertThat(parser.parse("db.orders.aggregate([{ $lookup: { from: { db: 'x', coll: 'users' }, "
                + "as: 'u' } }])").referencedTables())
                .containsExactlyInAnyOrder("orders", MongoQueryParser.ANY_COLLECTION);
    }
}
