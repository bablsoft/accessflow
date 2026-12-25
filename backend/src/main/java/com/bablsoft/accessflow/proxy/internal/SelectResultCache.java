package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.ResultColumn;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Redis-backed opt-in SELECT result cache (AF-457). Values are the <em>final post-mask</em>
 * results, keyed by a SHA-256 over the RLS-rewritten SQL, its bind values, the restricted-column
 * and mask directives, and the effective row cap — so two principals with different security
 * scopes can never share an entry.
 *
 * <p>Every cached value key is indexed in one Redis SET per referenced table
 * ({@code accessflow:proxy:resultcache:idx:{datasourceId}:{table}}) plus a per-datasource
 * {@code __all__} set, giving deterministic, cluster-safe write-invalidation without {@code SCAN}.
 * A table is indexed, and invalidated, under its name as written and under its bare last segment,
 * so {@code public.customers} and {@code customers} always meet — at the cost of also dropping a
 * same-named table of another schema.
 *
 * <p>All Redis failures are swallowed with a WARN — cache degradation must never fail a query.
 * Cached rows round-trip through JSON, so on a hit values carry JSON-natural types (numbers,
 * strings, booleans) — identical to what API clients already receive, since results are only ever
 * serialized to JSON downstream.
 */
@Component
class SelectResultCache {

    private static final Logger log = LoggerFactory.getLogger(SelectResultCache.class);

    static final String VALUE_PREFIX = "accessflow:proxy:resultcache:";
    static final String INDEX_PREFIX = "accessflow:proxy:resultcache:idx:";
    static final String ALL_TABLES = "__all__";
    /**
     * Part of every key. Entries hold post-mask rows, so a change to how a statement's columns are
     * masked must not be answered from an entry masked the old way: bump it with such a change.
     */
    private static final String MASKING_VERSION = "|masking-2";
    /** Index sets outlive their members slightly so invalidation never misses a live entry. */
    private static final Duration INDEX_TTL_SLACK = Duration.ofSeconds(60);

    private final StringRedisTemplate redisTemplate;
    private final ProxyCacheProperties properties;
    private final JsonMapper mapper = JsonMapper.builder().build();

    SelectResultCache(StringRedisTemplate redisTemplate, ProxyCacheProperties properties) {
        this.redisTemplate = redisTemplate;
        this.properties = properties;
    }

    /** JSON form of a cached result — {@code duration} is deliberately not cached. */
    record CachedSelectResult(
            List<ResultColumn> columns,
            List<List<Object>> rows,
            long rowCount,
            boolean truncated,
            String truncatedReason,
            Set<UUID> appliedMaskingPolicyIds,
            Set<UUID> appliedRowSecurityPolicyIds) {
    }

    /** Whether caching applies for this datasource (global kill-switch AND per-datasource opt-in). */
    boolean enabledFor(DatasourceConnectionDescriptor descriptor) {
        return properties.enabled() && descriptor.resultCacheEnabled();
    }

    Duration ttlFor(DatasourceConnectionDescriptor descriptor) {
        return descriptor.resultCacheTtlSeconds() != null
                ? Duration.ofSeconds(descriptor.resultCacheTtlSeconds())
                : properties.defaultTtl();
    }

    Optional<SelectExecutionResult> get(UUID datasourceId, String cacheKey, Duration duration) {
        try {
            var json = redisTemplate.opsForValue().get(valueKey(datasourceId, cacheKey));
            if (json == null) {
                return Optional.empty();
            }
            var cached = mapper.readValue(json, CachedSelectResult.class);
            return Optional.of(new SelectExecutionResult(cached.columns(), cached.rows(),
                    cached.rowCount(), cached.truncated(), duration,
                    cached.appliedMaskingPolicyIds(), cached.appliedRowSecurityPolicyIds(),
                    cached.truncatedReason()));
        } catch (RuntimeException ex) {
            log.warn("Result-cache read failed for datasource {}: {}", datasourceId,
                    ex.getMessage());
            return Optional.empty();
        }
    }

