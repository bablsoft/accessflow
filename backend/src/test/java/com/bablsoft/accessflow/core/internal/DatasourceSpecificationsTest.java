package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.hibernate.query.criteria.JpaExpression;
import org.hibernate.query.criteria.JpaFunction;
import org.hibernate.query.criteria.JpaPredicate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyChar;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings({"unchecked", "rawtypes"})
class DatasourceSpecificationsTest {

    private final UUID orgId = UUID.randomUUID();
    private final Root<DatasourceEntity> root = mock(Root.class);
    private final CriteriaQuery<?> cq = mock(CriteriaQuery.class);
    private final HibernateCriteriaBuilder cb = mock(HibernateCriteriaBuilder.class);
    private final JpaPredicate all = mock(JpaPredicate.class);
    private final Path organizationId = mock(Path.class);
    private final Path id = mock(Path.class);
    private final JpaFunction lowerName = mock(JpaFunction.class);

    @BeforeEach
    void setUp() {
        Path organization = mock(Path.class);
        Path name = mock(Path.class);
        when(root.get("organization")).thenReturn(organization);
        when(organization.get("id")).thenReturn(organizationId);
        when(root.get("id")).thenReturn(id);
        when(root.get("name")).thenReturn(name);
        when(cb.lower(name)).thenReturn(lowerName);
        when(cb.and(any(Predicate[].class))).thenReturn(all);
    }

    @Test
    void withoutFiltersOnlyTheOrganizationIsCompared() {
        assertThat(DatasourceSpecifications.forAdminList(orgId, null, "  ").toPredicate(root, cq, cb)).isSameAs(all);

        verify(cb).equal(organizationId, orgId);
        verify(root, never()).get("id");
        verify(cb, never()).like(any(Expression.class), any(Expression.class), anyChar());
    }

    @Test
    void idsAndTextAreAddedToTheOrganization() {
        var ids = Set.of(UUID.randomUUID());
        JpaExpression pattern = mock(JpaExpression.class);
        JpaFunction lowerPattern = mock(JpaFunction.class);
        when(cb.value("%Orders\\_1%")).thenReturn(pattern);
        when(cb.lower(pattern)).thenReturn(lowerPattern);

        DatasourceSpecifications.forAdminList(orgId, ids, "Orders_1").toPredicate(root, cq, cb);

        verify(cb).equal(organizationId, orgId);
        verify(id).in(ids);
        verify(cb).like(lowerName, lowerPattern, '\\');
    }
}
