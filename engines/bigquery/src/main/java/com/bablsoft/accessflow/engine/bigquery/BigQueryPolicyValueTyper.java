package com.bablsoft.accessflow.engine.bigquery;

import com.bablsoft.accessflow.core.api.EngineMessages;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.bablsoft.accessflow.engine.bigquery.BigQueryClientFactory.ProjectTarget;
import com.google.cloud.bigquery.BigQuery;
import com.google.cloud.bigquery.BigQueryException;
import com.google.cloud.bigquery.Field;
import com.google.cloud.bigquery.FieldList;
import com.google.cloud.bigquery.QueryParameterValue;
import com.google.cloud.bigquery.StandardSQLTypeName;
import com.google.cloud.bigquery.TableId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Turns the values a row-security rewrite bound into typed query parameters. A policy value is
 * always text, and GoogleSQL coerces a STRING parameter to a date or time type only: against an
 * {@code INT64}, {@code FLOAT64}, {@code NUMERIC}, {@code BIGNUMERIC}, {@code BOOL} or
 * {@code BYTES} column the statement is refused. A {@code BYTES} column is compared with the
 * UTF-8 bytes of the text, as {@code CAST(text AS BYTES)} reads it; bytes that are not text
 * cannot be written as a policy value, and text written like a hexadecimal constant is refused. So the type of each compared column is read from the table's schema (one
 * {@code tables.get} per statement that binds a value) and the value is sent as that type.
 *
 * <p>A value that is not one of the column's type is refused before anything runs
 * ({@code error.row_security_bigquery_value_type}). When the schema cannot be read, or the column
 * is not a scalar in it, the value stays text and the server decides — it compares text with text
 * and refuses everything else, so nothing is shown that the policy does not allow.
 */
class BigQueryPolicyValueTyper {

    private static final Logger log = LoggerFactory.getLogger(BigQueryPolicyValueTyper.class);
    private static final Pattern HEX_CONSTANT = Pattern.compile("0[xX][0-9a-fA-F]*");

    private final EngineMessages messages;

    BigQueryPolicyValueTyper(EngineMessages messages) {
        this.messages = messages;
    }

    List<QueryParameterValue> type(BigQuery client, ProjectTarget target,
                                   BigQueryRowSecurityApplier.Applied applied) {
        var values = applied.parameters();
        if (values.isEmpty()) {
            return List.of();
        }
        var columns = applied.parameterColumns();
        boolean anyText = values.stream().anyMatch(String.class::isInstance);
        var schema = anyText && columns.size() == values.size()
                ? schema(client, target, applied.targetPath()) : null;
        var typed = new ArrayList<QueryParameterValue>(values.size());
        for (int i = 0; i < values.size(); i++) {
            var value = values.get(i);
            var field = schema != null && value instanceof String ? field(schema, columns.get(i)) : null;
            typed.add(field == null
                    ? untyped(value)
                    : typed((String) value, field, applied.targetPath(), columns.get(i)));
        }
        return List.copyOf(typed);
    }

    // ---- schema lookup --------------------------------------------------------------------------

    private static FieldList schema(BigQuery client, ProjectTarget target, String targetPath) {
        var tableId = tableId(target, targetPath);
        if (tableId == null) {
            return null;
        }
        try {
            var table = client.getTable(tableId);
            var schema = table == null ? null : table.getDefinition().getSchema();
            return schema == null ? null : schema.getFields();
        } catch (BigQueryException ex) {
            // The account may query the table without being allowed to read its metadata.
            log.debug("Could not read the schema of {}; row-security values stay text: {}",
                    tableId, ex.getMessage());
            return null;
        }
    }

    /** {@code table}, {@code dataset.table} or {@code project.dataset.table}; anything else is unknown. */
    private static TableId tableId(ProjectTarget target, String targetPath) {
        if (targetPath == null || targetPath.isBlank()) {
            return null;
        }
        var segments = targetPath.split("\\.");
        return switch (segments.length) {
            case 1 -> target.defaultDataset() == null || target.defaultDataset().isBlank()
                    ? null
                    : TableId.of(target.projectId(), target.defaultDataset(), segments[0]);
            case 2 -> TableId.of(target.projectId(), segments[0], segments[1]);
            case 3 -> TableId.of(segments[0], segments[1], segments[2]);
            default -> null;
        };
    }

