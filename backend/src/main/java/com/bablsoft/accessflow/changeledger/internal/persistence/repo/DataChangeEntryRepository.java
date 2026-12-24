package com.bablsoft.accessflow.changeledger.internal.persistence.repo;

import com.bablsoft.accessflow.changeledger.api.DataChangeEntryState;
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
}
