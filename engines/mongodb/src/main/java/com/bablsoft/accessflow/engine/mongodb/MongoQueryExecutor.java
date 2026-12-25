package com.bablsoft.accessflow.engine.mongodb;

import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.EngineMessages;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.QueryAffectedRowsResult;
import com.bablsoft.accessflow.core.api.QueryDryRunResult;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryExecutionResult;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SampleTableRequest;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.bablsoft.accessflow.core.api.UpdateExecutionResult;
import com.mongodb.MongoBulkWriteException;
import com.mongodb.MongoCommandException;
import com.mongodb.MongoException;
import com.mongodb.bulk.BulkWriteResult;
import com.mongodb.client.ClientSession;
import com.mongodb.client.FindIterable;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.MongoIterable;
import com.mongodb.client.model.BulkWriteOptions;
import com.mongodb.client.model.CountOptions;
import com.mongodb.client.model.DeleteManyModel;
import com.mongodb.client.model.DeleteOneModel;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.InsertManyOptions;
import com.mongodb.client.model.InsertOneModel;
import com.mongodb.client.model.ReplaceOneModel;
import com.mongodb.client.model.ReplaceOptions;
import com.mongodb.client.model.ReturnDocument;
import com.mongodb.client.model.UpdateManyModel;
import com.mongodb.client.model.UpdateOneModel;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.WriteModel;
import com.mongodb.client.result.UpdateResult;
import org.bson.BSONException;
import org.bson.Document;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Executes a MongoDB query for a {@link DatasourceConnectionDescriptor#dbType()} of
 * {@code MONGODB} — the document-engine analogue of the host's JDBC execution path. Re-parses the
 * submitted query, applies row-security predicates, runs the operation through the native driver
 * (read operations capped at {@code maxRows + 1} to detect truncation, bounded by a per-operation
 * {@code maxTime}), and maps the result through {@link MongoResultMapper} (which applies column
 * masking). Returns a {@code SelectExecutionResult} for reads and an {@code UpdateExecutionResult}
 * for writes/DDL.
 *
 * <p>A {@link MongoBatch} of several writes runs its operations one at a time, in order. Outside a
 * transaction nothing is rolled back: a failure reports which operations failed and how many stay
 * applied. Inside a {@code BEGIN … COMMIT} envelope the batch runs in one multi-document
 * transaction and a failure aborts it.
 */
class MongoQueryExecutor {

    private final MongoClientManager clientManager;
    private final MongoQueryParser parser;
    private final MongoRowSecurityApplier rowSecurityApplier;
    private final MongoResultMapper resultMapper;
    private final MongoMaskGuard maskGuard;
    private final MongoExceptionTranslator exceptionTranslator;
    private final EngineMessages messages;
    private final Clock clock;

    MongoQueryExecutor(MongoClientManager clientManager, MongoQueryParser parser,
                       MongoRowSecurityApplier rowSecurityApplier, MongoResultMapper resultMapper,
                       MongoExceptionTranslator exceptionTranslator, EngineMessages messages,
                       Clock clock) {
        this.clientManager = clientManager;
        this.parser = parser;
        this.rowSecurityApplier = rowSecurityApplier;
        this.resultMapper = resultMapper;
        this.maskGuard = new MongoMaskGuard(messages);
        this.exceptionTranslator = exceptionTranslator;
        this.messages = messages;
        this.clock = clock;
    }

    QueryExecutionResult execute(QueryExecutionRequest request,
                                 DatasourceConnectionDescriptor descriptor, int maxRows,
                                 Duration timeout) {
        var start = clock.instant();
        var batch = parser.parseBatch(request.sql());
        if (!batch.isSingle()) {
            return executeBatch(batch, request, descriptor, timeout, start);
        }
        var applied = rowSecurityApplier.apply(batch.single(), request.rowSecurityPredicates());
        var command = applied.command();
        var policyIds = applied.appliedPolicyIds();
        boolean read = command.operation().isRead();
        // Refused before anything is read: a masked field may not come back under another name.
        boolean reshaped = read && maskGuard.inspect(command, request.restrictedColumns(),
                request.columnMasks());
        var database = clientManager.database(descriptor, read);
        try {
            if (read) {
                var docs = runRead(database, command, maxRows, timeout);
                var result = resultMapper.materialize(docs, maxRows, durationSince(start),
                        request.restrictedColumns(), request.columnMasks(), reshaped);
                return policyIds.isEmpty() ? result : result.withRowSecurityPolicyIds(policyIds);
            }
            long affected = runWrite(database, command);
            return new UpdateExecutionResult(affected, durationSince(start), policyIds);
        } catch (MongoException ex) {
            throw exceptionTranslator.translate(ex, timeout);
        }
    }

    SelectExecutionResult sampleTable(SampleTableRequest request,
                                      DatasourceConnectionDescriptor descriptor, int maxRows,
                                      Duration timeout) {
        var start = clock.instant();
        // Sample = find({}) over the collection, funneled through the same row-security + masking
        // pipeline as execute() so parity is automatic.
        var command = MongoCommand.builder(request.table(), MongoOperation.FIND)
                .filter(new Document())
                .build();
        var applied = rowSecurityApplier.apply(command, request.rowSecurityPredicates());
        var policyIds = applied.appliedPolicyIds();
        var database = clientManager.database(descriptor, true);
        try {
            var docs = runRead(database, applied.command(), maxRows, timeout);
            var result = resultMapper.materialize(docs, maxRows, durationSince(start),
                    request.restrictedColumns(), request.columnMasks());
            return policyIds.isEmpty() ? result : result.withRowSecurityPolicyIds(policyIds);
        } catch (MongoException ex) {
            throw exceptionTranslator.translate(ex, timeout);
        }
    }

    QueryDryRunResult dryRun(QueryExecutionRequest request,
                             DatasourceConnectionDescriptor descriptor, Duration timeout) {
        var start = clock.instant();
        var batch = parser.parseBatch(request.sql());
        if (!batch.isSingle()) {
            // Still rewritten first, so an unfilterable operation is refused exactly as it would
            // be for a single statement. A batch has no single plan to return.
            rowSecurityApplier.applyAll(batch, request.rowSecurityPredicates());
            return QueryDryRunResult.unsupported(MongoQueryEngine.ENGINE_ID,
                    messages.get("error.mongo.batch_estimate_unsupported"));
        }
        var applied = rowSecurityApplier.apply(batch.single(), request.rowSecurityPredicates());
        var command = applied.command();
        // explain (queryPlanner verbosity) plans without executing — but only find/aggregate/count/
        // distinct/update/delete/findAndModify are explainable. INSERT and DDL have no plan.
        Document explainTarget = explainTarget(command);
        if (explainTarget == null) {
            return QueryDryRunResult.unsupported(MongoQueryEngine.ENGINE_ID);
        }
        var database = clientManager.database(descriptor, true);
        try {
            var response = database.runCommand(new Document("explain", explainTarget)
                    .append("verbosity", "queryPlanner"));
            var plan = MongoPlanMapper.toPlan(response, command.collection());
            return QueryDryRunResult.of(MongoQueryEngine.ENGINE_ID, command.operation().queryType(),
                    null, plan, response.toJson(), applied.appliedPolicyIds(), durationSince(start));
        } catch (MongoException ex) {
            throw exceptionTranslator.translate(ex, timeout);
        }
    }

    QueryAffectedRowsResult countAffectedRows(QueryExecutionRequest request,
                                              DatasourceConnectionDescriptor descriptor,
                                              Duration timeout) {
        if (request.queryType() != QueryType.UPDATE && request.queryType() != QueryType.DELETE) {
            return QueryAffectedRowsResult.unsupported(MongoQueryEngine.ENGINE_ID);
        }
        var start = clock.instant();
        MongoCommand command;
        try {
            var batch = parser.parseBatch(request.sql());
            if (!batch.isSingle()) {
                // Earlier operations change what later ones match, so no count taken up front is
                // provably the number of documents the batch will affect.
                return QueryAffectedRowsResult.unsupported(MongoQueryEngine.ENGINE_ID,
                        messages.get("error.mongo.batch_estimate_unsupported"));
            }
            command = rowSecurityApplier.apply(batch.single(), request.rowSecurityPredicates())
                    .command();
        } catch (InvalidSqlException | UnrewritableRowSecurityException ex) {
            // Fail closed: a shape we cannot parse or securely filter is never counted unfiltered.
            return QueryAffectedRowsResult.unsupported(MongoQueryEngine.ENGINE_ID, ex.getMessage());
        }
        var operation = command.operation();
        if (operation.queryType() != QueryType.UPDATE && operation.queryType() != QueryType.DELETE) {
            return QueryAffectedRowsResult.unsupported(MongoQueryEngine.ENGINE_ID);
        }
        var database = clientManager.database(descriptor, true);
        try {
            var collection = database.getCollection(command.collection());
            var options = new CountOptions().maxTime(Math.max(1, timeout.toMillis()),
                    TimeUnit.MILLISECONDS);
            long matched = collection.countDocuments(filterOrEmpty(command.filter()), options);
            return QueryAffectedRowsResult.of(MongoQueryEngine.ENGINE_ID,
                    affectedBy(command, matched), durationSince(start));
        } catch (MongoException ex) {
            throw exceptionTranslator.translate(ex, timeout);
        }
    }

    /** The documents a write touches, given how many its filter matches right now. */
    private static long affectedBy(MongoCommand command, long matched) {
        if (matched == 0 && command.isUpsert()) {
            // Nothing matches, so the upsert inserts exactly one document.
            return 1;
        }
        // *_ONE (and findOneAndUpdate/replaceOne) statements touch at most one document.
        return switch (command.operation()) {
            case UPDATE_ONE, REPLACE_ONE, FIND_ONE_AND_UPDATE, DELETE_ONE -> Math.min(matched, 1);
            default -> matched;
        };
    }

    /** The explain sub-command document for an explainable operation, or {@code null} otherwise. */
    private static Document explainTarget(MongoCommand command) {
        var coll = command.collection();
        return switch (command.operation()) {
            case FIND -> {
                var doc = new Document("find", coll).append("filter", filterOrEmpty(command.filter()));
                if (command.projection() != null) {
                    doc.append("projection", command.projection());
                }
                if (command.sort() != null) {
                    doc.append("sort", command.sort());
                }
                if (command.skip() != null) {
                    doc.append("skip", command.skip());
                }
                if (command.limit() != null) {
                    doc.append("limit", command.limit());
                }
                yield doc;
            }
            case AGGREGATE -> new Document("aggregate", coll)
                    .append("pipeline", command.pipeline())
                    .append("cursor", new Document());
            case COUNT_DOCUMENTS -> new Document("count", coll)
                    .append("query", filterOrEmpty(command.filter()));
            case DISTINCT -> new Document("distinct", coll)
                    .append("key", command.distinctKey())
                    .append("query", filterOrEmpty(command.filter()));
            case UPDATE_ONE, REPLACE_ONE -> updateExplain(command, false);
            case UPDATE_MANY -> updateExplain(command, true);
            case FIND_ONE_AND_UPDATE -> {
                var doc = new Document("findAndModify", coll)
                        .append("query", filterOrEmpty(command.filter()))
                        .append("update", command.update());
                if (command.isUpsert()) {
                    doc.append("upsert", true);
                }
                yield doc;
            }
            case DELETE_ONE -> new Document("delete", coll).append("deletes",
                    List.of(new Document("q", filterOrEmpty(command.filter())).append("limit", 1)));
            case DELETE_MANY -> new Document("delete", coll).append("deletes",
                    List.of(new Document("q", filterOrEmpty(command.filter())).append("limit", 0)));
            default -> null;
        };
    }

    private static Document updateExplain(MongoCommand command, boolean multi) {
        var spec = new Document("q", filterOrEmpty(command.filter()))
                .append("u", command.update()).append("multi", multi);
        if (command.isUpsert()) {
            spec.append("upsert", true);
        }
        return new Document("update", command.collection()).append("updates", List.of(spec));
    }

    private List<Document> runRead(MongoDatabase database, MongoCommand command, int maxRows,
                                   Duration timeout) {
        var collection = database.getCollection(command.collection());
        long maxTimeMs = Math.max(1, timeout.toMillis());
        int fetchLimit = command.limit() != null
                ? Math.min(command.limit(), maxRows + 1)
                : maxRows + 1;
        return switch (command.operation()) {
            case FIND -> runFind(collection, command, fetchLimit, maxTimeMs);
            case AGGREGATE -> drain(collection.aggregate(command.pipeline())
                    .maxTime(maxTimeMs, TimeUnit.MILLISECONDS), maxRows + 1);
            case COUNT_DOCUMENTS -> List.of(new Document("count",
                    collection.countDocuments(filterOrEmpty(command.filter()))));
            case DISTINCT -> distinct(database, command, maxRows + 1);
            default -> throw new IllegalStateException(
                    "Non-read operation routed to runRead: " + command.operation());
        };
    }

    private List<Document> runFind(MongoCollection<Document> collection, MongoCommand command,
                                   int fetchLimit, long maxTimeMs) {
        FindIterable<Document> find = collection.find(filterOrEmpty(command.filter()))
                .maxTime(maxTimeMs, TimeUnit.MILLISECONDS)
                .limit(fetchLimit);
        if (command.projection() != null) {
            find = find.projection(command.projection());
        }
        if (command.sort() != null) {
            find = find.sort(command.sort());
        }
        if (command.skip() != null) {
            find = find.skip(command.skip());
        }
        return drain(find, fetchLimit);
    }

    private List<Document> distinct(MongoDatabase database, MongoCommand command, int cap) {
        // Run as a command so the driver returns already-decoded native values (a typed
        // distinct(..., Object.class) has no codec for the heterogeneous result element type).
        var response = database.runCommand(new Document("distinct", command.collection())
                .append("key", command.distinctKey())
                .append("query", filterOrEmpty(command.filter())));
        var out = new ArrayList<Document>();
        for (var value : response.getList("values", Object.class, List.of())) {
            if (out.size() >= cap) {
                break;
            }
            // Named after the key, so a mask on that field finds the values.
            out.add(new Document(command.distinctKey(), value));
        }
        return out;
    }

    private long runWrite(MongoDatabase database, MongoCommand command) {
        var collection = database.getCollection(command.collection());
        return switch (command.operation()) {
            case INSERT_ONE -> {
                collection.insertOne(command.documents().get(0));
                yield 1;
            }
            case INSERT_MANY -> {
                collection.insertMany(command.documents(),
                        new InsertManyOptions().ordered(command.isOrdered()));
                yield command.documents().size();
            }
            case UPDATE_ONE -> affected(collection.updateOne(command.filter(), command.update(),
                    new UpdateOptions().upsert(command.isUpsert())));
            case UPDATE_MANY -> affected(collection.updateMany(command.filter(), command.update(),
                    new UpdateOptions().upsert(command.isUpsert())));
            case REPLACE_ONE -> affected(collection.replaceOne(command.filter(), command.update(),
                    new ReplaceOptions().upsert(command.isUpsert())));
            case FIND_ONE_AND_UPDATE -> findOneAndUpdate(collection, command) != null ? 1 : 0;
            case DELETE_ONE -> collection.deleteOne(command.filter()).getDeletedCount();
            case DELETE_MANY -> collection.deleteMany(command.filter()).getDeletedCount();
            case CREATE_COLLECTION -> {
                database.createCollection(command.collection());
                yield 0;
            }
            case CREATE_INDEX -> {
                createIndex(collection, command);
                yield 0;
            }
            case DROP_COLLECTION -> {
                collection.drop();
                yield 0;
            }
            case DROP_INDEX -> {
                collection.dropIndex(indexName(command));
                yield 0;
            }
            default -> throw new IllegalStateException(
                    "Read operation routed to runWrite: " + command.operation());
        };
    }

    /** Matched documents, plus the one an upsert inserted when nothing matched. */
    private static long affected(UpdateResult result) {
        return result.getMatchedCount() + (result.getUpsertedId() != null ? 1 : 0);
    }

    private static Document findOneAndUpdate(MongoCollection<Document> collection,
                                             MongoCommand command) {
        // An upsert that inserts has no "before" document, so ask for the one it wrote.
        var options = new FindOneAndUpdateOptions().upsert(command.isUpsert())
                .returnDocument(command.isUpsert() ? ReturnDocument.AFTER : ReturnDocument.BEFORE);
        return collection.findOneAndUpdate(command.filter(), command.update(), options);
    }

    // ---- batches and transactions -----------------------------------------------------------

    private QueryExecutionResult executeBatch(MongoBatch parsed, QueryExecutionRequest request,
                                              DatasourceConnectionDescriptor descriptor,
                                              Duration timeout, Instant start) {
        // Every operation is rewritten before the first one runs.
        var applied = rowSecurityApplier.applyAll(parsed, request.rowSecurityPredicates());
        var batch = applied.batch();
        long affected;
        try {
            if (batch.transactional()) {
                var connection = clientManager.connect(descriptor);
                affected = runTransaction(connection.client(), connection.database(), batch);
            } else {
                affected = runBatch(clientManager.database(descriptor, false), batch);
            }
        } catch (MongoException ex) {
            throw exceptionTranslator.translate(ex, timeout);
        }
        return new UpdateExecutionResult(affected, durationSince(start),
                applied.appliedPolicyIds());
    }

    /**
     * Run the steps in order with no rollback. An ordered step stops at its first failure; an
     * unordered step attempts every operation. Either way a failed step ends the batch, and the
     * exception says which operations failed and how many stay applied.
     */
    private long runBatch(MongoDatabase database, MongoBatch batch) {
        int total = batch.operations().size();
        int number = 0;
        int completed = 0;
        long affected = 0;
        for (var step : batch.steps()) {
            var failedOperations = new ArrayList<Integer>();
            var causes = new ArrayList<RuntimeException>();
            long partlyWritten = 0;
            for (var command : step.operations()) {
                number++;
                try {
                    affected += write(database, null, command);
                    completed++;
                } catch (MongoException | BSONException | IllegalArgumentException ex) {
                    // Also the driver's client-side refusals: escaping here would report the
                    // failure without the operations that already ran.
                    failedOperations.add(number);
                    causes.add(ex);
                    partlyWritten += writtenBeforeFailing(ex);
                    if (step.ordered()) {
                        break;
                    }
                }
            }
            if (!failedOperations.isEmpty()) {
                throw exceptionTranslator.batchFailed(failedOperations, total, completed,
                        partlyWritten, causes);
            }
        }
        return affected;
    }

    /**
     * Run every operation in one multi-document transaction. Start, commit and abort are explicit:
     * the driver's {@code withTransaction} helper retries for up to two minutes, far past the
     * query timeout, so a failure here aborts once and reports.
     */
    private long runTransaction(MongoClient client, MongoDatabase database, MongoBatch batch) {
        requireTransactionSupport(database);
        var operations = batch.operations();
        try (var session = client.startSession()) {
            session.startTransaction();
            long affected = 0;
            int number = 0;
            try {
                for (var command : operations) {
                    number++;
                    affected += write(database, session, command);
                }
            } catch (MongoException | BSONException | IllegalArgumentException ex) {
                abortQuietly(session);
                throw exceptionTranslator.transactionFailed(number, operations.size(), ex);
            }
            try {
                session.commitTransaction();
            } catch (MongoException ex) {
                // Nothing to abort: once a commit has been sent the driver refuses an abort.
                throw ex.hasErrorLabel(MongoException.UNKNOWN_TRANSACTION_COMMIT_RESULT_LABEL)
                        ? exceptionTranslator.transactionCommitUnknown(ex)
                        : exceptionTranslator.transactionCommitFailed(ex);
            }
            return affected;
        }
    }

    /**
     * Transactions need a replica set or a sharded cluster. Asking the server which it is refuses
     * a standalone deployment before any write, instead of recognising it from an error message.
     */
    private void requireTransactionSupport(MongoDatabase database) {
        var hello = handshake(database);
        boolean replicaSet = hello.get("setName") != null;
        boolean sharded = "isdbgrid".equals(hello.get("msg"));
        if (!replicaSet && !sharded) {
            throw exceptionTranslator.transactionsUnsupported();
        }
    }

    private static Document handshake(MongoDatabase database) {
        try {
            return database.runCommand(new Document("hello", 1));
        } catch (MongoCommandException ex) {
            // Servers older than 4.4.2 only know the legacy name.
            return database.runCommand(new Document("isMaster", 1));
        }
    }

    private static void abortQuietly(ClientSession session) {
        try {
            session.abortTransaction();
        } catch (MongoException | IllegalStateException ignored) {
            // The original failure is what the caller reports; an abort that cannot be sent leaves
            // the transaction to expire on the server.
        }
    }

    /** One batch operation, in or outside a session. Returns the documents it touched. */
    private static long write(MongoDatabase database, ClientSession session,
                              MongoCommand command) {
        var collection = database.getCollection(command.collection());
        var models = writeModels(command);
        var options = new BulkWriteOptions().ordered(command.isOrdered());
        var result = session == null
                ? collection.bulkWrite(models, options)
                : collection.bulkWrite(session, models, options);
        return touched(result);
    }

    /**
     * What a failed operation is known to have written before it stopped. An {@code insertMany}
     * that hits a duplicate key keeps the documents it inserted first; the server reports them on
     * the exception. Any other failure reports nothing, which is "none known", not "none".
     */
    private static long writtenBeforeFailing(RuntimeException ex) {
        return ex instanceof MongoBulkWriteException bulk ? touched(bulk.getWriteResult()) : 0;
    }

    private static long touched(BulkWriteResult result) {
        if (!result.wasAcknowledged()) {
            // An unacknowledged write (w: 0) carries no counts at all.
            return 0;
        }
        return (long) result.getInsertedCount() + result.getMatchedCount()
                + result.getUpserts().size() + result.getDeletedCount();
    }

    private static List<WriteModel<Document>> writeModels(MongoCommand command) {
        var filter = command.filter();
        var upsert = command.isUpsert();
        return switch (command.operation()) {
            case INSERT_ONE, INSERT_MANY -> command.documents().stream()
                    .<WriteModel<Document>>map(InsertOneModel::new)
                    .toList();
            case UPDATE_ONE -> List.of(new UpdateOneModel<>(filter, command.update(),
                    new UpdateOptions().upsert(upsert)));
            case UPDATE_MANY -> List.of(new UpdateManyModel<>(filter, command.update(),
                    new UpdateOptions().upsert(upsert)));
            case REPLACE_ONE -> List.of(new ReplaceOneModel<>(filter, command.update(),
                    new ReplaceOptions().upsert(upsert)));
            case DELETE_ONE -> List.of(new DeleteOneModel<>(filter));
            case DELETE_MANY -> List.of(new DeleteManyModel<>(filter));
            default -> throw new IllegalStateException(
                    "Not a batch operation: " + command.operation());
        };
    }

    private static void createIndex(MongoCollection<Document> collection, MongoCommand command) {
        if (command.options() != null && command.options().get("name") instanceof String name
                && !name.isBlank()) {
            collection.createIndex(command.indexKeys(), new IndexOptions().name(name));
        } else {
            collection.createIndex(command.indexKeys());
        }
    }

    private static String indexName(MongoCommand command) {
        if (command.options() != null && command.options().get("name") instanceof String name) {
            return name;
        }
        throw new IllegalStateException("dropIndex requires an index name");
    }

    private static Document filterOrEmpty(Document filter) {
        return filter == null ? new Document() : filter;
    }

    private static List<Document> drain(MongoIterable<Document> iterable, int cap) {
        var out = new ArrayList<Document>();
        try (var cursor = iterable.iterator()) {
            while (cursor.hasNext() && out.size() < cap) {
                out.add(cursor.next());
            }
        }
        return out;
    }

    private Duration durationSince(Instant start) {
        return Duration.between(start, clock.instant());
    }
}