    /** The scalar field a dotted column path names, or {@code null}. Names match in any case. */
    private static Field field(FieldList fields, String column) {
        Field found = null;
        var level = fields;
        for (var segment : column.replace("`", "").split("\\.")) {
            found = null;
            if (level != null) {
                for (var candidate : level) {
                    if (candidate.getName().equalsIgnoreCase(segment)) {
                        found = candidate;
                        break;
                    }
                }
            }
            if (found == null || found.getMode() == Field.Mode.REPEATED) {
                return null;
            }
            level = found.getSubFields();
        }
        return found;
    }

    // ---- value conversion -----------------------------------------------------------------------

    private QueryParameterValue typed(String text, Field field, String table, String column) {
        var type = field.getType() == null ? null : field.getType().getStandardType();
        if (type == null) {
            return QueryParameterValue.string(text);
        }
        try {
            return switch (type) {
                case INT64 -> QueryParameterValue.int64(Long.valueOf(text));
                case FLOAT64 -> QueryParameterValue.float64(toDouble(text));
                case NUMERIC -> QueryParameterValue.numeric(toDecimal(text));
                case BIGNUMERIC -> QueryParameterValue.bigNumeric(toDecimal(text));
                case BOOL -> QueryParameterValue.bool(toBoolean(text));
                case BYTES -> QueryParameterValue.bytes(toBytes(text));
                // STRING compares as text; the server coerces a STRING parameter to DATE,
                // DATETIME, TIME and TIMESTAMP itself and refuses it for every other type.
                default -> QueryParameterValue.string(text);
            };
        } catch (IllegalArgumentException ex) {
            throw new UnrewritableRowSecurityException(messages.get(
                    "error.row_security_bigquery_value_type", table, column, type.name()));
        }
    }

    /**
     * What {@code CAST(text AS BYTES)} gives: the UTF-8 bytes of the text. A value written like a
     * hexadecimal constant ({@code 0xCAFE}) may as well be meant as those two bytes; under a
     * negated or range policy the wrong reading passes rows, so it is refused.
     */
    private static byte[] toBytes(String text) {
        if (HEX_CONSTANT.matcher(text).matches()) {
            throw new IllegalArgumentException(text);
        }
        try {
            var encoded = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(text));
            var bytes = new byte[encoded.remaining()];
            encoded.get(bytes);
            return bytes;
        } catch (CharacterCodingException ex) {
            throw new IllegalArgumentException(text, ex);
        }
    }

    /** A plain decimal: {@link BigDecimal#toString} writes a negative scale as an exponent. */
    private static BigDecimal toDecimal(String text) {
        var decimal = new BigDecimal(text);
        return decimal.scale() < 0 ? decimal.setScale(0) : decimal;
    }

    /** A finite number; {@code NaN} and the infinities are no value a policy can mean. */
    private static Double toDouble(String text) {
        double value = new BigDecimal(text).doubleValue();
        if (Double.isInfinite(value)) {
            throw new IllegalArgumentException(text);
        }
        return value;
    }

    private static Boolean toBoolean(String text) {
        if (text.equalsIgnoreCase("true") || text.equalsIgnoreCase("false")) {
            return Boolean.valueOf(text);
        }
        throw new IllegalArgumentException(text);
    }

    /** By the value's own Java type — what a caller that already holds a typed value gets. */
    private static QueryParameterValue untyped(Object value) {
        return switch (value) {
            case Boolean b -> QueryParameterValue.bool(b);
            case Integer i -> QueryParameterValue.int64(i);
            case Long l -> QueryParameterValue.int64(l);
            case Short s -> QueryParameterValue.int64((long) s);
            case Byte b -> QueryParameterValue.int64((long) b);
            case Double d -> QueryParameterValue.float64(d);
            case Float f -> QueryParameterValue.float64(f);
            case BigDecimal d -> QueryParameterValue.numeric(d);
            case Number n -> QueryParameterValue.numeric(new BigDecimal(n.toString()));
            default -> QueryParameterValue.string(String.valueOf(value));
        };
    }
}
