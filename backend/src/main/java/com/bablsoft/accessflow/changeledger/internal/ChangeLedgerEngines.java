package com.bablsoft.accessflow.changeledger.internal;

import com.bablsoft.accessflow.core.api.DbType;

import java.util.Set;

/**
 * Engines whose changed rows can be read back around the statement on the same connection. An
 * allow-list, so a new {@link DbType} stays off until it has been tested against a real server.
 */
final class ChangeLedgerEngines {

    private static final Set<DbType> SUPPORTED = Set.of(DbType.POSTGRESQL, DbType.MYSQL, DbType.MARIADB);

    private ChangeLedgerEngines() {
    }

    static boolean supports(DbType dbType) {
        return SUPPORTED.contains(dbType);
    }
}
