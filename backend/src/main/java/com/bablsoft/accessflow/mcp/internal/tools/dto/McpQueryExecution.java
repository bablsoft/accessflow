package com.bablsoft.accessflow.mcp.internal.tools.dto;

import com.bablsoft.accessflow.workflow.api.QueryLifecycleService.ExecutionOutcome;

import java.util.UUID;

/** Outcome of the {@code execute_query} MCP tool; {@code status} is EXECUTED or FAILED. */
public record McpQueryExecution(UUID queryRequestId, String status, Long rowsAffected,
                                Integer durationMs) {

    public static McpQueryExecution from(ExecutionOutcome outcome) {
        return new McpQueryExecution(outcome.queryRequestId(), outcome.status().name(),
                outcome.rowsAffected(), outcome.durationMs());
    }
}
