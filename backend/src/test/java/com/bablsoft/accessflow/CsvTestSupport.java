package com.bablsoft.accessflow;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Reads RFC 4180 text back into records, so a test can assert on a cell as a reader gets it rather
 * than on how the writer happened to quote it.
 */
public final class CsvTestSupport {

    /** For {@code @MethodSource}: one argument per character of {@link #formulaLeads()}. */
    public static final String FORMULA_LEADS = "com.bablsoft.accessflow.CsvTestSupport#formulaLeads";

    private CsvTestSupport() {
    }

    /** What a cell must not begin with: a spreadsheet may read the rest of it as a formula. */
    public static Stream<String> formulaLeads() {
        return Stream.of("=", "+", "-", "@", "\t", "\r");
    }

    /** Every record of a UTF-8 {@code csv} document, each a list of decoded cells. */
    public static List<List<String>> records(byte[] csv) {
        return records(new String(csv, StandardCharsets.UTF_8));
    }

    /** Every record of {@code csv}, each a list of decoded cells. */
    public static List<List<String>> records(String csv) {
        var records = new ArrayList<List<String>>();
        var record = new ArrayList<String>();
        var cell = new StringBuilder();
        boolean quoted = false;
        int i = 0;
        while (i < csv.length()) {
            char c = csv.charAt(i);
            if (quoted) {
                if (c != '"') {
                    cell.append(c);
                } else if (i + 1 < csv.length() && csv.charAt(i + 1) == '"') {
                    cell.append('"');
                    i++;
                } else {
                    quoted = false;
                }
            } else if (c == '"' && cell.isEmpty()) {
                quoted = true;
            } else if (c == ',') {
                record.add(cell.toString());
                cell.setLength(0);
            } else if (c == '\r' && i + 1 < csv.length() && csv.charAt(i + 1) == '\n') {
                record.add(cell.toString());
                cell.setLength(0);
                records.add(List.copyOf(record));
                record.clear();
                i++;
            } else {
                cell.append(c);
            }
            i++;
        }
        if (!cell.isEmpty() || !record.isEmpty()) {
            record.add(cell.toString());
            records.add(List.copyOf(record));
        }
        return records;
    }
}
