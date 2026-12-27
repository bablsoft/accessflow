package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.core.api.CsvCell;
import com.bablsoft.accessflow.core.api.QueryListFilter;
import com.bablsoft.accessflow.core.api.QueryListItemView;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.workflow.api.QueryCsvExportService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;

@Service
@RequiredArgsConstructor
class DefaultQueryCsvExportService implements QueryCsvExportService {

    static final int MAX_EXPORT_ROWS = 50_000;

    private static final DateTimeFormatter FILENAME_TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    private static final String[] HEADER = {
            "id", "created_at", "query_type", "status", "ai_risk_level", "ai_risk_score",
            "datasource_id", "datasource_name", "submitter_email", "submitter_display_name"
    };

    private final QueryRequestLookupService queryRequestLookupService;

    @Override
    public CsvExport exportQueries(QueryListFilter filter) {
        boolean truncated = queryRequestLookupService.countForOrganization(filter) > MAX_EXPORT_ROWS;

        var buffer = new StringBuilder();
        buffer.append(CsvCell.verbatimRow(HEADER));
        queryRequestLookupService.streamForOrganization(filter, MAX_EXPORT_ROWS,
                view -> buffer.append(CsvCell.row(toRow(view))));

        var filename = "queries-" + FILENAME_TIMESTAMP.format(Instant.now()) + ".csv";
        return new CsvExport(buffer.toString().getBytes(StandardCharsets.UTF_8), filename, truncated);
    }

    private static List<CsvCell> toRow(QueryListItemView view) {
        return List.of(
                CsvCell.of(view.id()),
                CsvCell.of(view.createdAt()),
                CsvCell.of(view.queryType()),
                CsvCell.of(view.status()),
                CsvCell.of(view.aiRiskLevel()),
                CsvCell.of(view.aiRiskScore()),
                CsvCell.of(view.datasourceId()),
                CsvCell.text(view.datasourceName()),
                CsvCell.text(view.submittedByEmail()),
                CsvCell.text(view.submittedByDisplayName()));
    }
}
