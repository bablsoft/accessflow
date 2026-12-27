package com.bablsoft.accessflow.compliance.internal;

import com.bablsoft.accessflow.compliance.api.Approver;
import com.bablsoft.accessflow.compliance.api.ClassifiedAccessReportRow;
import com.bablsoft.accessflow.compliance.api.ComplianceReport;
import com.bablsoft.accessflow.compliance.api.DeploymentMetricsReportRow;
import com.bablsoft.accessflow.compliance.api.MatchedClassification;
import com.bablsoft.accessflow.compliance.api.RegulatoryAuditTrailRow;
import com.bablsoft.accessflow.compliance.api.RetentionAdherenceReportRow;
import com.bablsoft.accessflow.core.api.CsvCell;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.stream.Collectors;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Renders a {@link ComplianceReport} as an RFC 4180 CSV document (#459). Every cell is built by
 * {@link CsvCell}: names, email addresses and statement text as text, the rest as written.
 */
@Component
class ComplianceCsvWriter {

    private static final String MULTI_SEP = "; ";

    byte[] write(ComplianceReport report) {
        var sb = new StringBuilder();
        switch (report.type()) {
            case CLASSIFIED_ACCESS -> writeClassifiedAccess(sb, report.classifiedAccess());
            case REGULATORY_AUDIT_TRAIL -> writeAuditTrail(sb, report.auditTrail());
            case RETENTION_ADHERENCE -> writeRetentionAdherence(sb, report.retentionAdherence());
            case DEPLOYMENT_METRICS -> writeDeploymentMetrics(sb, report.deploymentMetrics());
        }
        return sb.toString().getBytes(UTF_8);
    }

    private void writeClassifiedAccess(StringBuilder sb, List<ClassifiedAccessReportRow> rows) {
        sb.append(CsvCell.verbatimRow("query_request_id", "datasource_id", "datasource_name",
                "submitter_email", "query_type", "referenced_tables", "matched_classifications",
                "rows_affected", "executed_at"));
        for (var row : rows) {
            sb.append(CsvCell.row(
                    CsvCell.of(row.queryRequestId()),
                    CsvCell.of(row.datasourceId()),
                    CsvCell.text(row.datasourceName()),
                    CsvCell.text(row.submitterEmail()),
                    CsvCell.of(row.queryType()),
                    CsvCell.text(String.join(MULTI_SEP, row.referencedTables())),
                    CsvCell.text(formatMatched(row.matched())),
                    CsvCell.of(row.rowsAffected()),
                    CsvCell.of(row.executedAt())));
        }
    }

    private void writeAuditTrail(StringBuilder sb, List<RegulatoryAuditTrailRow> rows) {
        sb.append(CsvCell.verbatimRow("query_request_id", "datasource_id", "datasource_name",
                "submitter_email", "query_type", "sql_text", "effective_sql", "approvers",
                "executed_at"));
        for (var row : rows) {
            sb.append(CsvCell.row(
                    CsvCell.of(row.queryRequestId()),
                    CsvCell.of(row.datasourceId()),
                    CsvCell.text(row.datasourceName()),
                    CsvCell.text(row.submitterEmail()),
                    CsvCell.of(row.queryType()),
                    CsvCell.text(row.sqlText()),
                    CsvCell.text(row.effectiveSql()),
                    CsvCell.text(formatApprovers(row.approvers())),
                    CsvCell.of(row.executedAt())));
        }
    }

    private void writeRetentionAdherence(StringBuilder sb, List<RetentionAdherenceReportRow> rows) {
        sb.append(CsvCell.verbatimRow("run_id", "datasource_id", "datasource_name", "kind", "action",
                "status", "method", "affected_rows", "policy_id", "deletion_request_id",
                "finished_at", "created_at"));
        for (var row : rows) {
            sb.append(CsvCell.row(
                    CsvCell.of(row.runId()),
                    CsvCell.of(row.datasourceId()),
                    CsvCell.text(row.datasourceName()),
                    // kind, action and status hold enum names, but arrive as strings: text all
                    // the same. method names a customer column.
                    CsvCell.text(row.kind()),
                    CsvCell.text(row.action()),
                    CsvCell.text(row.status()),
                    CsvCell.text(row.method()),
                    CsvCell.of(row.affectedRows()),
                    CsvCell.of(row.policyId()),
                    CsvCell.of(row.deletionRequestId()),
                    CsvCell.of(row.finishedAt()),
                    CsvCell.of(row.createdAt())));
        }
    }

    private void writeDeploymentMetrics(StringBuilder sb, List<DeploymentMetricsReportRow> rows) {
        sb.append(CsvCell.verbatimRow("pipeline_id", "pipeline_name", "environment_id",
                "environment_name", "deployments", "lead_time_p50_seconds", "lead_time_p95_seconds",
                "lead_time_source", "change_failure_rate", "failed", "rolled_back", "unreported",
                "time_to_restore_p50_seconds", "time_to_restore_p95_seconds", "open_incidents",
                "approval_latency_p50_seconds", "approval_latency_p95_seconds", "timeout_rate",
                "timed_out", "break_glass_count"));
        for (var row : rows) {
            sb.append(CsvCell.row(
                    CsvCell.of(row.pipelineId()),
                    CsvCell.text(row.pipelineName()),
                    CsvCell.of(row.environmentId()),
                    CsvCell.text(row.environmentName()),
                    CsvCell.of(row.deployments()),
                    CsvCell.of(row.leadTimeP50Seconds()),
                    CsvCell.of(row.leadTimeP95Seconds()),
                    // An enum name that arrives as a string: text all the same.
                    CsvCell.text(row.leadTimeSource()),
                    CsvCell.verbatim(decimal(row.changeFailureRate())),
                    CsvCell.of(row.failed()),
                    CsvCell.of(row.rolledBack()),
                    CsvCell.of(row.unreported()),
                    CsvCell.of(row.timeToRestoreP50Seconds()),
                    CsvCell.of(row.timeToRestoreP95Seconds()),
                    CsvCell.of(row.openIncidents()),
                    CsvCell.of(row.approvalLatencyP50Seconds()),
                    CsvCell.of(row.approvalLatencyP95Seconds()),
                    CsvCell.verbatim(decimal(row.timeoutRate())),
                    CsvCell.of(row.timedOut()),
                    CsvCell.of(row.breakGlassCount())));
        }
    }

    /** A rate as a plain decimal ({@code 0.125}) — never scientific notation or a percent. */
    static String decimal(Double value) {
        return value == null ? "" : BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
    }

    private static String formatMatched(List<MatchedClassification> matched) {
        return matched.stream()
                .map(m -> m.columnName() == null
                        ? m.tableName() + ":" + m.classification()
                        : m.tableName() + "." + m.columnName() + ":" + m.classification())
                .collect(Collectors.joining(MULTI_SEP));
    }

    private static String formatApprovers(List<Approver> approvers) {
        return approvers.stream()
                .map(a -> {
                    var name = a.displayName() == null ? a.email() : a.displayName();
                    return a.email() == null ? String.valueOf(name) : name + " <" + a.email() + ">";
                })
                .collect(Collectors.joining(MULTI_SEP));
    }
}
