package com.bablsoft.accessflow.core.api;

/** How many AI analyses ran in a window, and how many of those failed. */
public record AiAnalysisFailureCounts(long total, long failed) {
}
