package com.bablsoft.accessflow.core.api;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SavedViewListTest {

    // Stored in saved_views.list_key and sent by clients: a changed key orphans every view of the list.
    @Test
    void theKeysAreFixed() {
        assertThat(Arrays.stream(SavedViewList.values()).map(SavedViewList::key))
                .containsExactly("queries", "audit_log", "reviews_queries");
    }

    @ParameterizedTest
    @EnumSource(SavedViewList.class)
    void fromKeyFindsEveryList(SavedViewList list) {
        assertThat(SavedViewList.fromKey(list.key())).isEqualTo(list);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"QUERIES", "queries ", "datasources"})
    void fromKeyRefusesAnythingElse(String key) {
        assertThatThrownBy(() -> SavedViewList.fromKey(key))
                .isInstanceOfSatisfying(SavedViewInvalidException.class, ex ->
                        assertThat(ex.reason()).isEqualTo(SavedViewInvalidException.Reason.LIST_UNKNOWN));
    }
}
