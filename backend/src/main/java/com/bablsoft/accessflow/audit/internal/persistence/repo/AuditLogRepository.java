package com.bablsoft.accessflow.audit.internal.persistence.repo;

import com.bablsoft.accessflow.audit.internal.persistence.entity.AuditLogEntity;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AuditLogRepository
        extends JpaRepository<AuditLogEntity, UUID>, JpaSpecificationExecutor<AuditLogEntity> {

    Optional<AuditLogEntity> findTopByOrganizationIdOrderByCreatedAtDescIdDesc(UUID organizationId);

    @Query("select distinct a.organizationId from AuditLogEntity a order by a.organizationId")
    List<UUID> findDistinctOrganizationIds();

    default List<AuditLogEntity> findForVerification(Specification<AuditLogEntity> spec) {
        return findAll(spec, Sort.by(Sort.Order.asc("createdAt"), Sort.Order.asc("id")));
    }

    /**
     * Whether row-level security is switched on for {@code audit_log}, whoever asks. Under it a
     * policy decides, statement by statement, which rows a reader is shown, and it can change the
     * reader's role while it runs, so the answer must not depend on the reader. The name resolves
     * as the entity's own {@code from audit_log} does; a table that is not found counts as on.
     */
    @Query(value = "select coalesce((select c.relrowsecurity from pg_catalog.pg_class c "
            + "where c.oid = pg_catalog.to_regclass('audit_log')), true)", nativeQuery = true)
    boolean isRowSecurityEnabled();

    /**
     * The relation this connection's bare {@code audit_log} resolves to, as the entity's own
     * {@code from audit_log} does, or null when there is none. Returned as a number and compared
     * outside the database, so that no operator has to be looked up here.
     */
    @Query(value = "select pg_catalog.to_regclass('audit_log')::pg_catalog.oid::pg_catalog.int8", nativeQuery = true)
    Long findReadRelationOid();

    /**
     * Rows for one organization strictly after the {@code (afterCreatedAt, afterId)} keyset,
     * oldest first — the audit-sink drain read (#628). Org-scoped so it rides
     * {@code idx_audit_log_org_created_id}; {@code Pageable} supplies the batch cap. The
     * {@code id} tiebreaker is load-bearing in both predicate and ordering: {@code created_at}
     * is not unique, so without it resuming from the last row of a full batch either loses the
     * rest of that instant or replays it forever (same shape as
     * {@link GrantUsageAuditRepository#findUsageEvents}).
     */
    @Query("select a from AuditLogEntity a "
            + "where a.organizationId = :orgId "
            + "and (a.createdAt > :afterCreatedAt "
            + "     or (a.createdAt = :afterCreatedAt and a.id > :afterId)) "
            + "order by a.createdAt asc, a.id asc")
    List<AuditLogEntity> findAfterKeyset(@Param("orgId") UUID orgId,
                                         @Param("afterCreatedAt") Instant afterCreatedAt,
                                         @Param("afterId") UUID afterId,
                                         Pageable pageable);

    /**
     * Capped backlog count behind a sink cursor: how many rows exist past the keyset, counting
     * at most the {@code Pageable} cap. Selecting only {@code id} keeps the read index-only.
     */
    @Query("select a.id from AuditLogEntity a "
            + "where a.organizationId = :orgId "
            + "and (a.createdAt > :afterCreatedAt "
            + "     or (a.createdAt = :afterCreatedAt and a.id > :afterId)) "
            + "order by a.createdAt asc, a.id asc")
    List<UUID> findIdsAfterKeyset(@Param("orgId") UUID orgId,
                                  @Param("afterCreatedAt") Instant afterCreatedAt,
                                  @Param("afterId") UUID afterId,
                                  Pageable pageable);
}
