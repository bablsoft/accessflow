package com.bablsoft.accessflow.security.internal;

import com.bablsoft.accessflow.core.api.TextSearch;
import com.bablsoft.accessflow.security.api.UserInvitationFilter;
import com.bablsoft.accessflow.security.api.UserInvitationStatusType;
import com.bablsoft.accessflow.security.internal.persistence.entity.UserInvitationEntity;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.springframework.data.jpa.domain.Specification;

import java.time.Instant;
import java.util.ArrayList;
import java.util.UUID;

/** Builds the {@link Specification} of the invitation list. */
final class UserInvitationSpecifications {

    private UserInvitationSpecifications() {
    }

    /**
     * The organization's invitations, narrowed by the optional filter. The status has the meaning the
     * list reports: a stored {@code PENDING} row whose expiry is not after {@code now} is
     * {@code EXPIRED}.
     */
    static Specification<UserInvitationEntity> forList(UUID organizationId, UserInvitationFilter filter,
                                                       Instant now) {
        return (root, cq, cb) -> {
            var predicates = new ArrayList<Predicate>();
            predicates.add(cb.equal(root.get("organizationId"), organizationId));
            if (filter.status() != null) {
                predicates.add(hasStatus(root, cb, filter.status(), now));
            }
            var pattern = TextSearch.likePattern(filter.query());
            if (pattern != null) {
                predicates.add(cb.like(cb.lower(root.get("email")),
                        cb.lower(((HibernateCriteriaBuilder) cb).value(pattern)), TextSearch.LIKE_ESCAPE));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    private static Predicate hasStatus(Root<UserInvitationEntity> root, CriteriaBuilder cb,
                                       UserInvitationStatusType status, Instant now) {
        var stored = cb.equal(root.get("status"), status);
        return switch (status) {
            case PENDING -> cb.and(stored, cb.greaterThan(root.<Instant>get("expiresAt"), now));
            case EXPIRED -> cb.or(stored, cb.and(
                    cb.equal(root.get("status"), UserInvitationStatusType.PENDING),
                    cb.lessThanOrEqualTo(root.<Instant>get("expiresAt"), now)));
            case ACCEPTED, REVOKED -> stored;
        };
    }
}
