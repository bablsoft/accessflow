package com.bablsoft.accessflow.changeledger.api;

import com.bablsoft.accessflow.core.api.DbType;

/** The change ledger was enabled on a datasource whose engine it cannot record. */
public class ChangeLedgerUnsupportedEngineException extends ChangeLedgerException {

    private final DbType dbType;

    public ChangeLedgerUnsupportedEngineException(DbType dbType) {
        super("The change ledger does not support " + dbType);
        this.dbType = dbType;
    }

    public DbType dbType() {
        return dbType;
    }
}
