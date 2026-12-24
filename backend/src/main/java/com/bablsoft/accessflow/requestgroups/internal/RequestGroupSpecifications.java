package com.bablsoft.accessflow.requestgroups.internal;

import com.bablsoft.accessflow.requestgroups.api.RequestGroupListFilter;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupStatus;
import com.bablsoft.accessflow.requestgroups.internal.persistence.entity.RequestGroupEntity;
import com.bablsoft.accessflow.requestgroups.internal.persistence.entity.RequestGroupItemEntity;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import org.springframework.data.jpa.domain.Specification;

import java.util.ArrayList;
import java.util.Set;
import java.util.UUID;

final class RequestGroupSpecifications {

    private RequestGroupSpecifications() {
    }

    static Specification<RequestGroupEntity> forFilter(RequestGroupListFilter filter) {
        return (root, cq, cb) -> {
            cq.orderBy(cb.desc(root.get("createdAt")), cb.asc(root.get("id")));
            var predicates = new ArrayList<Predicate>();
            predicates.add(cb.equal(root.get("organizationId"), filter.organizationId()));
            if (filter.submittedByUserId() != null) {
                predicates.add(cb.equal(root.get("submittedBy"), filter.submittedByUserId()));
            }
            if (filter.status() != null) {
                predicates.add(cb.equal(root.get("status"), filter.status()));
            }
            if (filter.datasourceIds() != null) {
                predicates.add(everyQueryMemberIn(root, cq, cb, filter.datasourceIds()));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    /**
     * Pending-review queue for one reviewer: org-scoped, PENDING_REVIEW, excludes own submissions.
     *
     * <p>Deliberately an over-approximation — approver eligibility is a union over each member's
     * review plan, which no flat predicate can express, so {@code DefaultGroupReviewService
     * .listPending} filters the page per-caller afterwards. Do not "optimise away" that filter.
     *
     * <p>The {@code submittedBy} exclusion must stay a scalar {@code notEqual} on the acting user.
     * Widening it to exclude the reviewer's delegators (#622) would hide every request those
     * delegators submitted, including ones the reviewer is eligible for in their own right — that
     * exclusion is per-identity and belongs in the in-memory pass.
     */
    static Specification<RequestGroupEntity> forPendingReview(UUID organizationId, UUID reviewerId,
                                                             Set<UUID> datasourceIds) {
        return (root, cq, cb) -> {
            cq.orderBy(cb.desc(root.get("createdAt")), cb.asc(root.get("id")));
            var predicates = new ArrayList<Predicate>();
            predicates.add(cb.equal(root.get("organizationId"), organizationId));
            predicates.add(cb.equal(root.get("status"), RequestGroupStatus.PENDING_REVIEW));
            // Neither the submitter nor the human the submitter acted for (#874): the queue must
            // hide what the decision would refuse.
            predicates.add(cb.notEqual(root.get("submittedBy"), reviewerId));
            predicates.add(cb.or(cb.isNull(root.get("onBehalfOfUserId")),
                    cb.notEqual(root.get("onBehalfOfUserId"), reviewerId)));
            if (datasourceIds != null) {
                predicates.add(everyQueryMemberIn(root, cq, cb, datasourceIds));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    /** No query member may target a datasource outside {@code datasourceIds}. */
    private static Predicate everyQueryMemberIn(Root<RequestGroupEntity> root, CriteriaQuery<?> cq,
                                                CriteriaBuilder cb, Set<UUID> datasourceIds) {
        var outside = cq.subquery(UUID.class);
        var item = outside.from(RequestGroupItemEntity.class);
        outside.select(item.get("id"));
        var itemPredicates = new ArrayList<Predicate>();
        itemPredicates.add(cb.equal(item.get("groupId"), root.get("id")));
        itemPredicates.add(cb.isNotNull(item.get("datasourceId")));
        if (!datasourceIds.isEmpty()) {
            itemPredicates.add(cb.not(item.get("datasourceId").in(datasourceIds)));
        }
        outside.where(itemPredicates.toArray(new Predicate[0]));
        return cb.not(cb.exists(outside));
    }
}
