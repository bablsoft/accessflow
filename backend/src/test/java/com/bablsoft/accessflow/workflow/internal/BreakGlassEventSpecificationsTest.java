package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.workflow.api.BreakGlassEventFilter;
import com.bablsoft.accessflow.workflow.internal.persistence.entity.BreakGlassEventEntity;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.Set;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings({"unchecked", "rawtypes"})
class BreakGlassEventSpecificationsTest {

    private final UUID organizationId = UUID.randomUUID();
    private Root<BreakGlassEventEntity> root;
    private CriteriaQuery<?> cq;
    private CriteriaBuilder cb;
    private Path datasourcePath;

    @BeforeEach
    void setUp() {
        root = mock(Root.class);
        cq = mock(CriteriaQuery.class);
        cb = mock(CriteriaBuilder.class);
        datasourcePath = mock(Path.class);
        lenient().when(root.get(any(String.class))).thenReturn(mock(Path.class));
        lenient().when(root.get("datasourceId")).thenReturn(datasourcePath);
        lenient().when(cb.and(any(Predicate[].class))).thenReturn(mock(Predicate.class));
    }

    @Test
    void anUnrestrictedFilterNeverNarrowsTheDatasource() {
        BreakGlassEventSpecifications.forQuery(organizationId, BreakGlassEventFilter.empty()).toPredicate(root, cq, cb);

        verify(root, never()).get("datasourceId");
    }

    @Test
    void aRestrictionKeepsEventsWithoutADatasourceAndTheGivenOnes() {
        var allowed = Set.of(UUID.randomUUID());
        var isNull = mock(Predicate.class);
        var in = mock(Predicate.class);
        when(cb.isNull(datasourcePath)).thenReturn(isNull);
        when(datasourcePath.in(allowed)).thenReturn(in);

        BreakGlassEventSpecifications.forQuery(organizationId, BreakGlassEventFilter.empty().restrictedTo(allowed))
                .toPredicate(root, cq, cb);

        verify(cb).or(isNull, in);
    }

    @Test
    void anEmptyRestrictionKeepsOnlyEventsWithoutADatasource() {
        BreakGlassEventSpecifications.forQuery(organizationId, BreakGlassEventFilter.empty().restrictedTo(Set.of()))
                .toPredicate(root, cq, cb);

        verify(cb).isNull(datasourcePath);
        verify(datasourcePath, never()).in(any(Collection.class));
    }
}
