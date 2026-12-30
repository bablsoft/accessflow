package com.bablsoft.accessflow;

import com.bablsoft.accessflow.core.api.ReviewNudgeTooSoonException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

import static org.awaitility.Awaitility.await;

/**
 * Two manual nudges of one request at the same moment (#1455). The row is held locked until both
 * callers have read it and wait for the lock, so a service that reuses what it read before waiting
 * fails every time, not only when the timing happens to be bad.
 */
public final class ConcurrentNudge {

    private ConcurrentNudge() {
    }

    /** @return {@code "sent"} or {@code "too_soon"} for each of the two calls */
    public static List<String> race(JdbcTemplate jdbc, PlatformTransactionManager transactionManager,
                                    String table, UUID id, Runnable nudge) {
        var calls = new TransactionTemplate(transactionManager).execute(status -> {
            jdbc.queryForList("SELECT id FROM " + table + " WHERE id = ? FOR UPDATE", id);
            var started = Stream.generate(() -> CompletableFuture.supplyAsync(() -> outcome(nudge),
                    task -> Thread.ofVirtual().start(task))).limit(2).toList();
            await().atMost(Duration.ofSeconds(20)).pollInSameThread().until(() -> waiting(jdbc) >= 2);
            return started;
        });
        return calls.stream().map(CompletableFuture::join).toList();
    }

    private static String outcome(Runnable nudge) {
        try {
            nudge.run();
            return "sent";
        } catch (ReviewNudgeTooSoonException ex) {
            return "too_soon";
        }
    }

    private static int waiting(JdbcTemplate jdbc) {
        return jdbc.queryForObject("SELECT count(*) FROM pg_locks WHERE NOT granted", Integer.class);
    }
}
