package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.QueryListFilter;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.internal.persistence.entity.QueryRequestEntity;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Order;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.hibernate.query.criteria.JpaExpression;
import org.hibernate.query.criteria.JpaFunction;
import org.hibernate.query.criteria.JpaPredicate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyChar;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings({"unchecked", "rawtypes"})
class QueryRequestSpecificationsTest {

    private Root<QueryRequestEntity> root;
    private CriteriaQuery<?> cq;
    private CriteriaBuilder cb;
    private Predicate predicate;
    private Order order;
    private Order idOrder;
    private Path idPath;

    private Path createdAtPath;
    private Path orgIdPath;
    private Path submittedByIdPath;
    private Path datasourceIdPath;
    private Path statusPath;
    private Path queryTypePath;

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
        submittedByIdPath = mock(Path.class);
        datasourceIdPath = mock(Path.class);
        statusPath = mock(Path.class);
        queryTypePath = mock(Path.class);

        var organizationPath = mock(Path.class);
        var datasourcePath = mock(Path.class);
        var submittedByPath = mock(Path.class);
        when(root.get("createdAt")).thenReturn(createdAtPath);
        when(root.get("id")).thenReturn(idPath);
        when(root.get("status")).thenReturn(statusPath);
        when(root.get("queryType")).thenReturn(queryTypePath);
        when(root.get("datasource")).thenReturn(datasourcePath);
        when(root.get("submittedBy")).thenReturn(submittedByPath);
        when(datasourcePath.get("organization")).thenReturn(organizationPath);
        when(organizationPath.get("id")).thenReturn(orgIdPath);
        when(datasourcePath.get("id")).thenReturn(datasourceIdPath);
        when(submittedByPath.get("id")).thenReturn(submittedByIdPath);

