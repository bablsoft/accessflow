package com.bablsoft.accessflow.access.internal;

import com.bablsoft.accessflow.access.api.AccessPermissionOutcome;

/**
 * {@code ended} is {@code false} when the request was not APPROVED; {@code permission} then describes
 * what the requester holds now.
 */
record GrantEndResult(boolean ended, AccessPermissionOutcome permission) {
}
