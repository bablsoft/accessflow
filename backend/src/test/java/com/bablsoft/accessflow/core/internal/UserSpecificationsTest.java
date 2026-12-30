package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.PrincipalType;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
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

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyChar;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings({"unchecked", "rawtypes"})
class UserSpecificationsTest {

    private final UUID orgId = UUID.randomUUID();
    private final Root<UserEntity> root = mock(Root.class);
    private final CriteriaQuery<?> cq = mock(CriteriaQuery.class);
    private final HibernateCriteriaBuilder cb = mock(HibernateCriteriaBuilder.class);
    private final JpaPredicate all = mock(JpaPredicate.class);
    private final Path organizationId = mock(Path.class);
    private final Path principalType = mock(Path.class);
    private final JpaFunction lowerEmail = mock(JpaFunction.class);
    private final JpaFunction lowerDisplayName = mock(JpaFunction.class);

    @BeforeEach
    void setUp() {
        Path organization = mock(Path.class);
        Path email = mock(Path.class);
        Path displayName = mock(Path.class);
        when(root.get("organization")).thenReturn(organization);
        when(organization.get("id")).thenReturn(organizationId);
        when(root.get("principalType")).thenReturn(principalType);
        when(root.get("email")).thenReturn(email);
        when(root.get("displayName")).thenReturn(displayName);
        when(cb.lower(email)).thenReturn(lowerEmail);
        when(cb.lower(displayName)).thenReturn(lowerDisplayName);
        when(cb.and(any(Predicate[].class))).thenReturn(all);
    }

    @Test
    void withoutFiltersOnlyTheOrganizationIsCompared() {
        assertThat(UserSpecifications.forList(orgId, null, null).toPredicate(root, cq, cb)).isSameAs(all);

        verify(cb).equal(organizationId, orgId);
        verify(root, never()).get("principalType");
        verify(cb, never()).like(any(Expression.class), any(Expression.class), anyChar());
    }

    @Test
    void principalTypeAndTextAreAddedToTheOrganization() {
        JpaExpression pattern = mock(JpaExpression.class);
        JpaFunction lowerPattern = mock(JpaFunction.class);
        when(cb.value("%Ali%")).thenReturn(pattern);
        when(cb.lower(pattern)).thenReturn(lowerPattern);
        var byEmail = mock(JpaPredicate.class);
        var byDisplayName = mock(JpaPredicate.class);
        when(cb.like(lowerEmail, lowerPattern, '\\')).thenReturn(byEmail);
        when(cb.like(lowerDisplayName, lowerPattern, '\\')).thenReturn(byDisplayName);

        UserSpecifications.forList(orgId, PrincipalType.HUMAN, " Ali ").toPredicate(root, cq, cb);

        verify(cb).equal(organizationId, orgId);
        verify(cb).equal(principalType, PrincipalType.HUMAN);
        verify(cb).or(byEmail, byDisplayName);
    }
}
