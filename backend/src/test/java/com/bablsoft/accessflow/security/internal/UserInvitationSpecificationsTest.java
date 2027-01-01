package com.bablsoft.accessflow.security.internal;

import com.bablsoft.accessflow.security.api.UserInvitationFilter;
import com.bablsoft.accessflow.security.api.UserInvitationStatusType;
import com.bablsoft.accessflow.security.internal.persistence.entity.UserInvitationEntity;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyChar;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The predicates against real rows are in {@code UserInvitationIntegrationTest}. */
@SuppressWarnings({"unchecked", "rawtypes"})
class UserInvitationSpecificationsTest {

    private static final Instant NOW = Instant.parse("2027-01-01T12:00:00Z");

    private final UUID orgId = UUID.randomUUID();
    private final Root<UserInvitationEntity> root = mock(Root.class);
    private final CriteriaQuery<?> cq = mock(CriteriaQuery.class);
    private final HibernateCriteriaBuilder cb = mock(HibernateCriteriaBuilder.class);
    private final JpaPredicate all = mock(JpaPredicate.class);
    private final Path organizationId = mock(Path.class);
    private final Path status = mock(Path.class);
    private final Path expiresAt = mock(Path.class);
    private final Path email = mock(Path.class);

    @BeforeEach
    void setUp() {
        when(root.get("organizationId")).thenReturn(organizationId);
        when(root.get("status")).thenReturn(status);
        when(root.<Instant>get("expiresAt")).thenReturn(expiresAt);
        when(root.get("email")).thenReturn(email);
        when(cb.and(any(Predicate[].class))).thenReturn(all);
    }

    @Test
    void withoutFiltersOnlyTheOrganizationIsCompared() {
        assertThat(predicate(null, " ")).isSameAs(all);

        verify(cb).equal(organizationId, orgId);
        verify(root, never()).get("status");
        verify(cb, never()).like(any(Expression.class), any(Expression.class), anyChar());
    }

    @Test
    void pendingLeavesOutInvitationsPastTheirExpiry() {
        predicate(UserInvitationStatusType.PENDING, null);

        verify(cb).equal(status, UserInvitationStatusType.PENDING);
        verify(cb).greaterThan(expiresAt, NOW);
    }

    @Test
    void expiredIsTheStoredStatusOrAPendingInvitationPastItsExpiry() {
        predicate(UserInvitationStatusType.EXPIRED, null);

        verify(cb).equal(status, UserInvitationStatusType.EXPIRED);
        verify(cb).equal(status, UserInvitationStatusType.PENDING);
        verify(cb).lessThanOrEqualTo(expiresAt, NOW);
    }

    @ParameterizedTest
    @EnumSource(value = UserInvitationStatusType.class, names = {"ACCEPTED", "REVOKED"})
    void aFinalStatusIsTheStoredOne(UserInvitationStatusType finalStatus) {
        predicate(finalStatus, null);

        verify(cb).equal(status, finalStatus);
        verify(root, never()).get("expiresAt");
    }

    @Test
    void theTextIsMatchedAgainstTheEmail() {
        JpaExpression pattern = mock(JpaExpression.class);
        JpaFunction lowerPattern = mock(JpaFunction.class);
        JpaFunction lowerEmail = mock(JpaFunction.class);
        when(cb.value("%Ali%")).thenReturn(pattern);
        when(cb.lower(pattern)).thenReturn(lowerPattern);
        when(cb.lower(email)).thenReturn(lowerEmail);

        predicate(null, " Ali ");

        verify(cb).like(lowerEmail, lowerPattern, '\\');
    }

    private Predicate predicate(UserInvitationStatusType wanted, String query) {
        return UserInvitationSpecifications.forList(orgId, new UserInvitationFilter(wanted, query), NOW)
                .toPredicate(root, cq, cb);
    }
}
