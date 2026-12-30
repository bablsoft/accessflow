package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.QueryListFilter;
import com.bablsoft.accessflow.core.api.TextSearch;
import com.bablsoft.accessflow.core.internal.persistence.entity.QueryRequestEntity;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.springframework.data.jpa.domain.Specification;

import java.util.ArrayList;
import java.util.Locale;
import java.util.regex.Pattern;

final class QueryRequestSpecifications {

    /** Text that can start a UUID. It holds no {@code LIKE} wildcard, so it needs no escaping. */
    private static final Pattern ID_PREFIX = Pattern.compile("[0-9a-fA-F-]{1,36}");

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
            var search = TextSearch.normalize(filter.search());
            if (search != null) {
                predicates.add(matchesText(root, cb, search, filter));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    /**
     * The id starts with the text, or the SQL contains it. Only the SQL match is limited to
     * {@link QueryListFilter#sqlSearchSubmitterId()}: the id is on every listed row, the SQL is not.
     */
    private static Predicate matchesText(Root<QueryRequestEntity> root, CriteriaBuilder cb, String search,
                                         QueryListFilter filter) {
        var pattern = cb.lower(((HibernateCriteriaBuilder) cb).value(TextSearch.likePattern(search)));
        var bySql = cb.like(cb.lower(root.get("sqlText")), pattern, TextSearch.LIKE_ESCAPE);
        if (filter.sqlSearchSubmitterId() != null) {
            bySql = cb.and(cb.equal(root.get("submittedBy").get("id"), filter.sqlSearchSubmitterId()), bySql);
        }
        if (!ID_PREFIX.matcher(search).matches()) {
            return bySql;
        }
        return cb.or(cb.like(root.get("id").cast(String.class), search.toLowerCase(Locale.ROOT) + "%"), bySql);
    }
}
