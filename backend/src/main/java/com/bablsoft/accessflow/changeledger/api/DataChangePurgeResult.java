package com.bablsoft.accessflow.changeledger.api;

/** How many recorded statements lost their values, and how many rows those had. */
public record DataChangePurgeResult(long entries, long rows) {
}
