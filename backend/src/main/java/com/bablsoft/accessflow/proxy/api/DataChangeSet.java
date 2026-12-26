package com.bablsoft.accessflow.proxy.api;

import com.bablsoft.accessflow.core.api.DataChangeOrigin;
import com.bablsoft.accessflow.core.api.DbType;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Everything one execution changed, in statement order (#1656): the statements that were recorded
 * and those that ran without being recorded.
 */
public record DataChangeSet(DataChangeOrigin origin, UUID datasourceId, DbType dbType,
                            List<DataChange> changes, List<UnrecordedDataChange> unrecorded) {

    public DataChangeSet {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(datasourceId, "datasourceId");
        Objects.requireNonNull(dbType, "dbType");
        changes = List.copyOf(changes);
        unrecorded = List.copyOf(unrecorded);
        if (changes.isEmpty() && unrecorded.isEmpty()) {
            throw new IllegalArgumentException("a change set must not be empty");
        }
    }
}
