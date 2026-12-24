package com.bablsoft.accessflow.requestgroups.internal;

import com.bablsoft.accessflow.requestgroups.api.RequestGroupListFilter;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupStatus;
import com.bablsoft.accessflow.requestgroups.internal.persistence.entity.RequestGroupItemEntity;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Order;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings({"unchecked", "rawtypes"})
class RequestGroupSpecificationsTest {

    private Root root;
    private CriteriaQuery cq;
    private CriteriaBuilder cb;
    private Predicate predicate;
    private Order order;
    private Order idOrder;
    private Path idPath;
    private Path createdAtPath;
    private Path orgIdPath;
    private Path statusPath;
    private Path submittedByPath;
    private Path onBehalfOfPath;

    @BeforeEach
    void setUp() {
        root = mock(Root.class);
        cq = mock(CriteriaQuery.class);
        cb = mock(CriteriaBuilder.class);
        predicate = mock(Predicate.class);
        order = mock(Order.class);
        idOrder = mock(Order.class);
        idPath = mock(Path.class);
        createdAtPath = mock(Path.class);
        orgIdPath = mock(Path.class);
        statusPath = mock(Path.class);
        submittedByPath = mock(Path.class);
        onBehalfOfPath = mock(Path.class);
        when(root.get("createdAt")).thenReturn(createdAtPath);
        when(root.get("id")).thenReturn(idPath);
        when(root.get("organizationId")).thenReturn(orgIdPath);
        when(root.get("status")).thenReturn(statusPath);
        when(root.get("submittedBy")).thenReturn(submittedByPath);
        when(root.get("onBehalfOfUserId")).thenReturn(onBehalfOfPath);
        when(cb.desc(any(Expression.class))).thenReturn(order);
        when(cb.asc(idPath)).thenReturn(idOrder);
        lenient().when(cb.equal(any(Expression.class), any(Object.class))).thenReturn(predicate);
        lenient().when(cb.notEqual(any(Expression.class), any(Object.class))).thenReturn(predicate);
        lenient().when(cb.isNull(any(Expression.class))).thenReturn(predicate);
        lenient().when(cb.or(any(Predicate.class), any(Predicate.class))).thenReturn(predicate);
        lenient().when(cb.and(any(Predicate[].class))).thenReturn(predicate);
    }

    /** #874: the queue hides what the decision would refuse — for both submitter identities. */
    @Test
    void pendingReviewExcludesBothSubmitterIdentitiesAndOrdersByCreatedAtDescThenById() {
        var orgId = UUID.randomUUID();
        var reviewerId = UUID.randomUUID();

        var result = RequestGroupSpecifications.forPendingReview(orgId, reviewerId, null).toPredicate(root, cq, cb);

        assertThat(result).isSameAs(predicate);
        verify(cq).orderBy(order, idOrder);
        verify(cb).desc(createdAtPath);
        verify(cb).equal(orgIdPath, orgId);
        verify(cb).equal(statusPath, RequestGroupStatus.PENDING_REVIEW);
        verify(cb).notEqual(submittedByPath, reviewerId);
        verify(cb).isNull(onBehalfOfPath);
        verify(cb).notEqual(onBehalfOfPath, reviewerId);
    }

    /** #1423: a zone-restricted list keeps only groups whose query members all target the set. */
    @Test
    void aDatasourceRestrictionExcludesGroupsWithAQueryMemberOutsideTheSet() {
        var allowed = UUID.randomUUID();
        var subquery = mock(Subquery.class);
        var item = mock(Root.class);
        var itemDatasource = mock(Path.class);
        var in = mock(Predicate.class);
        when(cq.subquery(UUID.class)).thenReturn(subquery);
        when(subquery.from(RequestGroupItemEntity.class)).thenReturn(item);
        when(item.get("datasourceId")).thenReturn(itemDatasource);
        when(itemDatasource.in(Set.of(allowed))).thenReturn(in);
        lenient().when(cb.not(any(Expression.class))).thenReturn(predicate);
        lenient().when(cb.exists(subquery)).thenReturn(predicate);
        var filter = new RequestGroupListFilter(UUID.randomUUID(), null, null).restrictedTo(Set.of(allowed));

        RequestGroupSpecifications.forFilter(filter).toPredicate(root, cq, cb);

        verify(cq).orderBy(order, idOrder);
        verify(cb).isNotNull(itemDatasource);
        verify(cb).not(in);
        verify(cb).exists(subquery);
    }

    @Test
    void anEmptyRestrictionExcludesEveryGroupWithAQueryMember() {
        var subquery = mock(Subquery.class);
        var item = mock(Root.class);
        var itemDatasource = mock(Path.class);
        when(cq.subquery(UUID.class)).thenReturn(subquery);
        when(subquery.from(RequestGroupItemEntity.class)).thenReturn(item);
        when(item.get("datasourceId")).thenReturn(itemDatasource);
        lenient().when(cb.not(any(Expression.class))).thenReturn(predicate);
        var filter = new RequestGroupListFilter(UUID.randomUUID(), null, null).restrictedTo(Set.of());

        RequestGroupSpecifications.forFilter(filter).toPredicate(root, cq, cb);

        verify(itemDatasource, never()).in(any(java.util.Collection.class));
        verify(cb).exists(subquery);
    }

    /** #1541: the review queue is narrowed in the query the same way as the group list. */
    @Test
    void aRestrictedReviewQueueExcludesGroupsWithAQueryMemberOutsideTheSet() {
        var allowed = UUID.randomUUID();
        var subquery = mock(Subquery.class);
        var item = mock(Root.class);
        var itemDatasource = mock(Path.class);
        var in = mock(Predicate.class);
        when(cq.subquery(UUID.class)).thenReturn(subquery);
        when(subquery.from(RequestGroupItemEntity.class)).thenReturn(item);
        when(item.get("datasourceId")).thenReturn(itemDatasource);
        when(itemDatasource.in(Set.of(allowed))).thenReturn(in);
        lenient().when(cb.not(any(Expression.class))).thenReturn(predicate);
        lenient().when(cb.exists(subquery)).thenReturn(predicate);

        RequestGroupSpecifications.forPendingReview(UUID.randomUUID(), UUID.randomUUID(), Set.of(allowed))
                .toPredicate(root, cq, cb);

        verify(cb).isNotNull(itemDatasource);
        verify(cb).not(in);
        verify(cb).exists(subquery);
    }

    @Test
    void anUnrestrictedReviewQueueReadsNoMembers() {
        RequestGroupSpecifications.forPendingReview(UUID.randomUUID(), UUID.randomUUID(), null)
                .toPredicate(root, cq, cb);

        verify(cq, never()).subquery(any(Class.class));
    }
}
