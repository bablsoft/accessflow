package com.bablsoft.accessflow.engine.dynamodb;

import com.bablsoft.accessflow.core.api.InvalidSqlException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DynamoDbDdlCommandTest {

    private final com.bablsoft.accessflow.core.api.EngineMessages messages = TestMessages.keyEcho();

    @Test
    void parsesAndMapsCreateTableWithKeySchemaAndGsi() {
        var json = """
                {"CreateTable": {
                    "TableName": "Music",
                    "AttributeDefinitions": [
                        {"AttributeName": "Artist", "AttributeType": "S"},
                        {"AttributeName": "Title", "AttributeType": "S"}
                    ],
                    "KeySchema": [
                        {"AttributeName": "Artist", "KeyType": "HASH"},
                        {"AttributeName": "Title", "KeyType": "RANGE"}
                    ],
                    "GlobalSecondaryIndexes": [
                        {"IndexName": "TitleIndex",
                         "KeySchema": [{"AttributeName": "Title", "KeyType": "HASH"}],
                         "Projection": {"ProjectionType": "ALL"}}
                    ]
                }}""";
        var command = DynamoDbDdlCommand.parse(json, messages);
        assertThat(command.operation()).isEqualTo(DynamoDbDdlCommand.Operation.CREATE_TABLE);
        assertThat(command.tableName()).isEqualTo("Music");

        var request = command.toCreateTable();
        assertThat(request.tableName()).isEqualTo("Music");
        assertThat(request.keySchema()).hasSize(2);
        assertThat(request.keySchema().get(0).attributeName()).isEqualTo("Artist");
        assertThat(request.keySchema().get(0).keyTypeAsString()).isEqualTo("HASH");
        assertThat(request.attributeDefinitions()).hasSize(2);
        // Absent BillingMode defaults to PAY_PER_REQUEST.
        assertThat(request.billingModeAsString()).isEqualTo("PAY_PER_REQUEST");
        assertThat(request.globalSecondaryIndexes()).hasSize(1);
        assertThat(request.globalSecondaryIndexes().get(0).indexName()).isEqualTo("TitleIndex");
    }

    @Test
    void parsesDeleteTable() {
        var command = DynamoDbDdlCommand.parse("{\"DeleteTable\": {\"TableName\": \"Music\"}}", messages);
        assertThat(command.operation()).isEqualTo(DynamoDbDdlCommand.Operation.DELETE_TABLE);
        assertThat(command.toDeleteTable().tableName()).isEqualTo("Music");
    }

    @Test
    void parsesUpdateTableWithProvisionedThroughput() {
        var json = """
                {"UpdateTable": {
                    "TableName": "Music",
                    "BillingMode": "PROVISIONED",
                    "ProvisionedThroughput": {"ReadCapacityUnits": 5, "WriteCapacityUnits": 3}
                }}""";
        var request = DynamoDbDdlCommand.parse(json, messages).toUpdateTable();
        assertThat(request.tableName()).isEqualTo("Music");
        assertThat(request.billingModeAsString()).isEqualTo("PROVISIONED");
        assertThat(request.provisionedThroughput().readCapacityUnits()).isEqualTo(5L);
        assertThat(request.provisionedThroughput().writeCapacityUnits()).isEqualTo(3L);
    }

    @Test
    void rejectsInvalidJson() {
        assertThatThrownBy(() -> DynamoDbDdlCommand.parse("not json at all", messages))
                .isInstanceOf(InvalidSqlException.class).hasMessageContaining("invalid_json");
    }

    @Test
    void rejectsUnknownOperation() {
        assertThatThrownBy(() -> DynamoDbDdlCommand.parse("{\"BogusOp\": {}}", messages))
                .isInstanceOf(InvalidSqlException.class).hasMessageContaining("unsupported_ddl");
    }

    @Test
    void rejectsMultipleOperationKeys() {
        assertThatThrownBy(() -> DynamoDbDdlCommand.parse(
                "{\"CreateTable\": {}, \"DeleteTable\": {}}", messages))
                .isInstanceOf(InvalidSqlException.class).hasMessageContaining("unsupported_ddl");
    }

    @Test
    void rejectsMissingTableName() {
        assertThatThrownBy(() -> DynamoDbDdlCommand.parse("{\"CreateTable\": {}}", messages))
                .isInstanceOf(InvalidSqlException.class).hasMessageContaining("table_required");
    }

    private static String createTable(String extra) {
        return """
                {"CreateTable": {
                    "TableName": "Music",
                    "AttributeDefinitions": [{"AttributeName": "Artist", "AttributeType": "S"}],
                    "KeySchema": [{"AttributeName": "Artist", "KeyType": "HASH"}]%s
                }}""".formatted(extra);
    }

    /** Fields DynamoDB accepts and this engine does not send: dropping one changes the table. */
    @ParameterizedTest
    @ValueSource(strings = {
        "\"SSESpecification\": {\"Enabled\": true, \"SSEType\": \"KMS\"}",
        "\"DeletionProtectionEnabled\": true",
        "\"StreamSpecification\": {\"StreamEnabled\": true}",
        "\"LocalSecondaryIndexes\": []",
        "\"Tags\": [{\"Key\": \"owner\", \"Value\": \"payments\"}]",
        "\"TableClass\": \"STANDARD_INFREQUENT_ACCESS\"",
        "\"billingMode\": \"PROVISIONED\""})
    void createTableRefusesAFieldItWouldNotSend(String field) {
        var name = field.substring(1, field.indexOf('"', 1));

        assertThatThrownBy(() -> DynamoDbDdlCommand.parse(createTable(", " + field), messages))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("ddl_field_unsupported")
                .hasMessageContaining("CreateTable." + name);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "\"GlobalSecondaryIndexUpdates\": [{\"Delete\": {\"IndexName\": \"ByTitle\"}}]",
        "\"DeletionProtectionEnabled\": false",
        "\"SSESpecification\": {\"Enabled\": false}",
        "\"StreamSpecification\": {\"StreamEnabled\": false}",
        "\"KeySchema\": []"})
    void updateTableRefusesAFieldItWouldNotSend(String field) {
        var name = field.substring(1, field.indexOf('"', 1));
        var json = "{\"UpdateTable\": {\"TableName\": \"Music\","
                + " \"BillingMode\": \"PAY_PER_REQUEST\", " + field + "}}";

        assertThatThrownBy(() -> DynamoDbDdlCommand.parse(json, messages))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("ddl_field_unsupported")
                .hasMessageContaining("UpdateTable." + name);
    }

    @Test
    void deleteTableRefusesAnythingButTheTableName() {
        assertThatThrownBy(() -> DynamoDbDdlCommand.parse(
                "{\"DeleteTable\": {\"TableName\": \"Music\", \"Backup\": true}}", messages))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("ddl_field_unsupported")
                .hasMessageContaining("DeleteTable.Backup");
    }

    /** An entry the mapping used to skip, or a nested field it never read. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "\"GlobalSecondaryIndexes\": [{\"indexName\": \"ByTitle\"}]"
            + " | ddl_field_unsupported | CreateTable.GlobalSecondaryIndexes[0].indexName",
        "\"GlobalSecondaryIndexes\": [{\"KeySchema\": []}]"
            + " | ddl_field_invalid | CreateTable.GlobalSecondaryIndexes[0].IndexName",
        "\"GlobalSecondaryIndexes\": [{\"IndexName\": \"ByTitle\", \"OnDemandThroughput\": {}}]"
            + " | ddl_field_unsupported | CreateTable.GlobalSecondaryIndexes[0].OnDemandThroughput",
        "\"GlobalSecondaryIndexes\": [{\"IndexName\": \"ByTitle\", \"KeySchema\":"
            + " [{\"AttributeName\": \"Title\"}]}]"
            + " | ddl_field_invalid | CreateTable.GlobalSecondaryIndexes[0].KeySchema[0].KeyType",
        "\"GlobalSecondaryIndexes\": [{\"IndexName\": \"ByTitle\", \"Projection\":"
            + " {\"ProjectionType\": \"SOME\"}}]"
            + " | ddl_field_invalid | CreateTable.GlobalSecondaryIndexes[0].Projection.ProjectionType",
        "\"GlobalSecondaryIndexes\": [{\"IndexName\": \"ByTitle\", \"Projection\":"
            + " {\"NonKeyAttributes\": [\"Genre\", 7]}}]"
            + " | ddl_field_invalid"
            + " | CreateTable.GlobalSecondaryIndexes[0].Projection.NonKeyAttributes[1]",
        "\"GlobalSecondaryIndexes\": [{\"IndexName\": \"ByTitle\", \"Projection\":"
            + " {\"Include\": []}}]"
            + " | ddl_field_unsupported | CreateTable.GlobalSecondaryIndexes[0].Projection.Include",
        "\"GlobalSecondaryIndexes\": {\"IndexName\": \"ByTitle\"}"
            + " | ddl_field_invalid | CreateTable.GlobalSecondaryIndexes",
        "\"GlobalSecondaryIndexes\": [\"ByTitle\"]"
            + " | ddl_field_invalid | CreateTable.GlobalSecondaryIndexes[0]",
        "\"ProvisionedThroughput\": {\"ReadCapacityUnits\": 5}"
            + " | ddl_field_invalid | CreateTable.ProvisionedThroughput.WriteCapacityUnits",
        "\"ProvisionedThroughput\": {\"ReadCapacityUnits\": \"5\", \"WriteCapacityUnits\": 5}"
            + " | ddl_field_invalid | CreateTable.ProvisionedThroughput.ReadCapacityUnits",
        "\"ProvisionedThroughput\": {\"ReadCapacityUnits\": 5, \"WriteCapacityUnits\": 5,"
            + " \"Burst\": 1}"
            + " | ddl_field_unsupported | CreateTable.ProvisionedThroughput.Burst",
        "\"ProvisionedThroughput\": 5 | ddl_field_invalid | CreateTable.ProvisionedThroughput",
        "\"BillingMode\": \"FREE\" | ddl_field_invalid | CreateTable.BillingMode",
        "\"BillingMode\": 1 | ddl_field_invalid | CreateTable.BillingMode"})
    void createTableRefusesAnEntryItWouldSkip(String field, String key, String path) {
        assertThatThrownBy(() -> DynamoDbDdlCommand.parse(createTable(", " + field), messages))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining(key)
                .hasMessageContaining(path);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "[{\"AttributeName\": \"Artist\"}] | ddl_field_invalid"
            + " | CreateTable.AttributeDefinitions[0].AttributeType",
        "[{\"AttributeName\": \"Artist\", \"AttributeType\": \"TEXT\"}] | ddl_field_invalid"
            + " | CreateTable.AttributeDefinitions[0].AttributeType",
        "[{\"AttributeName\": \"\", \"AttributeType\": \"S\"}] | ddl_field_invalid"
            + " | CreateTable.AttributeDefinitions[0].AttributeName",
        "[{\"AttributeName\": \"Artist\", \"AttributeType\": \"S\", \"Default\": 1}]"
            + " | ddl_field_unsupported | CreateTable.AttributeDefinitions[0].Default",
        "[\"Artist\"] | ddl_field_invalid | CreateTable.AttributeDefinitions[0]",
        "\"Artist\" | ddl_field_invalid | CreateTable.AttributeDefinitions"})
    void createTableRefusesAMalformedAttributeDefinition(String definitions, String key,
                                                         String path) {
        var json = "{\"CreateTable\": {\"TableName\": \"Music\","
                + " \"AttributeDefinitions\": " + definitions + "}}";

        assertThatThrownBy(() -> DynamoDbDdlCommand.parse(json, messages))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining(key)
                .hasMessageContaining(path);
    }

    @Test
    void createTableRefusesAKeySchemaEntryWithAnUnknownKeyType() {
        var json = """
                {"CreateTable": {"TableName": "Music",
                    "KeySchema": [{"AttributeName": "Artist", "KeyType": "PRIMARY"}]}}""";

        assertThatThrownBy(() -> DynamoDbDdlCommand.parse(json, messages))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("ddl_field_invalid")
                .hasMessageContaining("CreateTable.KeySchema[0].KeyType");
    }

    @Test
    void aCommandWithEveryMappedFieldIsSentInFull() {
        var json = createTable("""
                , "BillingMode": "PROVISIONED",
                "ProvisionedThroughput": {"ReadCapacityUnits": 5, "WriteCapacityUnits": 3},
                "GlobalSecondaryIndexes": [
                    {"IndexName": "ByTitle",
                     "KeySchema": [{"AttributeName": "Artist", "KeyType": "HASH"}],
                     "Projection": {"ProjectionType": "INCLUDE", "NonKeyAttributes": ["Genre"]},
                     "ProvisionedThroughput": {"ReadCapacityUnits": 2, "WriteCapacityUnits": 1}}
                ]""");

        var request = DynamoDbDdlCommand.parse(json, messages).toCreateTable();

        assertThat(request.billingModeAsString()).isEqualTo("PROVISIONED");
        assertThat(request.provisionedThroughput().readCapacityUnits()).isEqualTo(5L);
        var index = request.globalSecondaryIndexes().get(0);
        assertThat(index.indexName()).isEqualTo("ByTitle");
        assertThat(index.keySchema()).hasSize(1);
        assertThat(index.projection().projectionTypeAsString()).isEqualTo("INCLUDE");
        assertThat(index.projection().nonKeyAttributes()).containsExactly("Genre");
        assertThat(index.provisionedThroughput().writeCapacityUnits()).isEqualTo(1L);
    }

    @Test
    void theTableNameIsStillAskedForFirst() {
        assertThatThrownBy(() -> DynamoDbDdlCommand.parse(
                "{\"CreateTable\": {\"Tags\": []}}", messages))
                .isInstanceOf(InvalidSqlException.class).hasMessageContaining("table_required");
    }

    @Test
    void aFieldWrittenTwiceIsRefused() {
        var json = "{\"UpdateTable\": {\"TableName\": \"Music\","
                + " \"BillingMode\": \"PROVISIONED\", \"BillingMode\": \"PAY_PER_REQUEST\"}}";

        assertThatThrownBy(() -> DynamoDbDdlCommand.parse(json, messages))
                .isInstanceOf(InvalidSqlException.class).hasMessageContaining("invalid_json");
    }

    @Test
    void aCommentInTheCommandIsStillAccepted() {
        var command = DynamoDbDdlCommand.parse(
                "{\"DeleteTable\": { /* the old copy */ \"TableName\": \"Music\"}}", messages);

        assertThat(command.tableName()).isEqualTo("Music");
    }
}
