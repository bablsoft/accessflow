package com.bablsoft.accessflow.engine.mongodb;

import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionTimeoutException;
import com.mongodb.MongoBulkWriteException;
import com.mongodb.MongoException;
import com.mongodb.MongoExecutionTimeoutException;
import com.mongodb.MongoTimeoutException;
import com.mongodb.ServerAddress;
import com.mongodb.bulk.BulkWriteError;
import com.mongodb.bulk.BulkWriteResult;
import org.bson.BsonDocument;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class MongoExceptionTranslatorTest {

    private final MongoExceptionTranslator translator = new MongoExceptionTranslator(
            TestMessages.of(Map.of(
                    "error.query_execution_timeout", "timed out",
                    "error.query_execution_failed", "failed")));

    @Test
    void translatesExecutionTimeout() {
        var result = translator.translate(new MongoExecutionTimeoutException(50, "slow"),
                Duration.ofSeconds(30));
        assertThat(result).isInstanceOf(QueryExecutionTimeoutException.class);
        assertThat(((QueryExecutionTimeoutException) result).timeout()).isEqualTo(Duration.ofSeconds(30));
    }

    @Test
    void translatesServerSelectionTimeout() {
        var result = translator.translate(new MongoTimeoutException("no server"),
                Duration.ofSeconds(5));
        assertThat(result).isInstanceOf(QueryExecutionTimeoutException.class);
    }

    @Test
    void translatesGenericMongoExceptionAsFailedWithDetail() {
        var result = translator.translate(new MongoException("duplicate key"),
                Duration.ofSeconds(30));
        assertThat(result).isInstanceOf(QueryExecutionFailedException.class);
        assertThat(((QueryExecutionFailedException) result).detail()).isEqualTo("duplicate key");
    }

    // ---- batches and transactions (#1264) ----

    private final MongoExceptionTranslator batchTranslator = new MongoExceptionTranslator(
            TestMessages.of(Map.of(
                    "error.mongo.batch_failed", "failed at {0} of {1}, {2} completed, {3} partly",
                    "error.mongo.transaction_commit_unknown", "commit outcome unknown",
                    "error.mongo.transaction_failed", "operation {0} of {1} failed, rolled back",
                    "error.mongo.transaction_commit_failed", "commit failed",
                    "error.mongo.transactions_unsupported", "no transactions here")));

    private static MongoBulkWriteException duplicateKey(String message) {
        var error = new BulkWriteError(11000, message, new BsonDocument(), 0);
        return new MongoBulkWriteException(BulkWriteResult.unacknowledged(), List.of(error), null,
                new ServerAddress("localhost"), Set.of());
    }

    @Test
    void batchFailureNamesTheOperationInTheMessageAndAddsDriverTextToTheDetail() {
        var cause = duplicateKey("E11000 duplicate key");
        var result = batchTranslator.batchFailed(List.of(2), 3, 1, 4, List.of(cause));

        // Request groups and the HTTP error body read only the message, so the partial-apply fact
        // has to live there — without the driver text.
        assertThat(result.getMessage()).isEqualTo("failed at 2 of 3, 1 completed, 4 partly");
        assertThat(result.detail()).startsWith("failed at 2 of 3, 1 completed, 4 partly\n#2: ")
                .contains("E11000 duplicate key");
        assertThat(result.vendorCode()).isEqualTo(11000);
        assertThat(result.getCause()).isSameAs(cause);
    }

    @Test
    void anUnorderedBatchFailureListsEveryFailedOperation() {
        var first = new MongoException(7, "first failure");
        var second = new MongoException(8, "second failure");
        var result = batchTranslator.batchFailed(List.of(2, 5), 6, 4, 0, List.of(first, second));

        assertThat(result.getMessage()).isEqualTo("failed at 2, 5 of 6, 4 completed, 0 partly");
        assertThat(result.detail()).contains("#2: first failure", "#5: second failure");
        assertThat(result.vendorCode()).isEqualTo(7);
        assertThat(result.getCause()).isSameAs(first);
    }

    @Test
    void aTimeoutInsideABatchIsStillReportedAsAPartialFailure() {
        var timeout = new MongoExecutionTimeoutException(50, "operation exceeded time limit");
        var result = batchTranslator.batchFailed(List.of(3), 4, 2, 0, List.of(timeout));
        assertThat(result).isInstanceOf(QueryExecutionFailedException.class);
        assertThat(result.getMessage()).isEqualTo("failed at 3 of 4, 2 completed, 0 partly");
    }

    @Test
    void aDriverSideFailureHasNoServerCode() {
        var refused = new IllegalArgumentException("invalid document");
        var result = batchTranslator.batchFailed(List.of(1), 2, 0, 0, List.of(refused));
        assertThat(result.vendorCode()).isZero();
        assertThat(result.detail()).contains("#1: invalid document");
        assertThat(batchTranslator.transactionFailed(1, 2, refused).vendorCode()).isZero();
    }

    @Test
    void anUnknownCommitOutcomeIsReportedAsUnknown() {
        var result = batchTranslator.transactionCommitUnknown(new MongoException(89, "timed out"));
        assertThat(result.getMessage()).isEqualTo("commit outcome unknown");
        assertThat(result.detail()).isEqualTo("commit outcome unknown\ntimed out");
        assertThat(result.vendorCode()).isEqualTo(89);
    }

    @Test
    void transactionFailureSaysNothingWasApplied() {
        var cause = duplicateKey("E11000 duplicate key");
        var result = batchTranslator.transactionFailed(2, 3, cause);
        assertThat(result.getMessage()).isEqualTo("operation 2 of 3 failed, rolled back");
        assertThat(result.detail()).startsWith("operation 2 of 3 failed, rolled back\n")
                .contains("E11000 duplicate key");
        assertThat(result.vendorCode()).isEqualTo(11000);
    }

    @Test
    void transactionCommitFailureKeepsTheDriverText() {
        var result = batchTranslator.transactionCommitFailed(new MongoException(251, "aborted"));
        assertThat(result.getMessage()).isEqualTo("commit failed");
        assertThat(result.detail()).isEqualTo("commit failed\naborted");
        assertThat(result.vendorCode()).isEqualTo(251);
    }

    @Test
    void transactionsUnsupportedHasNoDriverCause() {
        var result = batchTranslator.transactionsUnsupported();
        assertThat(result.getMessage()).isEqualTo("no transactions here");
        assertThat(result.detail()).isEqualTo("no transactions here");
        assertThat(result.getCause()).isNull();
    }

    @Test
    void aSingleStatementBulkFailureReportsTheWriteErrorCode() {
        var result = translator.translate(duplicateKey("E11000 duplicate key"),
                Duration.ofSeconds(30));
        assertThat(((QueryExecutionFailedException) result).vendorCode()).isEqualTo(11000);
    }
}
