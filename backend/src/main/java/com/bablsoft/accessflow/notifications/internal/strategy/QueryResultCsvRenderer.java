package com.bablsoft.accessflow.notifications.internal.strategy;

import com.bablsoft.accessflow.compliance.api.ExportDecision;
import com.bablsoft.accessflow.compliance.api.ResultExportWatermark;
import com.bablsoft.accessflow.core.api.CsvCell;
import com.bablsoft.accessflow.core.api.QueryResultPersistenceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Optional;
import java.util.UUID;

/**
 * Renders a query's persisted result snapshot as an RFC 4180 CSV for email attachment (#627 —
 * recurring occurrence result delivery). Values come from {@code query_request_results}, which is
 * already post-mask (restricted columns stored as {@code ***}), so the attachment can never leak a
 * value the in-app results table would have hidden. Row-capped at {@link #MAX_ATTACHMENT_ROWS}
 * with a trailing note row, mirroring the query-list CSV export's cap-and-flag convention.
 *
 * <p>The cells are the customer's data and the column names are whatever the statement called
 * them, so both are written as {@link CsvCell#text}: one that a spreadsheet could read as a formula
 * gets a single quote in front.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class QueryResultCsvRenderer {

    static final int MAX_ATTACHMENT_ROWS = 10_000;

    private final QueryResultPersistenceService queryResultPersistenceService;
    private final ObjectMapper objectMapper;

    public record Csv(byte[] content, String filename, long rowCount, boolean truncated) {
    }

    /**
     * Renders the stored result governed by the recipient's export decision (#626): the row cap
     * is the minimum of {@link #MAX_ATTACHMENT_ROWS} and the decision's cap, and a
     * WATERMARK/ROW_CAP decision stamps the {@code ResultExportWatermark} header/footer records
     * onto the CSV (single-cell first/last rows, matching the export endpoint's CSV shape).
     *
     * @return the rendered CSV, or empty when the query has no stored result snapshot (non-SELECT
     *         occurrences, failed executions) or the stored JSON cannot be parsed.
     */
    public Optional<Csv> render(UUID queryRequestId, ExportDecision decision,
                                String recipientEmail, Instant timestamp) {
        var snapshot = queryResultPersistenceService.find(queryRequestId).orElse(null);
        if (snapshot == null) {
            return Optional.empty();
        }
        int rowCap = decision.rowCap() != null
                ? Math.min(decision.rowCap(), MAX_ATTACHMENT_ROWS)
                : MAX_ATTACHMENT_ROWS;
        try {
            JsonNode columns = objectMapper.readTree(snapshot.columnsJson());
            JsonNode rows = objectMapper.readTree(snapshot.rowsJson());
            var sb = new StringBuilder();
            if (decision.watermark()) {
                sb.append(CsvCell.row(CsvCell.text(ResultExportWatermark.header(recipientEmail,
                        timestamp, queryRequestId))));
            }
            var header = new ArrayList<CsvCell>(columns.size());
            for (JsonNode column : columns) {
                header.add(CsvCell.text(column.path("name").asString()));
            }
            sb.append(CsvCell.row(header));
            int written = 0;
            boolean truncated = false;
            for (JsonNode row : rows) {
                if (written >= rowCap) {
                    truncated = true;
                    sb.append(CsvCell.row(
                            CsvCell.verbatim("… truncated at " + rowCap + " rows")));
                    break;
                }
                var cells = new ArrayList<CsvCell>(row.size());
                for (JsonNode cell : row) {
                    cells.add(toCell(cell));
                }
                sb.append(CsvCell.row(cells));
                written++;
            }
            if (decision.watermark()) {
                // Cap provenance names the applied cap (policy cap or the attachment ceiling,
                // whichever bound) — and only when the attachment was actually truncated.
                sb.append(CsvCell.row(CsvCell.text(ResultExportWatermark.footer(written,
                        truncated ? rowCap : null))));
            }
            return Optional.of(new Csv(sb.toString().getBytes(StandardCharsets.UTF_8),
                    "results-" + queryRequestId + ".csv", written,
                    truncated || snapshot.truncated()));
        } catch (RuntimeException ex) {
            log.error("Failed to render results CSV for query {}", queryRequestId, ex);
            return Optional.empty();
        }
    }

    /**
     * Scalar cells render bare; nested structures (document engines) as raw JSON. A number or a
     * boolean is written as it is; anything else is text.
     */
    private static CsvCell toCell(JsonNode cell) {
        if (cell.isNull()) {
            return CsvCell.text(null);
        }
        if (cell.isNumber() || cell.isBoolean()) {
            return CsvCell.verbatim(cell.asString());
        }
        return CsvCell.text(cell.isValueNode() ? cell.asString() : cell.toString());
    }
}
