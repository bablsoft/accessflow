package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.security.api.JwtClaims;

/** Who counts as an administrator for the {@code restrict_admins} switch. */
final class AdminCheck {

    private AdminCheck() {
    }

    static boolean isAdmin(JwtClaims claims) {
        return claims != null && (claims.role() == UserRoleType.ADMIN || claims.platformAdmin());
    }
}
