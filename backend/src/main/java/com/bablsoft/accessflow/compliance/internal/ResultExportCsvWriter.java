package com.bablsoft.accessflow.compliance.internal;

import com.bablsoft.accessflow.core.api.CsvCell;
import org.springframework.stereotype.Component;

import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Renders a persisted query-result snapshot as an RFC 4180 CSV document (#626). When the export
 * decision requires a watermark, the header/footer lines from
 * {@code compliance.api.ResultExportWatermark} are emitted as single-cell first/last records —
 * RFC 4180 has no comment syntax, and a single-cell row is the least intrusive representation.
 *
 * <p>The cells are the customer's data and the column names are whatever the statement called
 * them, so both are written as {@link CsvCell#text}: one that a spreadsheet could read as a formula
 * gets a single quote in front, and the file is no longer an exact copy of that cell.
 */
@Component
class ResultExportCsvWriter {

    byte[] write(List<String> columnNames, List<List<Object>> rows, String watermarkHeader,
                 String watermarkFooter) {
        var sb = new StringBuilder();
        if (watermarkHeader != null) {
            sb.append(CsvCell.row(CsvCell.text(watermarkHeader)));
        }
        sb.append(CsvCell.row(columnNames.stream().map(CsvCell::text).toList()));
        for (var row : rows) {
            sb.append(CsvCell.row(row.stream().map(ResultExportCsvWriter::cell).toList()));
        }
        if (watermarkFooter != null) {
            sb.append(CsvCell.row(CsvCell.text(watermarkFooter)));
        }
        return sb.toString().getBytes(UTF_8);
    }

    /** A number or a boolean is written as it is; anything else is text. */
    private static CsvCell cell(Object value) {
        return switch (value) {
            case null -> CsvCell.text(null);
            case Number number -> CsvCell.of(number);
            case Boolean flag -> CsvCell.of(flag);
            default -> CsvCell.text(value.toString());
        };
    }
}
