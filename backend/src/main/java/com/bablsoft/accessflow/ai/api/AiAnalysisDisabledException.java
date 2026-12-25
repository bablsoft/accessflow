package com.bablsoft.accessflow.ai.api;

/**
 * Thrown when an analysis is asked for on a datasource or connector that has AI analysis switched
 * off. Synchronous endpoints answer HTTP 409 {@code AI_ANALYSIS_DISABLED}.
 */
public class AiAnalysisDisabledException extends AiAnalysisException {

    public AiAnalysisDisabledException(String message) {
        super(message);
    }
}
