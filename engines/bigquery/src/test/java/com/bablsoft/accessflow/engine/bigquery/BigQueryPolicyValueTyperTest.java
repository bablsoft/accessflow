package com.bablsoft.accessflow.engine.bigquery;

import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.bablsoft.accessflow.engine.bigquery.BigQueryClientFactory.ProjectTarget;
import com.google.cloud.bigquery.BigQuery;
import com.google.cloud.bigquery.BigQueryException;
import com.google.cloud.bigquery.Field;
import com.google.cloud.bigquery.QueryParameterValue;
import com.google.cloud.bigquery.Schema;
import com.google.cloud.bigquery.StandardSQLTypeName;
import com.google.cloud.bigquery.StandardTableDefinition;
import com.google.cloud.bigquery.Table;
import com.google.cloud.bigquery.TableId;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class BigQueryPolicyValueTyperTest {

    private static final ProjectTarget TARGET = new ProjectTarget("proj", "ds");
    private static final Schema SCHEMA = Schema.of(
            Field.of("level", StandardSQLTypeName.INT64),
            Field.of("ratio", StandardSQLTypeName.FLOAT64),
            Field.of("price", StandardSQLTypeName.NUMERIC),
            Field.of("total", StandardSQLTypeName.BIGNUMERIC),
            Field.of("active", StandardSQLTypeName.BOOL),
            Field.of("tenant", StandardSQLTypeName.STRING),
            Field.of("day", StandardSQLTypeName.DATE),
            Field.of("seen", StandardSQLTypeName.TIMESTAMP),
            Field.of("raw", StandardSQLTypeName.BYTES),
            Field.newBuilder("scores", StandardSQLTypeName.INT64)
                    .setMode(Field.Mode.REPEATED).build(),
            Field.of("info", StandardSQLTypeName.STRUCT,
                    Field.of("rank", StandardSQLTypeName.INT64),
                    Field.of("zone", StandardSQLTypeName.STRING)),
            Field.newBuilder("visits", StandardSQLTypeName.STRUCT,
                            Field.of("count", StandardSQLTypeName.INT64))
                    .setMode(Field.Mode.REPEATED).build());

    private final BigQuery client = mock(BigQuery.class);
    private final BigQueryPolicyValueTyper typer =
            new BigQueryPolicyValueTyper(TestMessages.keyEcho());

    private static BigQueryRowSecurityApplier.Applied applied(String targetPath,
                                                              List<String> columns,
                                                              List<Object> values) {
        return new BigQueryRowSecurityApplier.Applied("SELECT 1", values, Set.of(), false,
                targetPath, columns);
    }

    private void tableHasSchema(Schema schema) {
        var table = mock(Table.class);
        when(table.getDefinition()).thenReturn(StandardTableDefinition.of(schema));
        when(client.getTable(any(TableId.class))).thenReturn(table);
    }

    private QueryParameterValue one(String column, String value) {
        return typer.type(client, TARGET, applied("users", List.of(column), List.of(value)))
                .getFirst();
    }

    @Test
    void nothingBoundMeansNoLookup() {
        var typed = typer.type(client, TARGET,
                new BigQueryRowSecurityApplier.Applied("SELECT 1", List.of(), Set.of(), false));

        assertThat(typed).isEmpty();
        verifyNoInteractions(client);
    }

    @Test
    void aValueIsSentAsTheTypeOfItsColumn() {
        tableHasSchema(SCHEMA);

        assertThat(one("level", "5")).isEqualTo(QueryParameterValue.int64(5L));
        assertThat(one("level", "-12")).isEqualTo(QueryParameterValue.int64(-12L));
        assertThat(one("ratio", "2.5")).isEqualTo(QueryParameterValue.float64(2.5));
        assertThat(one("price", "20.20"))
                .isEqualTo(QueryParameterValue.numeric(new BigDecimal("20.20")));
        assertThat(one("total", "7"))
                .isEqualTo(QueryParameterValue.bigNumeric(new BigDecimal("7")));
        assertThat(one("active", "TRUE")).isEqualTo(QueryParameterValue.bool(true));
        assertThat(one("active", "false")).isEqualTo(QueryParameterValue.bool(false));
        assertThat(one("tenant", "acme")).isEqualTo(QueryParameterValue.string("acme"));
    }

    @Test
    void aDecimalIsWrittenWithoutAnExponent() {
        tableHasSchema(SCHEMA);

        assertThat(one("price", "1e3").getValue()).isEqualTo("1000");
        assertThat(one("total", "2E+2").getValue()).isEqualTo("200");
    }

    @Test
    void aDateOrTimeColumnKeepsTextForTheServerToConvert() {
        tableHasSchema(SCHEMA);

        assertThat(one("day", "2024-01-02")).isEqualTo(QueryParameterValue.string("2024-01-02"));
        assertThat(one("seen", "2024-01-02T00:00:00Z"))
                .isEqualTo(QueryParameterValue.string("2024-01-02T00:00:00Z"));
    }

    /** As {@code CAST(text AS BYTES)} reads it: the UTF-8 bytes of the text. */
    @Test
    void aBytesColumnTakesTheBytesOfTheText() {
        tableHasSchema(SCHEMA);

        assertThat(one("raw", "abc")).isEqualTo(QueryParameterValue.bytes(new byte[] {97, 98, 99}));
        assertThat(one("raw", "abc").getType()).isEqualTo(StandardSQLTypeName.BYTES);
        assertThat(one("raw", "\u00e9")).isEqualTo(
                QueryParameterValue.bytes(new byte[] {(byte) 0xC3, (byte) 0xA9}));
        assertThat(one("raw", "")).isEqualTo(QueryParameterValue.bytes(new byte[0]));
    }

    /**
     * Text written like a hexadecimal constant may be meant as those bytes, and text that is no
     * UTF-8 has no bytes to compare.
     */
    @Test
    void bytesThatCouldBeReadTwoWaysAreRefused() {
        tableHasSchema(SCHEMA);

        for (var value : List.of("0xCAFE", "0Xcafe", "0x", "\uD83D")) {
            assertThatThrownBy(() -> one("raw", value)).as(value)
                    .isInstanceOf(UnrewritableRowSecurityException.class)
                    .hasMessageContaining("error.row_security_bigquery_value_type")
                    .hasMessageContaining("BYTES");
        }
        assertThat(one("raw", "0xZZ").getType()).isEqualTo(StandardSQLTypeName.BYTES);
        assertThat(one("raw", "x0CAFE").getType()).isEqualTo(StandardSQLTypeName.BYTES);
    }

    @Test
    void theColumnIsFoundInAnyCaseAndThroughAStruct() {
        tableHasSchema(SCHEMA);

        assertThat(one("LEVEL", "5")).isEqualTo(QueryParameterValue.int64(5L));
        assertThat(one("info.rank", "3")).isEqualTo(QueryParameterValue.int64(3L));
        assertThat(one("`Info`.`Zone`", "eu")).isEqualTo(QueryParameterValue.string("eu"));
    }

    @Test
    void aColumnThatIsNoScalarInTheSchemaKeepsText() {
        tableHasSchema(SCHEMA);

        assertThat(one("missing", "5")).isEqualTo(QueryParameterValue.string("5"));
        assertThat(one("scores", "5")).isEqualTo(QueryParameterValue.string("5"));
        assertThat(one("visits.count", "5")).isEqualTo(QueryParameterValue.string("5"));
        assertThat(one("level.deeper", "5")).isEqualTo(QueryParameterValue.string("5"));
        assertThat(one("info.missing", "5")).isEqualTo(QueryParameterValue.string("5"));
    }

    @Test
    void aValueThatIsNotOneOfTheColumnsTypeIsRefused() {
        tableHasSchema(SCHEMA);

        for (var value : List.of("acme", "5.5", "5 ", "", "9223372036854775808")) {
            assertThatThrownBy(() -> one("level", value))
                    .as("level = '%s'", value)
                    .isInstanceOf(UnrewritableRowSecurityException.class)
                    .hasMessage("error.row_security_bigquery_value_type [users, level, INT64]");
        }
        for (var value : List.of("NaN", "Infinity", "1e999", "x")) {
            assertThatThrownBy(() -> one("ratio", value))
                    .as("ratio = '%s'", value)
                    .isInstanceOf(UnrewritableRowSecurityException.class)
                    .hasMessageContaining("FLOAT64");
        }
        assertThatThrownBy(() -> one("price", "ten"))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("NUMERIC");
        assertThatThrownBy(() -> one("total", "ten"))
                .isInstanceOf(UnrewritableRowSecurityException.class)
                .hasMessageContaining("BIGNUMERIC");
        for (var value : List.of("yes", "1", "")) {
            assertThatThrownBy(() -> one("active", value))
                    .as("active = '%s'", value)
                    .isInstanceOf(UnrewritableRowSecurityException.class)
                    .hasMessageContaining("BOOL");
        }
    }

    @Test
    void theTableIsLookedUpWhereTheStatementNamesIt() {
        tableHasSchema(SCHEMA);

        typer.type(client, TARGET, applied("Users", List.of("level"), List.of("5")));
        verify(client).getTable(TableId.of("proj", "ds", "Users"));

        typer.type(client, TARGET, applied("Sales.Users", List.of("level"), List.of("5")));
        verify(client).getTable(TableId.of("proj", "Sales", "Users"));

        typer.type(client, TARGET, applied("other.Sales.Users", List.of("level"), List.of("5")));
        verify(client).getTable(TableId.of("other", "Sales", "Users"));
    }

    @Test
    void aTableThatCannotBeNamedIsNotLookedUp() {
        var noDataset = new ProjectTarget("proj", null);

        assertThat(typer.type(client, noDataset, applied("users", List.of("level"), List.of("5"))))
                .containsExactly(QueryParameterValue.string("5"));
        assertThat(typer.type(client, new ProjectTarget("proj", " "),
                applied("users", List.of("level"), List.of("5"))))
                .containsExactly(QueryParameterValue.string("5"));
        assertThat(typer.type(client, TARGET, applied("a.b.c.d", List.of("level"), List.of("5"))))
                .containsExactly(QueryParameterValue.string("5"));
        assertThat(typer.type(client, TARGET, applied(null, List.of("level"), List.of("5"))))
                .containsExactly(QueryParameterValue.string("5"));
        assertThat(typer.type(client, TARGET, applied(" ", List.of("level"), List.of("5"))))
                .containsExactly(QueryParameterValue.string("5"));
        verifyNoInteractions(client);
    }

    @Test
    void aSchemaThatCannotBeReadKeepsText() {
        when(client.getTable(any(TableId.class))).thenReturn(null);
        assertThat(one("level", "5")).isEqualTo(QueryParameterValue.string("5"));

        when(client.getTable(any(TableId.class)))
                .thenThrow(new BigQueryException(403, "Access Denied"));
        assertThat(one("level", "5")).isEqualTo(QueryParameterValue.string("5"));

        var noSchema = mock(Table.class);
        when(noSchema.getDefinition())
                .thenReturn(StandardTableDefinition.newBuilder().build());
        var schemaless = mock(BigQuery.class);
        when(schemaless.getTable(any(TableId.class))).thenReturn(noSchema);
        assertThat(typer.type(schemaless, TARGET,
                applied("users", List.of("level"), List.of("5"))))
                .containsExactly(QueryParameterValue.string("5"));
    }

    @Test
    void aValueThatAlreadyHasATypeKeepsItWithoutALookup() {
        var typed = typer.type(client, TARGET, applied("users",
                List.of("a", "b", "c", "d", "e", "f", "g", "h", "i"),
                List.<Object>of(true, 1, 2L, (short) 3, (byte) 4, 1.5d, 2.5f,
                        new BigDecimal("9.9"), new java.math.BigInteger("12"))));

        assertThat(typed).containsExactly(
                QueryParameterValue.bool(true),
                QueryParameterValue.int64(1),
                QueryParameterValue.int64(2L),
                QueryParameterValue.int64(3L),
                QueryParameterValue.int64(4L),
                QueryParameterValue.float64(1.5d),
                QueryParameterValue.float64(2.5f),
                QueryParameterValue.numeric(new BigDecimal("9.9")),
                QueryParameterValue.numeric(new BigDecimal("12")));
        verifyNoInteractions(client);
    }

    @Test
    void valuesWithoutTheirColumnsKeepText() {
        tableHasSchema(SCHEMA);

        assertThat(typer.type(client, TARGET, applied("users", List.of(), List.of("5"))))
                .containsExactly(QueryParameterValue.string("5"));
        verifyNoInteractions(client);
    }

    @Test
    void eachValueOfAListTakesItsOwnColumn() {
        tableHasSchema(SCHEMA);

        var typed = typer.type(client, TARGET, applied("users",
                List.of("tenant", "level", "level"), List.of("acme", "5", "7")));

        assertThat(typed).containsExactly(QueryParameterValue.string("acme"),
                QueryParameterValue.int64(5L), QueryParameterValue.int64(7L));
    }
}
