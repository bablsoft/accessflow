package com.bablsoft.accessflow.proxy.api;

import com.bablsoft.accessflow.core.api.DataChangeOrigin;
import com.bablsoft.accessflow.core.api.DbType;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

class DataChangeSetTest {

    private final DataChangeOrigin origin = new DataChangeOrigin(UUID.randomUUID(),
            DataChangeOrigin.Kind.QUERY_REQUEST, UUID.randomUUID());

    @Test
    void aSetWithoutChangesIsRefused() {
        assertThatIllegalArgumentException().isThrownBy(
                () -> new DataChangeSet(origin, UUID.randomUUID(), DbType.POSTGRESQL, List.of(),
                        List.of()));
    }

    @Test
    void anOriginNeedsAllItsParts() {
        assertThatNullPointerException().isThrownBy(
                () -> new DataChangeOrigin(null, DataChangeOrigin.Kind.QUERY_REQUEST, UUID.randomUUID()));
        assertThatNullPointerException().isThrownBy(
                () -> new DataChangeOrigin(UUID.randomUUID(), null, UUID.randomUUID()));
        assertThatNullPointerException().isThrownBy(
                () -> new DataChangeOrigin(UUID.randomUUID(), DataChangeOrigin.Kind.QUERY_REQUEST, null));
    }

    @Test
    void rowsKeepSqlNullsAndAreCopied() {
        var before = new ArrayList<>(Arrays.asList("1", null));
        var row = new DataChange.Row(before, null, List.of());
        before.clear();

        assertThat(row.before()).containsExactly("1", null);
        assertThat(row.after()).isNull();
        assertThat(new DataChange.Row(List.of("1"), Arrays.asList("1", null), List.of()).after())
                .containsExactly("1", null);
    }

    @Test
    void aSetOfUnrecordedStatementsIsEnough() {
        var unrecorded = new UnrecordedDataChange(0, "users", DataChangeOperation.UPDATE, 1,
                DataChangeUnrecordedReason.UPSERT);

        assertThat(new DataChangeSet(origin, UUID.randomUUID(), DbType.POSTGRESQL, List.of(),
                List.of(unrecorded)).unrecorded()).containsExactly(unrecorded);
    }
}
