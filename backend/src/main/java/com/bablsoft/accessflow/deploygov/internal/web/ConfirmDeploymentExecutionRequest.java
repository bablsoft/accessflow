package com.bablsoft.accessflow.deploygov.internal.web;

/**
 * Optional body of {@code POST /deployment-requests/{id}/confirm-execution} (#1032). Boxed: a CI
 * payload that omits the field — or sends no body at all — keeps the pre-#1032 behaviour.
 */
public record ConfirmDeploymentExecutionRequest(Boolean executeLinkedQueries) {

    boolean executeLinkedQueriesRequested() {
        return Boolean.TRUE.equals(executeLinkedQueries);
    }
}
