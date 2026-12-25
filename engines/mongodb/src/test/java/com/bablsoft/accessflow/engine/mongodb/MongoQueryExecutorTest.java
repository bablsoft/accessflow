package com.bablsoft.accessflow.engine.mongodb;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.bablsoft.accessflow.core.api.UpdateExecutionResult;
import com.mongodb.MongoBulkWriteException;
import com.mongodb.MongoClientException;
import com.mongodb.MongoCommandException;
import com.mongodb.MongoException;
import com.mongodb.MongoExecutionTimeoutException;
import com.mongodb.ServerAddress;
import com.mongodb.bulk.BulkWriteError;
import com.mongodb.bulk.BulkWriteResult;
import com.mongodb.bulk.BulkWriteUpsert;
import com.mongodb.client.ClientSession;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.BulkWriteOptions;
import com.mongodb.client.model.CountOptions;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.InsertManyOptions;
import com.mongodb.client.model.ReplaceOptions;
import com.mongodb.client.model.ReturnDocument;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.WriteModel;
import com.mongodb.client.result.UpdateResult;
import org.bson.BsonDocument;
import org.bson.BsonInt32;
import org.bson.BsonSerializationException;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Offline coverage of how {@link MongoQueryExecutor} drives the driver: batch ordering and
 * partial-failure reporting, the transaction lifecycle, and the options a single write is sent
 * with. The driver is mocked, so nothing here proves MongoDB's own behaviour — that is
 * {@link MongoQueryEngineIntegrationTest}'s job.
 */
class MongoQueryExecutorTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final MongoClientManager clientManager = mock(MongoClientManager.class);
    private final MongoClient client = mock(MongoClient.class);
    private final MongoDatabase database = mock(MongoDatabase.class);
    @SuppressWarnings("unchecked")
    private final MongoCollection<Document> collection = mock(MongoCollection.class);
    private final ClientSession session = mock(ClientSession.class);

    private final MongoQueryExecutor executor = new MongoQueryExecutor(clientManager,
            new MongoQueryParser(TestMessages.keyEcho()),
            new MongoRowSecurityApplier(TestMessages.keyEcho()), new MongoResultMapper(),
            new MongoExceptionTranslator(TestMessages.keyEcho()), TestMessages.keyEcho(),
            Clock.systemUTC());

    @BeforeEach
    void wire() {
        when(clientManager.database(any(), anyBoolean())).thenReturn(database);
        when(clientManager.connect(any()))
                .thenReturn(new MongoClientManager.Connection(client, database));
        when(database.getCollection(anyString())).thenReturn(collection);
        when(client.startSession()).thenReturn(session);
    }

    private static QueryExecutionRequest request(String query, RowSecurityDirective... rls) {
        return new QueryExecutionRequest(UUID.randomUUID(), query, QueryType.UPDATE, null, null,
                List.of(), List.of(), List.of(rls), false, List.of(query));
    }

    private long affected(String query) {
        return ((UpdateExecutionResult) executor.execute(request(query), null, 100, TIMEOUT))
                .rowsAffected();
    }

    private static BulkWriteResult wrote(int inserted, int matched, int deleted, int upserted) {
        var upserts = java.util.stream.IntStream.range(0, upserted)
                .mapToObj(i -> new BulkWriteUpsert(i, new BsonInt32(i)))
                .toList();
        return BulkWriteResult.acknowledged(inserted, matched, deleted, matched, upserts,
                List.of());
    }

    private static RowSecurityDirective tenantOn(String collection) {
        return new RowSecurityDirective(UUID.randomUUID(), collection, "tenant",
                RowSecurityOperator.EQUALS, List.of(7));
    }

    private void serverSays(Document hello) {
        when(database.runCommand(ArgumentMatchers.<Bson>any())).thenReturn(hello);
    }

    // ---- masked fields in reads that reshape their documents ----

    private static QueryExecutionRequest masked(String query, String maskedField) {
        var mask = new ColumnMaskDirective(maskedField, MaskingStrategy.FULL, Map.of(),
                UUID.randomUUID());
        return new QueryExecutionRequest(UUID.randomUUID(), query, QueryType.SELECT, null, null,
                List.of(), List.of(mask), List.of(), false, List.of(query));
    }

    @Test
    void distinctNamesItsColumnAfterTheKeySoAMaskFindsTheValues() {
        serverSays(new Document("values", List.of("123", "456")));

        var result = (SelectExecutionResult) executor.execute(
                masked("db.users.distinct('profile.ssn')", "users.profile.ssn"), null, 100,
                TIMEOUT);

        assertThat(result.columns()).extracting("name").containsExactly("profile.ssn");
        assertThat(result.rows()).containsExactly(List.of("***"), List.of("***"));
    }

    @Test
    void distinctOnAFieldBelowAMaskedOneIsMasked() {
        serverSays(new Document("values", List.of("NYC")));

        var result = (SelectExecutionResult) executor.execute(
                masked("db.users.distinct('profile.city')", "users.profile"), null, 100, TIMEOUT);

        assertThat(result.rows()).containsExactly(List.of("***"));
    }

    @Test
    void aReadThatRenamesAMaskedFieldIsRefusedBeforeTheDatabaseIsReached() {
        assertThatThrownBy(() -> executor.execute(
                masked("db.users.aggregate([{ $project: { x: '$ssn' } }])", "users.ssn"), null,
                100, TIMEOUT))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessage("error.mongo.masked_field_reference [$ssn]");
        verify(clientManager, never()).database(any(), anyBoolean());
    }

    // ---- ordered batches ----

    @Test
    void aBatchSumsTheDocumentsEachOperationTouched() {
        when(collection.bulkWrite(anyList(), any(BulkWriteOptions.class)))
                .thenReturn(wrote(2, 0, 0, 0), wrote(0, 0, 0, 1), wrote(0, 0, 3, 0));

        long affected = affected("db.a.insertMany([{ x: 1 }, { x: 2 }]);"
                + " db.a.updateOne({ x: 9 }, { $set: { y: 1 } }, { upsert: true });"
                + " db.a.deleteMany({ y: 1 })");

        assertThat(affected).isEqualTo(6);
        verify(clientManager).database(null, false);
    }

    @Test
    void anOrderedBatchStopsAtTheFirstFailureAndSaysWhatStaysApplied() {
        when(collection.bulkWrite(anyList(), any(BulkWriteOptions.class)))
                .thenReturn(wrote(0, 0, 1, 0))
                .thenThrow(new MongoException(11000, "E11000 duplicate key"));

        assertThatThrownBy(() -> affected("db.a.deleteOne({ x: 1 }); db.a.insertOne({ _id: 1 });"
                + " db.a.deleteOne({ x: 3 })"))
                .isInstanceOf(QueryExecutionFailedException.class)
                .hasMessage("error.mongo.batch_failed [2, 3, 1, 0]")
                .satisfies(ex -> assertThat(((QueryExecutionFailedException) ex).detail())
                        .contains("#2: E11000 duplicate key"));
        verify(collection, times(2)).bulkWrite(anyList(), any(BulkWriteOptions.class));
    }

    @Test
    void aTimeoutPartWayThroughABatchIsAPartialFailureNotATimeout() {
        when(collection.bulkWrite(anyList(), any(BulkWriteOptions.class)))
                .thenReturn(wrote(0, 1, 0, 0))
                .thenThrow(new MongoExecutionTimeoutException(50, "exceeded time limit"));

        assertThatThrownBy(() -> affected(
                "db.a.updateOne({ x: 1 }, { $set: { y: 1 } }); db.a.deleteMany({ y: 2 })"))
                .isInstanceOf(QueryExecutionFailedException.class)
                .hasMessage("error.mongo.batch_failed [2, 2, 1, 0]");
    }

    @Test
    void aFailedInsertManyReportsTheDocumentsItWroteBeforeFailing() {
        // The server keeps the documents inserted before the duplicate and says so on the error.
        var duplicate = new MongoBulkWriteException(wrote(1, 0, 0, 0),
                List.of(new BulkWriteError(11000, "E11000 duplicate key", new BsonDocument(), 1)),
                null, new ServerAddress("localhost"), Set.of());
        when(collection.bulkWrite(anyList(), any(BulkWriteOptions.class))).thenThrow(duplicate);

        assertThatThrownBy(() -> affected(
                "db.t.insertMany([{ _id: 1 }, { _id: 1 }]); db.t.deleteOne({ _id: 9 })"))
                .isInstanceOf(QueryExecutionFailedException.class)
                .hasMessage("error.mongo.batch_failed [1, 2, 0, 1]")
                .satisfies(ex -> assertThat(((QueryExecutionFailedException) ex).vendorCode())
                        .isEqualTo(11000));
        verify(collection, times(1)).bulkWrite(anyList(), any(BulkWriteOptions.class));
    }

    @Test
    void aDriverSideRefusalPartWayThroughABatchStillReportsWhatRan() {
        // Not a MongoException: the driver refuses the document before sending it.
        when(collection.bulkWrite(anyList(), any(BulkWriteOptions.class)))
                .thenReturn(wrote(1, 0, 0, 0))
                .thenThrow(new BsonSerializationException("field name contains NUL"));

        assertThatThrownBy(() -> affected("db.a.insertOne({ x: 1 }); db.a.insertOne({ y: 2 })"))
                .isInstanceOf(QueryExecutionFailedException.class)
                .hasMessage("error.mongo.batch_failed [2, 2, 1, 0]")
                .satisfies(ex -> assertThat(((QueryExecutionFailedException) ex).detail())
                        .contains("#2: field name contains NUL"));
    }

    @Test
    void anUnacknowledgedWriteCountsNothingRatherThanFailing() {
        when(collection.bulkWrite(anyList(), any(BulkWriteOptions.class)))
                .thenReturn(BulkWriteResult.unacknowledged());

        assertThat(affected("db.a.insertOne({ x: 1 }); db.a.deleteMany({ x: 1 })")).isZero();
        verify(collection, times(2)).bulkWrite(anyList(), any(BulkWriteOptions.class));
    }

    // ---- unordered steps ----

    @Test
    void anUnorderedStepAttemptsEveryOperationAndListsTheFailures() {
        when(collection.bulkWrite(anyList(), any(BulkWriteOptions.class)))
                .thenThrow(new MongoException(11000, "first"))
                .thenReturn(wrote(1, 0, 0, 0))
                .thenThrow(new MongoException(121, "third"))
                .thenReturn(wrote(1, 0, 0, 0));

        assertThatThrownBy(() -> affected("db.a.bulkWrite(["
                + "{ insertOne: { document: { _id: 1 } } }, { insertOne: { document: { _id: 2 } } },"
                + "{ insertOne: { document: { _id: 3 } } }, { insertOne: { document: { _id: 4 } } }"
                + "], { ordered: false })"))
                .isInstanceOf(QueryExecutionFailedException.class)
                .hasMessage("error.mongo.batch_failed [1, 3, 4, 2, 0]")
                .satisfies(ex -> assertThat(((QueryExecutionFailedException) ex).detail())
                        .contains("#1: first", "#3: third"));
        verify(collection, times(4)).bulkWrite(anyList(), any(BulkWriteOptions.class));
    }

    @Test
    void aFailedUnorderedStepStillEndsTheBatchBeforeTheNextStatement() {
        when(collection.bulkWrite(anyList(), any(BulkWriteOptions.class)))
                .thenThrow(new MongoException(11000, "dup"))
                .thenReturn(wrote(1, 0, 0, 0));

        assertThatThrownBy(() -> affected("db.a.bulkWrite(["
                + "{ insertOne: { document: { _id: 1 } } }, { insertOne: { document: { _id: 2 } } }"
                + "], { ordered: false }); db.a.deleteMany({ x: 1 })"))
                .hasMessage("error.mongo.batch_failed [1, 3, 1, 0]");
        verify(collection, times(2)).bulkWrite(anyList(), any(BulkWriteOptions.class));
    }

    @Test
    void anUnorderedInsertManyInABatchIsSentUnordered() {
        when(collection.bulkWrite(anyList(), any(BulkWriteOptions.class)))
                .thenReturn(wrote(2, 0, 0, 0), wrote(0, 0, 1, 0));

        affected("db.a.insertMany([{ x: 1 }, { x: 2 }], { ordered: false });"
                + " db.a.deleteOne({ x: 1 })");

        var options = ArgumentCaptor.forClass(BulkWriteOptions.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<WriteModel<Document>>> models = ArgumentCaptor.forClass(List.class);
        verify(collection, times(2)).bulkWrite(models.capture(), options.capture());
        assertThat(options.getAllValues()).extracting(BulkWriteOptions::isOrdered)
                .containsExactly(false, true);
        assertThat(models.getAllValues().get(0)).hasSize(2);
    }

    // ---- transactions ----

    @Test
    void aTransactionRunsEveryOperationInTheSessionThenCommits() {
        serverSays(new Document("setName", "rs0"));
        when(collection.bulkWrite(eq(session), anyList(), any(BulkWriteOptions.class)))
                .thenReturn(wrote(0, 1, 0, 0), wrote(1, 0, 0, 0));

        long affected = affected("BEGIN; db.a.updateOne({ x: 1 }, { $set: { y: 2 } });"
                + " db.b.insertOne({ z: 3 }); COMMIT;");

        assertThat(affected).isEqualTo(2);
        var order = inOrder(session, collection);
        order.verify(session).startTransaction();
        order.verify(collection, times(2))
                .bulkWrite(eq(session), anyList(), any(BulkWriteOptions.class));
        order.verify(session).commitTransaction();
        order.verify(session).close();
        verify(session, never()).abortTransaction();
        verify(collection, never()).bulkWrite(anyList(), any(BulkWriteOptions.class));
    }

    @Test
    void aFailedOperationAbortsTheTransactionAndNeverCommits() {
        serverSays(new Document("setName", "rs0"));
        when(collection.bulkWrite(eq(session), anyList(), any(BulkWriteOptions.class)))
                .thenReturn(wrote(0, 0, 1, 0))
                .thenThrow(new MongoException(11000, "E11000 duplicate key"));

        assertThatThrownBy(() -> affected("session.startTransaction(); db.a.deleteOne({ x: 1 });"
                + " db.a.insertOne({ _id: 1 }); db.a.deleteOne({ x: 3 });"
                + " session.commitTransaction()"))
                .isInstanceOf(QueryExecutionFailedException.class)
                .hasMessage("error.mongo.transaction_failed [2, 3]");
        verify(collection, times(2))
                .bulkWrite(eq(session), anyList(), any(BulkWriteOptions.class));
        verify(session).abortTransaction();
        verify(session, never()).commitTransaction();
        verify(session).close();
    }

    @Test
    void theOriginalFailureIsReportedEvenWhenTheAbortItselfFails() {
        serverSays(new Document("setName", "rs0"));
        when(collection.bulkWrite(eq(session), anyList(), any(BulkWriteOptions.class)))
                .thenThrow(new MongoException(11000, "dup"));
        doThrow(new IllegalStateException("no transaction")).when(session).abortTransaction();

        assertThatThrownBy(() -> affected("BEGIN; db.a.insertOne({ _id: 1 }); COMMIT"))
                .hasMessage("error.mongo.transaction_failed [1, 1]");
    }

    @Test
    void aFailedCommitIsReportedAsSuch() {
        serverSays(new Document("setName", "rs0"));
        when(collection.bulkWrite(eq(session), anyList(), any(BulkWriteOptions.class)))
                .thenReturn(wrote(1, 0, 0, 0));
        doThrow(new MongoException(251, "transaction aborted")).when(session).commitTransaction();

        assertThatThrownBy(() -> affected("BEGIN; db.a.insertOne({ _id: 1 }); COMMIT"))
                .isInstanceOf(QueryExecutionFailedException.class)
                .hasMessage("error.mongo.transaction_commit_failed");
        // The driver refuses an abort once a commit has been sent, so none is attempted.
        verify(session, never()).abortTransaction();
        verify(session).close();
    }

    @Test
    void aCommitWhoseOutcomeIsUnknownIsNotReportedAsAFailure() {
        serverSays(new Document("setName", "rs0"));
        when(collection.bulkWrite(eq(session), anyList(), any(BulkWriteOptions.class)))
                .thenReturn(wrote(1, 0, 0, 0));
        var lost = new MongoException(89, "network timeout");
        lost.addLabel(MongoException.UNKNOWN_TRANSACTION_COMMIT_RESULT_LABEL);
        doThrow(lost).when(session).commitTransaction();

        assertThatThrownBy(() -> affected("BEGIN; db.a.insertOne({ _id: 1 }); COMMIT"))
                .isInstanceOf(QueryExecutionFailedException.class)
                .hasMessage("error.mongo.transaction_commit_unknown");
    }

    @Test
    void aDriverSideRefusalInsideATransactionAbortsIt() {
        serverSays(new Document("setName", "rs0"));
        when(collection.bulkWrite(eq(session), anyList(), any(BulkWriteOptions.class)))
                .thenReturn(wrote(1, 0, 0, 0))
                .thenThrow(new BsonSerializationException("field name contains NUL"));

        assertThatThrownBy(() -> affected(
                "BEGIN; db.a.insertOne({ _id: 1 }); db.a.insertOne({ _id: 2 }); COMMIT"))
                .isInstanceOf(QueryExecutionFailedException.class)
                .hasMessage("error.mongo.transaction_failed [2, 2]");
        verify(session).abortTransaction();
        verify(session, never()).commitTransaction();
    }

    @Test
    void aTransactionTakesItsClientAndDatabaseFromOneLookup() {
        serverSays(new Document("setName", "rs0"));
        when(collection.bulkWrite(eq(session), anyList(), any(BulkWriteOptions.class)))
                .thenReturn(wrote(1, 0, 0, 0));

        affected("BEGIN; db.a.insertOne({ _id: 1 }); COMMIT");

        verify(clientManager).connect(null);
        verify(clientManager, never()).database(any(), anyBoolean());
    }

    @Test
    void aStandaloneServerRefusesATransactionBeforeAnyWrite() {
        serverSays(new Document("isWritablePrimary", true));

        assertThatThrownBy(() -> affected("BEGIN; db.a.insertOne({ _id: 1 }); COMMIT"))
                .isInstanceOf(QueryExecutionFailedException.class)
                .hasMessage("error.mongo.transactions_unsupported");
        verify(client, never()).startSession();
        verifyNoInteractions(collection);
    }

    @Test
    void aShardedClusterSupportsTransactions() {
        serverSays(new Document("msg", "isdbgrid"));
        when(collection.bulkWrite(eq(session), anyList(), any(BulkWriteOptions.class)))
                .thenReturn(wrote(1, 0, 0, 0));

        assertThat(affected("BEGIN; db.a.insertOne({ _id: 1 }); COMMIT")).isEqualTo(1);
        verify(session).commitTransaction();
    }

    @Test
    void anOlderServerIsAskedWithTheLegacyHandshake() {
        var commandNotFound = new MongoCommandException(
                BsonDocument.parse("{ ok: 0, code: 59, errmsg: 'no such command: hello' }"),
                new ServerAddress("localhost"));
        // Null-safe: Mockito replays earlier matchers against the null it passes while stubbing.
        when(database.runCommand(ArgumentMatchers.<Bson>argThat(
                command -> command instanceof Document doc && doc.containsKey("hello"))))
                .thenThrow(commandNotFound);
        when(database.runCommand(ArgumentMatchers.<Bson>argThat(
                command -> command instanceof Document doc && doc.containsKey("isMaster"))))
                .thenReturn(new Document("setName", "rs0"));
        when(collection.bulkWrite(eq(session), anyList(), any(BulkWriteOptions.class)))
                .thenReturn(wrote(1, 0, 0, 0));

        assertThat(affected("BEGIN; db.a.insertOne({ _id: 1 }); COMMIT")).isEqualTo(1);
    }

    @Test
    void aSessionThatCannotStartIsAnOrdinaryExecutionFailure() {
        serverSays(new Document("setName", "rs0"));
        when(client.startSession()).thenThrow(new MongoClientException("sessions unsupported"));

        assertThatThrownBy(() -> affected("BEGIN; db.a.insertOne({ _id: 1 }); COMMIT"))
                .isInstanceOf(QueryExecutionFailedException.class)
                .hasMessage("error.query_execution_failed");
    }

    // ---- row security and estimates ----

    @Test
    void anUnfilterableOperationRejectsTheBatchBeforeAnyDatabaseAccess() {
        var query = "db.logs.deleteOne({ x: 1 }); db.users.insertOne({ a: 1 })";
        assertThatThrownBy(() -> executor.execute(request(query, tenantOn("users")), null, 100,
                TIMEOUT)).isInstanceOf(UnrewritableRowSecurityException.class);
        verifyNoInteractions(clientManager);
    }

    @Test
    void rowSecurityIsMergedIntoEveryOperationOfABatch() {
        when(collection.bulkWrite(anyList(), any(BulkWriteOptions.class)))
                .thenReturn(wrote(0, 0, 1, 0));
        var directive = tenantOn("users");

        var result = (UpdateExecutionResult) executor.execute(
                request("db.users.deleteOne({ x: 1 }); db.users.deleteOne({ x: 2 })", directive),
                null, 100, TIMEOUT);

        assertThat(result.appliedRowSecurityPolicyIds()).containsExactly(directive.policyId());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<WriteModel<Document>>> models = ArgumentCaptor.forClass(List.class);
        verify(collection, times(2)).bulkWrite(models.capture(), any(BulkWriteOptions.class));
        assertThat(models.getAllValues()).allSatisfy(sent ->
                assertThat(sent.get(0).toString()).contains("tenant"));
    }

    @Test
    void aBatchHasNoDryRunButIsStillCheckedAgainstRowSecurity() {
        var query = "db.users.deleteOne({ x: 1 }); db.users.deleteOne({ x: 2 })";
        var result = executor.dryRun(request(query), null, TIMEOUT);
        assertThat(result.supported()).isFalse();
        assertThat(result.unsupportedReason()).isEqualTo("error.mongo.batch_estimate_unsupported");

        var policied = "db.users.deleteOne({ x: 1 }); db.users.insertOne({ a: 1 })";
        assertThatThrownBy(() -> executor.dryRun(request(policied, tenantOn("users")), null,
                TIMEOUT)).isInstanceOf(UnrewritableRowSecurityException.class);
        verifyNoInteractions(clientManager);
    }

    @Test
    void aBatchHasNoAffectedRowCount() {
        var result = executor.countAffectedRows(
                request("db.a.deleteOne({ x: 1 }); db.a.deleteMany({ x: 2 })"), null, TIMEOUT);
        assertThat(result.supported()).isFalse();
        assertThat(result.unsupportedReason()).isEqualTo("error.mongo.batch_estimate_unsupported");
        verifyNoInteractions(clientManager);
    }

    @Test
    void anUpsertThatMatchesNothingCountsTheDocumentItWillInsert() {
        when(collection.countDocuments(any(Bson.class), any(CountOptions.class)))
                .thenReturn(0L, 0L, 5L, 5L);
        var upsertOne = "db.a.updateOne({ x: 1 }, { $set: { y: 2 } }, { upsert: true })";
        var plainOne = "db.a.updateOne({ x: 1 }, { $set: { y: 2 } })";
        var upsertMany = "db.a.updateMany({ x: 1 }, { $set: { y: 2 } }, { upsert: true })";

        assertThat(executor.countAffectedRows(request(upsertOne), null, TIMEOUT).affectedRows())
                .isEqualTo(1L);
        assertThat(executor.countAffectedRows(request(plainOne), null, TIMEOUT).affectedRows())
                .isZero();
        assertThat(executor.countAffectedRows(request(upsertMany), null, TIMEOUT).affectedRows())
                .isEqualTo(5L);
        assertThat(executor.countAffectedRows(request(upsertOne), null, TIMEOUT).affectedRows())
                .isEqualTo(1L);
    }

    @Test
    void theExplainOfAnUpsertCarriesTheFlag() {
        when(database.runCommand(ArgumentMatchers.<Bson>any()))
                .thenReturn(new Document("queryPlanner", new Document()));

        executor.dryRun(request(
                "db.a.updateOne({ x: 1 }, { $set: { y: 2 } }, { upsert: true })"), null, TIMEOUT);
        executor.dryRun(request("{ \"findAndModify\": \"a\", \"query\": { \"x\": 1 },"
                + " \"update\": { \"$set\": { \"y\": 2 } }, \"upsert\": true }"), null, TIMEOUT);
        executor.dryRun(request("db.a.updateMany({ x: 1 }, { $set: { y: 2 } })"), null, TIMEOUT);

        var commands = ArgumentCaptor.forClass(Bson.class);
        verify(database, times(3)).runCommand(commands.capture());
        var explained = commands.getAllValues().stream()
                .map(command -> (Document) ((Document) command).get("explain")).toList();
        assertThat(explained.get(0).getList("updates", Document.class).get(0))
                .containsEntry("upsert", true).containsEntry("multi", false);
        assertThat(explained.get(1)).containsEntry("upsert", true);
        assertThat(explained.get(2).getList("updates", Document.class).get(0))
                .doesNotContainKey("upsert").containsEntry("multi", true);
    }

    // ---- single statements carry their options ----

    @Test
    void aSingleUpsertIsSentAsOneAndCountsTheInsertedDocument() {
        when(collection.updateOne(any(Bson.class), any(Bson.class), any(UpdateOptions.class)))
                .thenReturn(UpdateResult.acknowledged(0, 0L, new BsonInt32(1)));
        when(collection.updateMany(any(Bson.class), any(Bson.class), any(UpdateOptions.class)))
                .thenReturn(UpdateResult.acknowledged(4, 4L, null));
        when(collection.replaceOne(any(Bson.class), any(Document.class),
                any(ReplaceOptions.class)))
                .thenReturn(UpdateResult.acknowledged(0, 0L, new BsonInt32(2)));

        assertThat(affected("db.a.updateOne({ x: 1 }, { $set: { y: 2 } }, { upsert: true })"))
                .isEqualTo(1);
        assertThat(affected("db.a.updateMany({ x: 1 }, { $set: { y: 2 } })")).isEqualTo(4);
        assertThat(affected("db.a.replaceOne({ x: 1 }, { y: 2 }, { upsert: true })"))
                .isEqualTo(1);

        var updateOne = ArgumentCaptor.forClass(UpdateOptions.class);
        verify(collection).updateOne(any(Bson.class), any(Bson.class), updateOne.capture());
        assertThat(updateOne.getValue().isUpsert()).isTrue();
        var updateMany = ArgumentCaptor.forClass(UpdateOptions.class);
        verify(collection).updateMany(any(Bson.class), any(Bson.class), updateMany.capture());
        assertThat(updateMany.getValue().isUpsert()).isFalse();
        var replace = ArgumentCaptor.forClass(ReplaceOptions.class);
        verify(collection).replaceOne(any(Bson.class), any(Document.class), replace.capture());
        assertThat(replace.getValue().isUpsert()).isTrue();
    }

    @Test
    void aSingleInsertManyHonoursOrderedFalse() {
        assertThat(affected("db.a.insertMany([{ x: 1 }, { x: 2 }], { ordered: false })"))
                .isEqualTo(2);
        assertThat(affected("db.a.insertMany([{ x: 1 }])")).isEqualTo(1);

        var options = ArgumentCaptor.forClass(InsertManyOptions.class);
        verify(collection, times(2)).insertMany(anyList(), options.capture());
        assertThat(options.getAllValues()).extracting(InsertManyOptions::isOrdered)
                .containsExactly(false, true);
    }

    @Test
    void findOneAndUpdateAsksForTheWrittenDocumentOnlyWhenUpserting() {
        when(collection.findOneAndUpdate(any(Bson.class), any(Bson.class),
                any(FindOneAndUpdateOptions.class)))
                .thenReturn(new Document("_id", 1), (Document) null);

        assertThat(affected(
                "db.a.findOneAndUpdate({ x: 1 }, { $set: { y: 2 } }, { upsert: true })"))
                .isEqualTo(1);
        assertThat(affected("db.a.findOneAndUpdate({ x: 1 }, { $set: { y: 2 } })")).isZero();

        var options = ArgumentCaptor.forClass(FindOneAndUpdateOptions.class);
        verify(collection, times(2))
                .findOneAndUpdate(any(Bson.class), any(Bson.class), options.capture());
        assertThat(options.getAllValues()).extracting(FindOneAndUpdateOptions::isUpsert)
                .containsExactly(true, false);
        assertThat(options.getAllValues()).extracting(FindOneAndUpdateOptions::getReturnDocument)
                .containsExactly(ReturnDocument.AFTER, ReturnDocument.BEFORE);
    }
}
