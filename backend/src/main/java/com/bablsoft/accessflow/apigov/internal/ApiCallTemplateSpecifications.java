package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiCallTemplateFilter;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateVisibility;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiCallTemplateEntity;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;

import java.util.ArrayList;
import java.util.Locale;
import java.util.UUID;

final class ApiCallTemplateSpecifications {

    private static final char LIKE_ESCAPE = '\\';

    private ApiCallTemplateSpecifications() {
    }

    /**
     * The templates of the organization the caller may read, their own plus every
     * {@link ApiCallTemplateVisibility#TEAM} one, narrowed by the optional filter.
     *
     * <p>The tag filter compares {@code array_position(...) > 0}. Hibernate renders the function
     * null-safely as {@code coalesce(array_position(...), 0)}, so {@code IS NOT NULL} would match
     * every row.
     */
    static Specification<ApiCallTemplateEntity> forList(UUID organizationId, UUID callerUserId,
                                                        ApiCallTemplateFilter filter) {
        return (root, cq, cb) -> {
            var predicates = new ArrayList<Predicate>();
            predicates.add(cb.equal(root.get("organizationId"), organizationId));
            predicates.add(cb.or(
                    cb.equal(root.get("ownerId"), callerUserId),
                    cb.equal(root.get("visibility"), ApiCallTemplateVisibility.TEAM)));
            if (filter != null) {
                if (filter.connectorId() != null) {
                    predicates.add(cb.equal(root.get("connectorId"), filter.connectorId()));
                }
                if (filter.visibility() != null) {
                    predicates.add(cb.equal(root.get("visibility"), filter.visibility()));
                }
                if (filter.tag() != null && !filter.tag().isBlank()) {
                    Expression<Integer> position = cb.function("array_position", Integer.class,
                            root.get("tags"), cb.literal(filter.tag().trim()));
                    predicates.add(cb.gt(position, 0));
                }
                if (filter.search() != null && !filter.search().isBlank()) {
                    var pattern = "%" + escapeLike(filter.search().trim().toLowerCase(Locale.ROOT)) + "%";
                    predicates.add(cb.or(
                            cb.like(cb.lower(root.get("name")), pattern, LIKE_ESCAPE),
                            cb.like(cb.lower(root.get("description")), pattern, LIKE_ESCAPE)));
                }
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
