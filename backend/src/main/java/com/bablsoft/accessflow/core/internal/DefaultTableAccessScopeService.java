package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.DatasourceUserPermissionView;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.RolePermissionResolver;
import com.bablsoft.accessflow.core.api.TableAccessScope;
import com.bablsoft.accessflow.core.api.TableAccessScopeService;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserView;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
class DefaultTableAccessScopeService implements TableAccessScopeService {

    private final UserQueryService userQueryService;
    private final RolePermissionResolver rolePermissionResolver;

    @Override
    public Optional<TableAccessScope> resolve(UUID userId, DatasourceUserPermissionView permission,
                                              boolean breakGlass) {
        var granted = permission == null ? null : TableAccessScope.of(permission);
        if (breakGlass) {
            return Optional.ofNullable(granted);
        }
        // An unrestricted grant answers the same for an administrator, so the role is only read
        // when it could change the outcome.
        if (granted != null && granted.isUnrestricted()) {
            return Optional.of(granted);
        }
        if (holdsQueryAdmin(userId)) {
            return Optional.of(TableAccessScope.unrestricted());
        }
        return Optional.ofNullable(granted);
    }

    private boolean holdsQueryAdmin(UUID userId) {
        return userQueryService.findById(userId)
                .filter(UserView::active)
                .map(user -> rolePermissionResolver.resolve(user.roleId(), user.role())
                        .contains(Permission.QUERY_ADMIN))
                .orElse(false);
    }
}
