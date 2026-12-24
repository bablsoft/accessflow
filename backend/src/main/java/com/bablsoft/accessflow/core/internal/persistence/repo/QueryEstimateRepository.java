package com.bablsoft.accessflow.core.internal.persistence.repo;

import com.bablsoft.accessflow.core.internal.persistence.entity.QueryEstimateEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface QueryEstimateRepository extends JpaRepository<QueryEstimateEntity, UUID> {

    Optional<QueryEstimateEntity> findByQueryRequestId(UUID queryRequestId);

    /**
     * Serializes the inserts of one query's estimate until the transaction ends. An advisory lock, not
     * a lock on the query row: a caller's suspended transaction may already hold that one.
     */
    @Query(value = "SELECT 1 FROM (SELECT pg_advisory_xact_lock(:key)) AS l", nativeQuery = true)
    Integer lockInsert(@Param("key") long key);
}
