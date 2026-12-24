package com.bablsoft.accessflow;

import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

/** Rows with equal creation times, and a walk over every page, for tests of a list's default order. */
public final class ListOrderTestSupport {

    private static final Instant SHARED = Instant.parse("2026-01-02T00:00:00Z");

    private ListOrderTestSupport() {
    }

    /**
     * Makes one row the newest, one the oldest and gives all others the same creation time. Returns
     * the keys newest first, then by key. The rows are written in the reverse of that order, so heap
     * order never passes for it.
     */
    public static List<UUID> shareCreationTime(JdbcTemplate jdbcTemplate, String table, String keyColumn,
                                               Collection<UUID> keys) {
        var expected = new ArrayList<>(keys);
        var newest = expected.removeLast();
        var oldest = expected.removeLast();
        sortByKey(expected);
        expected.addFirst(newest);
        expected.addLast(oldest);
        for (int i = expected.size() - 1; i >= 0; i--) {
            var createdAt = i == 0 ? SHARED.plusSeconds(60)
                    : i == expected.size() - 1 ? SHARED.minusSeconds(60) : SHARED;
            jdbcTemplate.update("UPDATE " + table + " SET created_at = ? WHERE " + keyColumn + " = ?",
                    Timestamp.from(createdAt), expected.get(i));
        }
        return expected;
    }

    /** PostgreSQL orders a uuid by its bytes, which is the order of its text form. */
    public static void sortByKey(List<UUID> keys) {
        keys.sort(Comparator.comparing(UUID::toString));
    }

    /** The keys of every row of the list, read two rows a page. */
    public static <T> List<UUID> readAllPages(Function<PageRequest, PageResponse<T>> list,
                                              Function<T, UUID> key) {
        var keys = new ArrayList<UUID>();
        int page = 0;
        int totalPages;
        do {
            var result = list.apply(PageRequest.of(page++, 2));
            result.content().forEach(row -> keys.add(key.apply(row)));
            totalPages = result.totalPages();
        } while (page < totalPages);
        return keys;
    }
}