    void put(UUID datasourceId, String cacheKey, Set<String> referencedTables, Duration ttl,
             SelectExecutionResult result) {
        try {
            var cached = new CachedSelectResult(result.columns(), result.rows(), result.rowCount(),
                    result.truncated(), result.truncatedReason(), result.appliedMaskingPolicyIds(),
                    result.appliedRowSecurityPolicyIds());
            String json = mapper.writeValueAsString(cached);
            if (json.getBytes(StandardCharsets.UTF_8).length > properties.maxEntryBytes()) {
                log.debug("Result-cache entry for datasource {} exceeds max-entry-bytes; skipped",
                        datasourceId);
                return;
            }
            String key = valueKey(datasourceId, cacheKey);
            redisTemplate.opsForValue().set(key, json, ttl);
            Duration indexTtl = ttl.plus(INDEX_TTL_SLACK);
            for (String name : indexNames(referencedTables)) {
                indexInto(indexKey(datasourceId, name), key, indexTtl);
            }
            indexInto(indexKey(datasourceId, ALL_TABLES), key, indexTtl);
        } catch (RuntimeException ex) {
            log.warn("Result-cache write failed for datasource {}: {}", datasourceId,
                    ex.getMessage());
        }
    }

    /**
     * Drops every cached entry that referenced one of {@code tables}. An empty table set means
     * "tables unknown" and fails safe by purging the whole datasource cache.
     */
    void invalidateTables(UUID datasourceId, Set<String> tables) {
        if (tables.isEmpty()) {
            invalidateAll(datasourceId);
            return;
        }
        try {
            for (String name : indexNames(tables)) {
                dropIndexedEntries(indexKey(datasourceId, name));
            }
        } catch (RuntimeException ex) {
            log.warn("Result-cache invalidation failed for datasource {}: {}", datasourceId,
                    ex.getMessage());
        }
    }

    void invalidateAll(UUID datasourceId) {
        try {
            dropIndexedEntries(indexKey(datasourceId, ALL_TABLES));
        } catch (RuntimeException ex) {
            log.warn("Result-cache purge failed for datasource {}: {}", datasourceId,
                    ex.getMessage());
        }
    }

    /** Each table as written (lower-cased) and its bare last segment. */
    private static Set<String> indexNames(Set<String> tables) {
        var names = new LinkedHashSet<String>();
        for (String table : tables) {
            var name = table.toLowerCase(Locale.ROOT);
            names.add(name);
            names.add(name.substring(name.lastIndexOf('.') + 1));
        }
        return names;
    }

    private void indexInto(String indexKey, String valueKey, Duration indexTtl) {
        redisTemplate.opsForSet().add(indexKey, valueKey);
        redisTemplate.expire(indexKey, indexTtl);
    }

    private void dropIndexedEntries(String indexKey) {
        var members = redisTemplate.opsForSet().members(indexKey);
        if (members != null && !members.isEmpty()) {
            redisTemplate.delete(members);
        }
        redisTemplate.delete(indexKey);
    }

    private static String valueKey(UUID datasourceId, String cacheKey) {
        return VALUE_PREFIX + datasourceId + ":" + cacheKey;
    }

    private static String indexKey(UUID datasourceId, String table) {
        return INDEX_PREFIX + datasourceId + ":" + table;
    }

    /**
     * Deterministic digest over every security-relevant execution input. Bind values are rendered
     * as {@code class|toString}; directive lists are sorted so ordering differences don't fragment
     * the cache.
     */
    static String cacheKey(String rewrittenSql, List<Object> binds, List<String> restrictedColumns,
                           List<ColumnMaskDirective> columnMasks, int effectiveMaxRows) {
        var canonical = new StringBuilder(rewrittenSql).append(' ');
        for (Object bind : binds) {
            canonical.append(bind == null ? "null" : bind.getClass().getName() + "|" + bind)
                    .append(' ');
        }
        restrictedColumns.stream().sorted()
                .forEach(column -> canonical.append(column).append(' '));
        columnMasks.stream()
                .map(mask -> mask.columnRef() + "|" + mask.strategy() + "|"
                        + new java.util.TreeMap<>(mask.params()) + "|" + mask.policyId())
                .sorted()
                .forEach(mask -> canonical.append(mask).append(' '));
        canonical.append(effectiveMaxRows).append(MASKING_VERSION);
        return sha256Hex(canonical.toString());
    }

    private static String sha256Hex(String input) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
