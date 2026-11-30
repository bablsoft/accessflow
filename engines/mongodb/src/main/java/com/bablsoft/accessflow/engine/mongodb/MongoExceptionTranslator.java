package com.bablsoft.accessflow.engine.mongodb;

import com.bablsoft.accessflow.core.api.EngineMessages;
import com.bablsoft.accessflow.core.api.QueryExecutionException;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionTimeoutException;
import com.mongodb.MongoBulkWriteException;
import com.mongodb.MongoException;
import com.mongodb.MongoExecutionTimeoutException;
import com.mongodb.MongoTimeoutException;

import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Translates native {@link MongoException}s into the proxy's engine-neutral execution exceptions —
 * mirroring the host's {@code SqlExceptionTranslator}. Operation/server-selection timeouts become
 * a {@link QueryExecutionTimeoutException}; everything else becomes a
 * {@link QueryExecutionFailedException} whose {@code detail} carries the verbatim driver message so
 * it surfaces on the query detail page (AF-408). Messages resolve through the host-provided
 * {@link EngineMessages}, which applies the calling thread's locale.
 *
 * <p>A batch or transaction failure is always a {@link QueryExecutionFailedException}, timeouts
 * included, and puts how much was applied in the exception <em>message</em>: request groups and the
 * HTTP error body read only the message, and losing that fact would hide writes that stayed applied.
 * The message claims only what is known: a failed operation's own partial writes are counted from
 * what the server reported, and a commit whose outcome is unknown is reported as unknown.
 */
class MongoExceptionTranslator {

    private final EngineMessages messages;

    MongoExceptionTranslator(EngineMessages messages) {
        this.messages = messages;
    }

    QueryExecutionException translate(MongoException ex, Duration timeout) {
        if (ex instanceof MongoExecutionTimeoutException || ex instanceof MongoTimeoutException) {
            return new QueryExecutionTimeoutException(
                    messages.get("error.query_execution_timeout", timeout.toSeconds()),
                    timeout, ex);
        }
        return new QueryExecutionFailedException(
                messages.get("error.query_execution_failed"),
                ex.getMessage(), null, codeOf(ex), ex);
    }

    /**
     * A batch outside a transaction failed. {@code failedOperations} are 1-based positions in the
     * submission; {@code completed} operations ran in full, and the failed ones are known to have
     * written {@code partlyWritten} documents before they stopped. All of it stays applied.
     */
    QueryExecutionFailedException batchFailed(List<Integer> failedOperations, int total,
                                              int completed, long partlyWritten,
                                              List<RuntimeException> causes) {
        var numbers = failedOperations.stream().map(String::valueOf)
                .collect(Collectors.joining(", "));
        var summary = messages.get("error.mongo.batch_failed", numbers, total, completed,
                partlyWritten);
        var driverText = new StringBuilder();
        for (int i = 0; i < causes.size(); i++) {
            driverText.append('\n').append('#').append(failedOperations.get(i)).append(": ")
                    .append(causes.get(i).getMessage());
        }
        return new QueryExecutionFailedException(summary, summary + driverText, null,
                codeOf(causes.get(0)), causes.get(0));
    }

    /** An operation inside a transaction failed; the transaction was aborted. */
    QueryExecutionFailedException transactionFailed(int operation, int total,
                                                    RuntimeException ex) {
        var summary = messages.get("error.mongo.transaction_failed", operation, total);
        return new QueryExecutionFailedException(summary, summary + '\n' + ex.getMessage(), null,
                codeOf(ex), ex);
    }

    /** The server refused the commit, so the transaction did not take effect. */
    QueryExecutionFailedException transactionCommitFailed(MongoException ex) {
        var summary = messages.get("error.mongo.transaction_commit_failed");
        return new QueryExecutionFailedException(summary, summary + '\n' + ex.getMessage(), null,
                codeOf(ex), ex);
    }

    /**
     * The commit was sent but its result never arrived, so the transaction may or may not have
     * taken effect. Reporting this as a plain failure would invite a re-run of a batch that in
     * fact committed.
     */
    QueryExecutionFailedException transactionCommitUnknown(MongoException ex) {
        var summary = messages.get("error.mongo.transaction_commit_unknown");
        return new QueryExecutionFailedException(summary, summary + '\n' + ex.getMessage(), null,
                codeOf(ex), ex);
    }

    /** The deployment (a standalone server) cannot run multi-document transactions. */
    QueryExecutionFailedException transactionsUnsupported() {
        var summary = messages.get("error.mongo.transactions_unsupported");
        return new QueryExecutionFailedException(summary, summary, null, 0, null);
    }

    /** A bulk write carries its server code on the write error, not on the exception itself. */
    private static int codeOf(RuntimeException ex) {
        if (ex instanceof MongoBulkWriteException bulk && !bulk.getWriteErrors().isEmpty()) {
            return bulk.getWriteErrors().get(0).getCode();
        }
        return ex instanceof MongoException mongo ? mongo.getCode() : 0;
    }
}
