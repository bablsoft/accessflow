package com.bablsoft.accessflow.core.api;

import java.util.UUID;

/** The declined query or API request that a resubmission replaces (#1456). Display data only. */
public record ResubmissionSource(UUID id, QueryStatus status) {
}
