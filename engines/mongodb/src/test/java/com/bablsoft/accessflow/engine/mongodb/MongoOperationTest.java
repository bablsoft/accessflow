package com.bablsoft.accessflow.engine.mongodb;

import com.bablsoft.accessflow.core.api.QueryType;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;

import static org.assertj.core.api.Assertions.assertThat;

class MongoOperationTest {

    @Test
    void onlyPlainWritesCanShareABatch() {
        var batchable = EnumSet.noneOf(MongoOperation.class);
        for (var operation : MongoOperation.values()) {
            if (operation.isBatchable()) {
                batchable.add(operation);
            }
        }
        assertThat(batchable).containsExactlyInAnyOrder(
                MongoOperation.INSERT_ONE, MongoOperation.INSERT_MANY,
                MongoOperation.UPDATE_ONE, MongoOperation.UPDATE_MANY, MongoOperation.REPLACE_ONE,
                MongoOperation.DELETE_ONE, MongoOperation.DELETE_MANY);
    }

    @Test
    void findOneAndUpdateIsAWriteButNotBatchable() {
        // It returns a document, and MongoDB's own bulkWrite has no such operation.
        assertThat(MongoOperation.FIND_ONE_AND_UPDATE.isWrite()).isTrue();
        assertThat(MongoOperation.FIND_ONE_AND_UPDATE.isBatchable()).isFalse();
    }

    @Test
    void shellNamesRoundTripCaseInsensitively() {
        for (var operation : MongoOperation.values()) {
            assertThat(MongoOperation.fromShell(operation.shellName())).isEqualTo(operation);
            assertThat(MongoOperation.fromShell(operation.shellName().toUpperCase()))
                    .isEqualTo(operation);
        }
        assertThat(MongoOperation.fromShell("bulkWrite")).isNull();
        assertThat(MongoOperation.fromShell(null)).isNull();
    }

    @Test
    void operationsMapOntoTheHostQueryTypes() {
        assertThat(MongoOperation.FIND.queryType()).isEqualTo(QueryType.SELECT);
        assertThat(MongoOperation.FIND.isRead()).isTrue();
        assertThat(MongoOperation.INSERT_MANY.queryType()).isEqualTo(QueryType.INSERT);
        assertThat(MongoOperation.REPLACE_ONE.queryType()).isEqualTo(QueryType.UPDATE);
        assertThat(MongoOperation.DELETE_MANY.queryType()).isEqualTo(QueryType.DELETE);
        assertThat(MongoOperation.CREATE_INDEX.queryType()).isEqualTo(QueryType.DDL);
        assertThat(MongoOperation.CREATE_INDEX.isWrite()).isFalse();
        assertThat(MongoOperation.fromCommandKey("findAndModify"))
                .isEqualTo(MongoOperation.FIND_ONE_AND_UPDATE);
        assertThat(MongoOperation.fromCommandKey(null)).isNull();
    }
}
