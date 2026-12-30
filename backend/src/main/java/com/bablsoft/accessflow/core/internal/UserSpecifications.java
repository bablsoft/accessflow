package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.PrincipalType;
import com.bablsoft.accessflow.core.api.TextSearch;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import jakarta.persistence.criteria.Predicate;
import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.springframework.data.jpa.domain.Specification;

import java.util.ArrayList;
import java.util.UUID;

/** Builds the {@link Specification} of the user list. */
final class UserSpecifications {

    private UserSpecifications() {
    }

    /**
     * The organization's users, optionally only one {@link PrincipalType}; {@code q} filters by
     * email or display name under the {@link TextSearch} rule.
     */
    static Specification<UserEntity> forList(UUID organizationId, PrincipalType principalType, String q) {
        return (root, cq, cb) -> {
            var predicates = new ArrayList<Predicate>();
            predicates.add(cb.equal(root.get("organization").get("id"), organizationId));
            if (principalType != null) {
                predicates.add(cb.equal(root.get("principalType"), principalType));
            }
            var pattern = TextSearch.likePattern(q);
            if (pattern != null) {
                var lowered = cb.lower(((HibernateCriteriaBuilder) cb).value(pattern));
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("email")), lowered, TextSearch.LIKE_ESCAPE),
                        cb.like(cb.lower(root.get("displayName")), lowered, TextSearch.LIKE_ESCAPE)));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }
}
