package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.QueryListFilter;
import com.bablsoft.accessflow.core.internal.persistence.entity.QueryRequestEntity;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;

import java.util.ArrayList;

final class QueryRequestSpecifications {

    private QueryRequestSpecifications() {
    }

    static Specification<QueryRequestEntity> forFilter(QueryListFilter filter) {
        return (root, cq, cb) -> {
            cq.orderBy(cb.desc(root.get("createdAt")), cb.asc(root.get("id")));
            var predicates = new ArrayList<Predicate>();
            predicates.add(cb.equal(root.get("datasource").get("organization").get("id"),
                    filter.organizationId()));
            if (filter.submittedByUserId() != null) {
                predicates.add(cb.equal(root.get("submittedBy").get("id"),
                        filter.submittedByUserId()));
            }
            if (filter.datasourceId() != null) {
                predicates.add(cb.equal(root.get("datasource").get("id"),
                        filter.datasourceId()));
            }
            if (filter.datasourceIds() != null) {
                predicates.add(filter.datasourceIds().isEmpty()
                        ? cb.disjunction()
                        : root.get("datasource").get("id").in(filter.datasourceIds()));
            }
            if (filter.status() != null) {
                predicates.add(cb.equal(root.get("status"), filter.status()));
            }
            if (filter.queryType() != null) {
                predicates.add(cb.equal(root.get("queryType"), filter.queryType()));
            }
            if (filter.from() != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("createdAt"), filter.from()));
            }
            if (filter.to() != null) {
                predicates.add(cb.lessThan(root.get("createdAt"), filter.to()));
            }
            if (filter.applicationName() != null && !filter.applicationName().isBlank()) {
                predicates.add(cb.equal(root.get("applicationName"),
                        filter.applicationName().strip()));
            }
            if (filter.excludeOccurrences()) {
                predicates.add(cb.isNull(root.get("recurringParentId")));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }
}
