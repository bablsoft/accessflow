package com.bablsoft.accessflow.proxy.api;

import java.util.Optional;
import java.util.UUID;

/**
 * Where the executor puts the row values a statement changed (#1656). Declared here and implemented
 * by the {@code changeledger} module, so the proxy knows nothing about how they are stored.
 *
 * <p>The customer database and the store cannot commit together, so a change set is stored in two
 * steps around the customer commit: {@link #prepare} before it, {@link #confirm} after it. A set
 * that was prepared and neither confirmed nor discarded is one whose outcome is not known, and is
 * kept as exactly that.
 */
public interface DataChangeRecorder {

    /** The recording policy of a datasource, or empty when its changes are not recorded. */
    Optional<DataChangePolicy> policyFor(UUID datasourceId);

    /**
     * Stores a change set durably, whatever transaction the caller is in, and returns its id. When
     * this throws, nothing was stored and the caller must not commit.
     */
    UUID prepare(DataChangeSet changeSet);

    /** The customer database committed the change set. */
    void confirm(UUID changeSetId);

    /** The customer database certainly did not commit the change set: it is removed. */
    void discard(UUID changeSetId);
}
