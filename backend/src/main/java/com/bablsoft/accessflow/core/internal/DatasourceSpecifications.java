package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.TextSearch;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import jakarta.persistence.criteria.Predicate;
import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.springframework.data.jpa.domain.Specification;

import java.util.ArrayList;
import java.util.Set;
import java.util.UUID;

/** Builds the {@link Specification} of the organization-wide datasource list. */
final class DatasourceSpecifications {

    private DatasourceSpecifications() {
    }

    /**
     * The organization's datasources. {@code datasourceIds}, when not {@code null}, keeps only
     * those (never empty); {@code q} filters by name under the {@link TextSearch} rule.
     */
    static Specification<DatasourceEntity> forAdminList(UUID organizationId, Set<UUID> datasourceIds, String q) {
        return (root, cq, cb) -> {
            var predicates = new ArrayList<Predicate>();
            predicates.add(cb.equal(root.get("organization").get("id"), organizationId));
            if (datasourceIds != null) {
                predicates.add(root.get("id").in(datasourceIds));
            }
            var pattern = TextSearch.likePattern(q);
            if (pattern != null) {
                var lowered = cb.lower(((HibernateCriteriaBuilder) cb).value(pattern));
                predicates.add(cb.like(cb.lower(root.get("name")), lowered, TextSearch.LIKE_ESCAPE));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }
}
