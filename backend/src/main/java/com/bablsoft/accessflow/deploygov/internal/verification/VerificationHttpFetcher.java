package com.bablsoft.accessflow.deploygov.internal.verification;

import java.net.URI;
import java.util.Map;

/** Fetches a verification target through {@link VerificationTargetPolicy}; never throws. */
interface VerificationHttpFetcher {

    /**
     * {@code headers} carries a check's decrypted credential (#1333), or is empty. Neither a header
     * name nor a value ever appears in a failure reason or a log line.
     */
    FetchResult fetch(String checkName, URI uri, Map<String, String> headers);
}
