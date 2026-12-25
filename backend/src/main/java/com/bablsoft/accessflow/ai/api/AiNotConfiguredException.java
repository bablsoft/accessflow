package com.bablsoft.accessflow.ai.api;

/**
 * Thrown when an analysis is asked for and there is no AI configuration to run it: none is bound to
 * the target, or the bound one no longer exists. An {@link AiAnalysisException}, so every async
 * analysis path already turns it into a failed analysis and the request moves on to human review.
 * Synchronous endpoints answer HTTP 409 {@code AI_NOT_CONFIGURED}.
 */
public class AiNotConfiguredException extends AiAnalysisException {

    public AiNotConfiguredException(String message) {
        super(message);
    }
}
