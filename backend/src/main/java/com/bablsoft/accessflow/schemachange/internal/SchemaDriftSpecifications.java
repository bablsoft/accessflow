package com.bablsoft.accessflow.schemachange.internal;

import com.bablsoft.accessflow.schemachange.api.SchemaDriftFindingListFilter;
import com.bablsoft.accessflow.schemachange.api.SchemaDriftScanListFilter;
import com.bablsoft.accessflow.schemachange.internal.persistence.entity.SchemaDriftFindingEntity;
import com.bablsoft.accessflow.schemachange.internal.persistence.entity.SchemaDriftScanEntity;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;

import java.util.ArrayList;
import java.util.Set;
import java.util.UUID;

/**
 * Listing filters for drift scans and findings (#881). Each optional predicate is added only when
 * its filter field is set — a JPQL {@code (:status is null or f.status = :status)} against a PG enum
 * column fails at runtime with "could not determine data type of parameter", and this is the shape
 * that sidesteps it.
 */
final class SchemaDriftSpecifications {

    private SchemaDriftSpecifications() {
    }

    static Specification<SchemaDriftScanEntity> scans(UUID organizationId, SchemaDriftScanListFilter filter) {
        return (root, cq, cb) -> {
            cq.orderBy(cb.desc(root.get("startedAt")), cb.asc(root.get("id")));
            var predicates = new ArrayList<Predicate>();
            predicates.add(cb.equal(root.get("organizationId"), organizationId));
            if (filter != null && filter.pipelineId() != null) {
                predicates.add(cb.equal(root.get("pipelineId"), filter.pipelineId()));
            }
            if (filter != null && filter.environmentId() != null) {
                predicates.add(cb.equal(root.get("environmentId"), filter.environmentId()));
            }
            if (filter != null && filter.datasourceIds() != null) {
                predicates.add(inDatasources(cb, root.get("datasourceId"), filter.datasourceIds()));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    static Specification<SchemaDriftFindingEntity> findings(UUID organizationId,
                                                            SchemaDriftFindingListFilter filter) {
        return (root, cq, cb) -> {
            cq.orderBy(cb.desc(root.get("lastSeenAt")), cb.asc(root.get("id")));
            var predicates = new ArrayList<Predicate>();
            predicates.add(cb.equal(root.get("organizationId"), organizationId));
            if (filter != null && filter.environmentId() != null) {
                predicates.add(cb.equal(root.get("environmentId"), filter.environmentId()));
            }
            if (filter != null && filter.status() != null) {
                predicates.add(cb.equal(root.get("status"), filter.status()));
            }
            Join<SchemaDriftFindingEntity, SchemaDriftScanEntity> scan = null;
            if (filter != null && filter.pipelineId() != null) {
                // Joined through the owning scan rather than resolved through deploygov: findings
                // outlive the environments they name (bare UUID, no FK), and the join keeps them
                // visible after an environment is deleted.
                scan = root.join("scan");
                predicates.add(cb.equal(scan.get("pipelineId"), filter.pipelineId()));
            }
            if (filter != null && filter.datasourceIds() != null) {
                // The datasource the finding was last observed on, which is what its values describe.
                if (scan == null) {
                    scan = root.join("scan");
                }
                predicates.add(inDatasources(cb, scan.get("datasourceId"), filter.datasourceIds()));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    private static Predicate inDatasources(CriteriaBuilder cb, Expression<UUID> datasourceId, Set<UUID> ids) {
        return ids.isEmpty() ? cb.disjunction() : datasourceId.in(ids);
    }
}
