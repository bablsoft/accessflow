package com.bablsoft.accessflow.changeledger.internal.persistence.repo;

import com.bablsoft.accessflow.changeledger.api.DataChangeEntryState;
import com.bablsoft.accessflow.changeledger.api.RecordedValuesTable;
import com.bablsoft.accessflow.changeledger.internal.persistence.entity.DataChangeEntryEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DataChangeEntryRepository extends JpaRepository<DataChangeEntryEntity, UUID> {

    String SUMMARY = """
            select new com.bablsoft.accessflow.changeledger.api.RecordedValuesTable(
                e.tableName, count(e), sum(e.rowCount), min(e.capturedAt), max(e.capturedAt))
            from DataChangeEntryEntity e
            """;

    /** An unrecorded statement has no after state and never had values. */
    String HOLDS_VALUES = """
            where e.organizationId = :organizationId
              and e.datasourceId = :datasourceId
              and e.afterState is not null
              and e.purgedAt is null
            """;

    /** Shared by the preview and the purge, so that they cannot mean different entries. */
    String FILTER = HOLDS_VALUES + """
              and (:everyTable = true or e.tableName in :tables)
              and e.capturedAt >= :from
              and e.capturedAt <= :to
              and (:everyQuery = true or e.queryRequestId = :queryRequestId)
            """;

    String PER_TABLE = """
            group by e.tableName
            order by e.tableName
            """;

    List<DataChangeEntryEntity> findByQueryRequestIdAndOrganizationIdOrderByCapturedAtAscStatementIndexAscIdAsc(
            UUID queryRequestId, UUID organizationId);

    Optional<DataChangeEntryEntity> findByIdAndQueryRequestIdAndOrganizationId(
            UUID id, UUID queryRequestId, UUID organizationId);

    // Bulk statements throughout; the database deletes the row chunks of a deleted entry.

    @Modifying
    @Query("""
            update DataChangeEntryEntity e
            set e.state = :state
            where e.changeSetId = :changeSetId
            """)
    int updateState(@Param("changeSetId") UUID changeSetId, @Param("state") DataChangeEntryState state);

    @Modifying
    @Query("""
            delete from DataChangeEntryEntity e
            where e.changeSetId = :changeSetId
              and e.state = :state
            """)
    int deleteInState(@Param("changeSetId") UUID changeSetId, @Param("state") DataChangeEntryState state);

    @Modifying
    @Transactional
    @Query("delete from DataChangeEntryEntity e where e.expiresAt < :now")
    int deleteExpired(@Param("now") Instant now);

    @Query(SUMMARY + FILTER + PER_TABLE)
    List<RecordedValuesTable> summarizeValues(@Param("organizationId") UUID organizationId,
                                              @Param("datasourceId") UUID datasourceId,
                                              @Param("everyTable") boolean everyTable,
                                              @Param("tables") List<String> tables,
                                              @Param("from") Instant from, @Param("to") Instant to,
                                              @Param("everyQuery") boolean everyQuery,
                                              @Param("queryRequestId") UUID queryRequestId);

    @Query(SUMMARY + HOLDS_VALUES + PER_TABLE)
    List<RecordedValuesTable> summarizeAllValues(@Param("organizationId") UUID organizationId,
                                                 @Param("datasourceId") UUID datasourceId);

    /** The entries one purge marked. */
    @Query(SUMMARY + """
            where e.datasourceId = :datasourceId
              and e.purgedAt = :purgedAt
              and e.purgedBy = :purgedBy
            """ + PER_TABLE)
    List<RecordedValuesTable> summarizePurged(@Param("datasourceId") UUID datasourceId,
                                              @Param("purgedAt") Instant purgedAt,
                                              @Param("purgedBy") UUID purgedBy);

    @Modifying
    @Query("update DataChangeEntryEntity e set e.purgedAt = :purgedAt, e.purgedBy = :purgedBy " + FILTER)
    int markPurged(@Param("organizationId") UUID organizationId,
                   @Param("datasourceId") UUID datasourceId,
                   @Param("everyTable") boolean everyTable, @Param("tables") List<String> tables,
                   @Param("from") Instant from, @Param("to") Instant to,
                   @Param("everyQuery") boolean everyQuery,
                   @Param("queryRequestId") UUID queryRequestId,
                   @Param("purgedAt") Instant purgedAt, @Param("purgedBy") UUID purgedBy);
}
