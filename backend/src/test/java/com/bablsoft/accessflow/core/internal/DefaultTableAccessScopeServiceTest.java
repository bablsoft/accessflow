package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionView;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.RolePermissionResolver;
import com.bablsoft.accessflow.core.api.TableAccessScope;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DefaultTableAccessScopeServiceTest {

    private final UserQueryService userQueryService = mock(UserQueryService.class);
    private final RolePermissionResolver rolePermissionResolver = mock(RolePermissionResolver.class);
    private final UUID userId = UUID.randomUUID();
    private final UUID roleId = UUID.randomUUID();

    private DefaultTableAccessScopeService service;

    @BeforeEach
    void setUp() {
        service = new DefaultTableAccessScopeService(userQueryService, rolePermissionResolver);
    }

    @Test
    void aRestrictedGrantIsTheScopeOfAnOrdinarySubmitter() {
        givenUser(true, Set.of(Permission.QUERY_SUBMIT_SELECT));

        var scope = service.resolve(userId, restricted(), false);

        assertThat(scope).contains(new TableAccessScope(List.of("shop"), List.of(), List.of(),
                List.of("shop.salaries")));
    }

    @Test
    void anUnrestrictedGrantIsAnsweredWithoutReadingTheRole() {
        var scope = service.resolve(userId, unrestrictedGrant(), false);

        assertThat(scope).contains(TableAccessScope.unrestricted());
        verifyNoInteractions(userQueryService, rolePermissionResolver);
    }

    @Test
    void aQueryAdminIsNotBoundByTheirOwnRestrictedGrant() {
        givenUser(true, Set.of(Permission.QUERY_ADMIN));

        assertThat(service.resolve(userId, restricted(), false))
                .contains(TableAccessScope.unrestricted());
    }

    @Test
    void aQueryAdminWithoutAGrantIsUnrestricted() {
        givenUser(true, Set.of(Permission.QUERY_ADMIN));

        assertThat(service.resolve(userId, null, false)).contains(TableAccessScope.unrestricted());
    }

    @Test
    void noGrantAndNoAdminRoleEstablishesNoScope() {
        givenUser(true, Set.of(Permission.QUERY_SUBMIT_SELECT));

        assertThat(service.resolve(userId, null, false)).isEmpty();
    }

    @Test
    void anInactiveAdminIsNotTreatedAsAnAdmin() {
        givenUser(false, Set.of(Permission.QUERY_ADMIN));

        assertThat(service.resolve(userId, null, false)).isEmpty();
    }

    @Test
    void aMissingUserEstablishesNoScope() {
        when(userQueryService.findById(userId)).thenReturn(Optional.empty());

        assertThat(service.resolve(userId, null, false)).isEmpty();
    }

    @Test
    void breakGlassBindsAnAdminToTheGrant() {
        var scope = service.resolve(userId, restricted(), true);

        assertThat(scope).contains(TableAccessScope.of(restricted()));
        verifyNoInteractions(userQueryService, rolePermissionResolver);
    }

    @Test
    void breakGlassWithoutAGrantEstablishesNoScope() {
        assertThat(service.resolve(userId, null, true)).isEmpty();
        verifyNoInteractions(userQueryService, rolePermissionResolver);
    }

    private void givenUser(boolean active, Set<Permission> permissions) {
        var user = new UserView(userId, "reader@example.com", "Reader", UserRoleType.ANALYST, roleId,
                "Analyst", UUID.randomUUID(), active, AuthProviderType.LOCAL, null, null, "en", false,
                false, Instant.EPOCH, null, Instant.EPOCH, null);
        when(userQueryService.findById(userId)).thenReturn(Optional.of(user));
        when(rolePermissionResolver.resolve(roleId, UserRoleType.ANALYST)).thenReturn(permissions);
    }

    private DatasourceUserPermissionView restricted() {
        return permission(List.of("shop"), List.of("shop.salaries"));
    }

    private DatasourceUserPermissionView unrestrictedGrant() {
        return permission(List.of(), List.of());
    }

    private DatasourceUserPermissionView permission(List<String> allowedSchemas,
                                                    List<String> deniedTables) {
        return new DatasourceUserPermissionView(UUID.randomUUID(), userId, UUID.randomUUID(), true,
                false, false, false, allowedSchemas, List.of(), List.of(), List.of(), List.of(),
                deniedTables, List.of(), null, null);
    }
}
