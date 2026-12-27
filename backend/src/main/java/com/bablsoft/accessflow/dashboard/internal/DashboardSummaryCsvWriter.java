package com.bablsoft.accessflow.dashboard.internal;

import com.bablsoft.accessflow.core.api.CsvCell;
import com.bablsoft.accessflow.dashboard.api.DashboardWeeklySummary;
import org.springframework.stereotype.Component;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Renders a {@link DashboardWeeklySummary} as an RFC 4180 CSV (AF-498). Sectioned: report metadata,
 * headline metrics, status breakdown, risk breakdown. The user's email address and display name are
 * the only text cells.
 */
@Component
class DashboardSummaryCsvWriter {

    byte[] write(DashboardWeeklySummary summary) {
        var sb = new StringBuilder();
        sb.append(CsvCell.verbatimRow("section", "key", "value"));
        row(sb, "report", "type", CsvCell.verbatim("weekly_dashboard_summary"));
        row(sb, "report", "user_email", CsvCell.text(summary.userEmail()));
        row(sb, "report", "user_display_name", CsvCell.text(summary.userDisplayName()));
        row(sb, "report", "week_start", CsvCell.of(summary.weekStart()));
        row(sb, "report", "week_end", CsvCell.of(summary.weekEnd()));
        row(sb, "report", "generated_at", CsvCell.of(summary.generatedAt()));
        row(sb, "metrics", "total_queries", CsvCell.of(summary.totalQueries()));
        row(sb, "metrics", "pending_approvals", CsvCell.of(summary.pendingApprovals()));
        row(sb, "metrics", "open_anomalies", CsvCell.of(summary.openAnomalies()));
        row(sb, "metrics", "open_suggestions", CsvCell.of(summary.openSuggestions()));
        row(sb, "metrics", "open_deployments", CsvCell.of(summary.openDeployments()));
        row(sb, "metrics", "pending_deployment_approvals",
                CsvCell.of(summary.pendingDeploymentApprovals()));
        summary.statusBreakdown().forEach(
                c -> row(sb, "status_breakdown", c.status().name(), CsvCell.of(c.count())));
        summary.riskBreakdown().forEach(
                c -> row(sb, "risk_breakdown", c.riskLevel().name(), CsvCell.of(c.count())));
        return sb.toString().getBytes(UTF_8);
    }

    /** {@code section} and {@code key} are labels this writer defines. */
    private static void row(StringBuilder sb, String section, String key, CsvCell value) {
        sb.append(CsvCell.row(CsvCell.verbatim(section), CsvCell.verbatim(key), value));
    }
}
