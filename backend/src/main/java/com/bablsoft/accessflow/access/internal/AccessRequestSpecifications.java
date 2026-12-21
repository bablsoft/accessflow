package com.bablsoft.accessflow.access.internal;

import com.bablsoft.accessflow.access.api.AccessGrantStatus;
import com.bablsoft.accessflow.access.internal.persistence.entity.AccessGrantRequestEntity;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;

import java.util.ArrayList;
import java.util.Set;
import java.util.UUID;

/** JPA criteria builders for access-request queries. */
final class AccessRequestSpecifications {

    private AccessRequestSpecifications() {
    }

    /**
     * The caller's own requests, optionally filtered by {@code status} (null = all statuses).
     */
    static Specification<AccessGrantRequestEntity> mine(UUID requesterId, UUID organizationId,
                                                        AccessGrantStatus status) {
        return (root, query, cb) -> {
            var predicates = new ArrayList<Predicate>();
            predicates.add(cb.equal(root.get("requesterId"), requesterId));
            predicates.add(cb.equal(root.get("organizationId"), organizationId));
            if (status != null) {
                predicates.add(cb.equal(root.get("status"), status));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };
    }

    /**
     * The organization's requests in {@code status}. {@code datasourceIds}, when not {@code null},
     * keeps API-connector requests (no datasource) and datasource requests against one of them.
     */
    static Specification<AccessGrantRequestEntity> pending(UUID organizationId, AccessGrantStatus status,
                                                           Set<UUID> datasourceIds) {
        return (root, query, cb) -> {
            var predicates = new ArrayList<Predicate>();
            predicates.add(cb.equal(root.get("organizationId"), organizationId));
            predicates.add(cb.equal(root.get("status"), status));
            if (datasourceIds != null) {
                predicates.add(datasourceIds.isEmpty()
                        ? cb.isNull(root.get("datasourceId"))
                        : cb.or(cb.isNull(root.get("datasourceId")),
                                root.get("datasourceId").in(datasourceIds)));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };
    }
}
