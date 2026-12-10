package com.bablsoft.accessflow.ai.internal;

/** Langfuse accepted the request but reported that it dropped some or all of the trace. */
class LangfuseIngestionException extends RuntimeException {

    LangfuseIngestionException(String message) {
        super(message);
    }
}
