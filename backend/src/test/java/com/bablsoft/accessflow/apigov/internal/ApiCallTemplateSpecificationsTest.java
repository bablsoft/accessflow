package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiCallTemplateFilter;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateVisibility;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiCallTemplateEntity;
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
import org.mockito.ArgumentCaptor;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings({"unchecked", "rawtypes"})
class ApiCallTemplateSpecificationsTest {

    private final UUID org = UUID.randomUUID();
    private final UUID caller = UUID.randomUUID();
    private final Map<String, Path> paths = new HashMap<>();

    private Root<ApiCallTemplateEntity> root;
    private HibernateCriteriaBuilder cb;
    private JpaFunction<Integer> position;

    @BeforeEach
    void setUp() {
        root = mock(Root.class);
        cb = mock(HibernateCriteriaBuilder.class);
        position = mock(JpaFunction.class);
        var predicate = mock(JpaPredicate.class);
        when(root.get(anyString())).thenAnswer(i -> path(i.getArgument(0)));
        when(cb.equal(any(Expression.class), any(Object.class))).thenReturn(predicate);
        when(cb.or(any(Predicate.class), any(Predicate.class))).thenReturn(predicate);
        when(cb.and(any(Predicate[].class))).thenReturn(predicate);
        when(cb.lower(any())).thenReturn(mock(JpaFunction.class));
        when(cb.literal(any())).thenReturn(mock(JpaExpression.class));
        when(cb.value(any())).thenReturn(mock(JpaExpression.class));
        when(cb.function(anyString(), eq(Integer.class), any(Expression[].class))).thenReturn(position);
    }

    private Path path(String name) {
        return paths.computeIfAbsent(name, n -> mock(Path.class));
    }

    private int predicatesFor(ApiCallTemplateFilter filter) {
        ApiCallTemplateSpecifications.forList(org, caller, filter)
                .toPredicate(root, mock(CriteriaQuery.class), cb);
        var captor = ArgumentCaptor.forClass(Predicate[].class);
        verify(cb).and(captor.capture());
        return captor.getValue().length;
    }

    @Test
    void withoutAFilterOnlyOrganizationAndVisibilityApply() {
        assertThat(predicatesFor(null)).isEqualTo(2);

        verify(cb).equal(path("organizationId"), org);
        verify(cb).equal(path("ownerId"), caller);
        verify(cb).equal(path("visibility"), ApiCallTemplateVisibility.TEAM);
    }

    @Test
    void blankAndNullFilterValuesAddNothing() {
        assertThat(predicatesFor(new ApiCallTemplateFilter(null, " ", null, " "))).isEqualTo(2);
        verify(cb, never()).gt(any(), anyInt());
    }

    @Test
    void connectorFilter() {
        var connector = UUID.randomUUID();
        assertThat(predicatesFor(new ApiCallTemplateFilter(connector, null, null, null))).isEqualTo(3);
        verify(cb).equal(path("connectorId"), connector);
    }

    @Test
    void visibilityFilter() {
        assertThat(predicatesFor(new ApiCallTemplateFilter(null, null, ApiCallTemplateVisibility.PRIVATE, null)))
                .isEqualTo(3);
        verify(cb).equal(path("visibility"), ApiCallTemplateVisibility.PRIVATE);
    }

    @Test
    void tagFilterComparesThePositionInsteadOfTestingForNull() {
        assertThat(predicatesFor(new ApiCallTemplateFilter(null, " finance ", null, null))).isEqualTo(3);
        verify(cb).literal("finance");
        verify(cb).gt(position, 0);
        verify(cb, never()).isNotNull(any());
    }

    @Test
    void searchIsLowerCasedByTheDatabaseAndItsWildcardsAreEscaped() {
        assertThat(predicatesFor(new ApiCallTemplateFilter(null, null, null, " 50%_OFF\\ "))).isEqualTo(3);
        verify(cb).value("%50\\%\\_OFF\\\\%");
        verify(cb, times(3)).lower(any());
        verify(cb, times(2)).like(any(Expression.class), any(Expression.class), eq('\\'));
    }
}
