package com.bablsoft.accessflow.core.api;

import java.util.Arrays;

/** A list that can have saved views (#1505). A new list is one more constant; it needs no migration. */
public enum SavedViewList {

    QUERIES("queries"),
    AUDIT_LOG("audit_log"),
    REVIEWS_QUERIES("reviews_queries");

    private final String key;

    SavedViewList(String key) {
        this.key = key;
    }

    /** The name of the list on the wire and in the database. */
    public String key() {
        return key;
    }

    /** @throws SavedViewInvalidException if no list has this key */
    public static SavedViewList fromKey(String key) {
        return Arrays.stream(values()).filter(list -> list.key.equals(key)).findFirst()
                .orElseThrow(() -> new SavedViewInvalidException(SavedViewInvalidException.Reason.LIST_UNKNOWN));
    }
}
