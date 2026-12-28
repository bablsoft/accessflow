package com.bablsoft.accessflow.apigov.events;

import java.util.UUID;

/** A reminder is due (#622), or was sent by the submitter (#1455), for an API request in review. */
public record ApiReviewNudgedEvent(UUID apiRequestId) {
}