        when(cb.desc(any(Expression.class))).thenReturn(order);
        when(cb.asc(idPath)).thenReturn(idOrder);
        when(cb.equal(any(Expression.class), any(Object.class))).thenReturn(predicate);
        when(cb.greaterThanOrEqualTo(any(Expression.class), any(Instant.class))).thenReturn(predicate);
        when(cb.lessThan(any(Expression.class), any(Instant.class))).thenReturn(predicate);
        when(cb.and(any(Predicate[].class))).thenReturn(predicate);
    }

    @Test
    void emptyFilterAddsOnlyOrgPredicateAndOrdersByCreatedAtDescThenById() {
        var orgId = UUID.randomUUID();
        QueryRequestSpecifications.forFilter(filter(orgId, null, null, null, null, null, null))
                .toPredicate(root, cq, cb);

        verify(cq).orderBy(order, idOrder);
        verify(cb).desc(createdAtPath);
        verify(cb).equal(orgIdPath, orgId);
        verify(cb, never()).equal(eq(submittedByIdPath), any(Object.class));
        verify(cb, never()).equal(eq(datasourceIdPath), any(Object.class));
        verify(cb, never()).equal(eq(statusPath), any(Object.class));
        verify(cb, never()).equal(eq(queryTypePath), any(Object.class));
        verify(cb, never()).greaterThanOrEqualTo(any(Expression.class), any(Instant.class));
        verify(cb, never()).lessThan(any(Expression.class), any(Instant.class));
    }

    @Test
    void allFiltersAreApplied() {
        var orgId = UUID.randomUUID();
        var userId = UUID.randomUUID();
        var dsId = UUID.randomUUID();
        var from = Instant.parse("2026-01-01T00:00:00Z");
        var to = Instant.parse("2026-02-01T00:00:00Z");

        QueryRequestSpecifications.forFilter(
                filter(orgId, userId, dsId, QueryStatus.PENDING_REVIEW, QueryType.SELECT, from, to))
                .toPredicate(root, cq, cb);

        verify(cb).equal(orgIdPath, orgId);
        verify(cb).equal(submittedByIdPath, userId);
        verify(cb).equal(datasourceIdPath, dsId);
        verify(cb).equal(statusPath, QueryStatus.PENDING_REVIEW);
        verify(cb).equal(queryTypePath, QueryType.SELECT);
        verify(cb).greaterThanOrEqualTo(createdAtPath, from);
        verify(cb).lessThan(createdAtPath, to);
    }

    @Test
    void onlySubmitterFilterAddsSubmitterPredicate() {
        var orgId = UUID.randomUUID();
        var userId = UUID.randomUUID();

        QueryRequestSpecifications.forFilter(filter(orgId, userId, null, null, null, null, null))
                .toPredicate(root, cq, cb);

        verify(cb).equal(orgIdPath, orgId);
        verify(cb).equal(submittedByIdPath, userId);
        verify(cb, never()).equal(eq(datasourceIdPath), any(Object.class));
    }

    @Test
    void onlyFromBoundAddsLowerInclusivePredicateOnly() {
        var orgId = UUID.randomUUID();
        var from = Instant.parse("2026-03-01T00:00:00Z");

        QueryRequestSpecifications.forFilter(filter(orgId, null, null, null, null, from, null))
                .toPredicate(root, cq, cb);

        verify(cb).greaterThanOrEqualTo(createdAtPath, from);
        verify(cb, never()).lessThan(any(Expression.class), any(Instant.class));
    }

    @Test
    void onlyToBoundAddsUpperExclusivePredicateOnly() {
        var orgId = UUID.randomUUID();
        var to = Instant.parse("2026-03-31T00:00:00Z");

        QueryRequestSpecifications.forFilter(filter(orgId, null, null, null, null, null, to))
                .toPredicate(root, cq, cb);

        verify(cb).lessThan(createdAtPath, to);
        verify(cb, never()).greaterThanOrEqualTo(any(Expression.class), any(Instant.class));
    }

    @Test
    void applicationNameFilterIsAnExactStrippedMatchAndBlankIsIgnored() {
        var applicationNamePath = mock(Path.class);
        when(root.get("applicationName")).thenReturn(applicationNamePath);
        var orgId = UUID.randomUUID();

        QueryRequestSpecifications.forFilter(new QueryListFilter(orgId, null, null, null, null, null, null,
                " reporting ")).toPredicate(root, cq, cb);
        QueryRequestSpecifications.forFilter(new QueryListFilter(orgId, null, null, null, null, null, null,
                "  ")).toPredicate(root, cq, cb);

        verify(cb).equal(applicationNamePath, "reporting");
        verify(cb, org.mockito.Mockito.times(1)).equal(eq(applicationNamePath), any(Object.class));
    }

    @Test
    void occurrencesAreLeftOutOnlyWhenAsked() {
        var recurringParentIdPath = mock(Path.class);
        when(root.get("recurringParentId")).thenReturn(recurringParentIdPath);
        when(cb.isNull(recurringParentIdPath)).thenReturn(predicate);
        var orgId = UUID.randomUUID();

        QueryRequestSpecifications.forFilter(filter(orgId, null, null, null, null, null, null))
                .toPredicate(root, cq, cb);
        verify(cb, never()).isNull(any(Expression.class));

        QueryRequestSpecifications.forFilter(new QueryListFilter(orgId, null, null, null, null, null, null,
                null, null, true)).toPredicate(root, cq, cb);
        verify(cb).isNull(recurringParentIdPath);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  "})
    void blankTextAddsNoCondition(String blank) {
        new TextSearchMocks(blank == null ? "" : blank).build(blank, UUID.randomUUID());

        verify(root, never()).get("sqlText");
        verify(idPath, never()).cast(String.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"select", "ab12_", "ab12%", "ab 12", "0123456789abcdef0123456789abcdef01234"})
    void textThatCannotStartAnIdSearchesTheSqlOnly(String text) {
        var mocks = new TextSearchMocks(text);
        mocks.build(text, null);

        verify(mocks.cb).like(mocks.lowerSql, mocks.lowerPattern, '\\');
        verify(idPath, never()).cast(String.class);
        verify(mocks.cb, never()).or(any(Expression.class), any(Expression.class));
    }

    @Test
    void textThatCanStartAnIdMatchesTheLoweredIdPrefixOrTheSql() {
        var mocks = new TextSearchMocks("AB12-");
        mocks.build(" AB12- ", null);

        verify(mocks.cb).like(mocks.idText, "ab12-%");
        verify(mocks.cb).or(mocks.byId, mocks.bySql);
        verify(mocks.cb, never()).and(any(Expression.class), any(Expression.class));
    }

    /** Only the SQL match is tied to the submitter; the id match is not. */
    @Test
    void aSqlSearchSubmitterLimitsTheSqlMatchOnly() {
        var submitter = UUID.randomUUID();
        var mocks = new TextSearchMocks("ab12");
        var isSubmitter = mock(JpaPredicate.class);
        var ownSql = mock(JpaPredicate.class);
        when(mocks.cb.equal(submittedByIdPath, submitter)).thenReturn(isSubmitter);
        when(mocks.cb.and(isSubmitter, mocks.bySql)).thenReturn(ownSql);

        mocks.build("ab12", submitter);

        verify(mocks.cb).or(mocks.byId, ownSql);
    }

    /** A Hibernate builder that answers the calls of the text search for one text. */
    private final class TextSearchMocks {
        private final HibernateCriteriaBuilder cb = mock(HibernateCriteriaBuilder.class);
        private final Expression<String> idText = mock(Expression.class);
        private final JpaFunction<String> lowerSql = mock(JpaFunction.class);
        private final JpaFunction<String> lowerPattern = mock(JpaFunction.class);
        private final JpaPredicate byId = mock(JpaPredicate.class);
        private final JpaPredicate bySql = mock(JpaPredicate.class);

        TextSearchMocks(String text) {
            Path sqlPath = mock(Path.class);
            JpaExpression pattern = mock(JpaExpression.class);
            when(root.get("sqlText")).thenReturn(sqlPath);
            when(idPath.cast(String.class)).thenReturn(idText);
            when(cb.value("%" + text.replace("%", "\\%").replace("_", "\\_") + "%")).thenReturn(pattern);
            when(cb.lower(sqlPath)).thenReturn(lowerSql);
            when(cb.lower(pattern)).thenReturn(lowerPattern);
            when(cb.like(any(Expression.class), any(Expression.class), anyChar())).thenReturn(bySql);
            when(cb.like(any(Expression.class), anyString())).thenReturn(byId);
        }

        void build(String search, UUID sqlSearchSubmitterId) {
            QueryRequestSpecifications.forFilter(new QueryListFilter(UUID.randomUUID(), null, null, null, null,
                    null, null, null, null, false, search, sqlSearchSubmitterId)).toPredicate(root, cq, cb);
        }
    }

    private static QueryListFilter filter(UUID orgId, UUID userId, UUID dsId,
                                           QueryStatus status, QueryType queryType,
                                           Instant from, Instant to) {
        return new QueryListFilter(orgId, userId, dsId, status, queryType, from, to);
    }

    @Test
    void datasourceRestrictionNarrowsToTheListedDatasources() {
        var allowed = UUID.randomUUID();
        var in = mock(Predicate.class);
        when(datasourceIdPath.in(java.util.Set.of(allowed))).thenReturn(in);
        var filter = new QueryListFilter(UUID.randomUUID(), null, null, null, null, null, null, null,
                java.util.Set.of(allowed), false);

        QueryRequestSpecifications.forFilter(filter).toPredicate(root, cq, cb);

        verify(datasourceIdPath).in(java.util.Set.of(allowed));
    }

    @Test
    void anEmptyDatasourceRestrictionMatchesNothing() {
        when(cb.disjunction()).thenReturn(predicate);
        var filter = new QueryListFilter(UUID.randomUUID(), null, null, null, null, null, null, null,
                java.util.Set.of(), false);

        QueryRequestSpecifications.forFilter(filter).toPredicate(root, cq, cb);

        verify(cb).disjunction();
    }
}
