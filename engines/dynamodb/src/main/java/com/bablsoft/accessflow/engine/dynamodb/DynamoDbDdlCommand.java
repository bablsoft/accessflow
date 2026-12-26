package com.bablsoft.accessflow.engine.dynamodb;

import com.bablsoft.accessflow.core.api.EngineMessages;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import software.amazon.awssdk.protocols.jsoncore.JsonNode;
import software.amazon.awssdk.protocols.jsoncore.JsonNodeParser;
import software.amazon.awssdk.services.dynamodb.model.AttributeDefinition;
import software.amazon.awssdk.services.dynamodb.model.BillingMode;
import software.amazon.awssdk.services.dynamodb.model.CreateTableRequest;
import software.amazon.awssdk.services.dynamodb.model.DeleteTableRequest;
import software.amazon.awssdk.services.dynamodb.model.GlobalSecondaryIndex;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.Projection;
import software.amazon.awssdk.services.dynamodb.model.ProjectionType;
import software.amazon.awssdk.services.dynamodb.model.ProvisionedThroughput;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;
import software.amazon.awssdk.services.dynamodb.model.UpdateTableRequest;
import software.amazon.awssdk.thirdparty.jackson.core.StreamReadFeature;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The DynamoDB table-management ("DDL") form: a JSON command document whose single key names the
 * control-plane operation, mirroring the Elasticsearch engine's JSON envelope. The accepted shapes
 * are {@code {"CreateTable": { … }}}, {@code {"DeleteTable": { … }}}, and
 * {@code {"UpdateTable": { … }}}, the inner object being the request body (it must carry a
 * {@code TableName}). The body is mapped to the typed AWS SDK request for the common fields
 * (key schema, attribute definitions, billing mode / provisioned throughput, and — for CreateTable —
 * global secondary indexes); exotic fields (streams, TTL, tags, SSE) are out of scope for v1.
 * Anything that is not one of the three operations, or is not valid JSON, fails closed with
 * {@link InvalidSqlException} (HTTP 422).
 *
 * <p>So does a field this class does not map, and a mapped field of the wrong shape. The reviewer
 * approves the text; a field dropped on the way to the SDK request ({@code SSESpecification},
 * {@code DeletionProtectionEnabled}, {@code GlobalSecondaryIndexUpdates}, an index entry with a
 * misspelled {@code IndexName}) would make the table created or changed differ from the one that
 * was approved. {@link Shape} checks the whole document in {@link #parse}, which both submission
 * and execution go through.
 */
final class DynamoDbDdlCommand {

    enum Operation {
        CREATE_TABLE, DELETE_TABLE, UPDATE_TABLE;

        static Operation fromKey(String key) {
            return switch (key) {
                case "CreateTable" -> CREATE_TABLE;
                case "DeleteTable" -> DELETE_TABLE;
                case "UpdateTable" -> UPDATE_TABLE;
                default -> null;
            };
        }
    }

    /**
     * Refuses an object that names a field twice. The parser would keep one of the two values, and
     * the reviewer reading the text cannot tell which.
     */
    private static final JsonNodeParser PARSER = JsonNodeParser.builder()
            .jsonFactory(JsonNodeParser.DEFAULT_JSON_FACTORY.rebuild()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .build();

    private final Operation operation;
    private final String tableName;
    private final JsonNode body;

    private DynamoDbDdlCommand(Operation operation, String tableName, JsonNode body) {
        this.operation = operation;
        this.tableName = tableName;
        this.body = body;
    }

    Operation operation() {
        return operation;
    }

    String tableName() {
        return tableName;
    }

    static DynamoDbDdlCommand parse(String json, EngineMessages messages) {
        JsonNode root;
        try {
            root = PARSER.parse(json);
        } catch (RuntimeException ex) {
            // JsonNodeParser raises provider-specific unchecked exceptions for malformed input.
            throw new InvalidSqlException(messages.get("error.dynamodb.invalid_json", brief(ex)));
        }
        if (!root.isObject() || root.asObject().size() != 1) {
            throw new InvalidSqlException(messages.get("error.dynamodb.unsupported_ddl",
                    "expected a single CreateTable / DeleteTable / UpdateTable command"));
        }
        var entry = root.asObject().entrySet().iterator().next();
        var operation = Operation.fromKey(entry.getKey());
        if (operation == null) {
            throw new InvalidSqlException(messages.get("error.dynamodb.unsupported_ddl",
                    entry.getKey()));
        }
        var commandBody = entry.getValue();
        if (!commandBody.isObject()) {
            throw new InvalidSqlException(messages.get("error.dynamodb.unsupported_ddl",
                    entry.getKey()));
        }
        var tableName = stringField(commandBody, "TableName");
        if (tableName == null || tableName.isBlank()) {
            throw new InvalidSqlException(messages.get("error.dynamodb.table_required"));
        }
        new Shape(messages).check(operation, entry.getKey(), commandBody);
        return new DynamoDbDdlCommand(operation, tableName, commandBody);
    }

    /**
     * Refuses what the mapping below would ignore: a field it does not read, an entry it would
     * skip, a value of the wrong type. Paths in the messages name the field as written, for
     * example {@code CreateTable.GlobalSecondaryIndexes[0].Projection.ProjectionType}.
     */
    private static final class Shape {

        private static final Set<String> CREATE_TABLE = Set.of("TableName", "AttributeDefinitions",
                "KeySchema", "BillingMode", "ProvisionedThroughput", "GlobalSecondaryIndexes");
        private static final Set<String> DELETE_TABLE = Set.of("TableName");
        private static final Set<String> UPDATE_TABLE = Set.of("TableName", "AttributeDefinitions",
                "BillingMode", "ProvisionedThroughput");
        private static final Set<String> ATTRIBUTE_DEFINITION =
                Set.of("AttributeName", "AttributeType");
        private static final Set<String> KEY_SCHEMA_ELEMENT = Set.of("AttributeName", "KeyType");
        private static final Set<String> THROUGHPUT =
                Set.of("ReadCapacityUnits", "WriteCapacityUnits");
        private static final Set<String> INDEX =
                Set.of("IndexName", "KeySchema", "Projection", "ProvisionedThroughput");
        private static final Set<String> PROJECTION = Set.of("ProjectionType", "NonKeyAttributes");

        private final EngineMessages messages;

        Shape(EngineMessages messages) {
            this.messages = messages;
        }

        void check(Operation operation, String key, JsonNode body) {
            switch (operation) {
                case CREATE_TABLE -> {
                    onlyFields(body, CREATE_TABLE, key);
                    attributeDefinitions(body, key);
                    keySchema(body, key);
                    billingMode(body, key);
                    throughput(body, key);
                    indexes(body, key);
                }
                case DELETE_TABLE -> onlyFields(body, DELETE_TABLE, key);
                case UPDATE_TABLE -> {
                    onlyFields(body, UPDATE_TABLE, key);
                    attributeDefinitions(body, key);
                    billingMode(body, key);
                    throughput(body, key);
                }
            }
        }

        private void attributeDefinitions(JsonNode owner, String path) {
            var field = path + ".AttributeDefinitions";
            var elements = array(owner, "AttributeDefinitions", field);
            for (int i = 0; i < elements.size(); i++) {
                var at = field + "[" + i + "]";
                var element = object(elements.get(i), at);
                onlyFields(element, ATTRIBUTE_DEFINITION, at);
                string(element, "AttributeName", at);
                known(ScalarAttributeType.fromValue(string(element, "AttributeType", at))
                        != ScalarAttributeType.UNKNOWN_TO_SDK_VERSION, at + ".AttributeType");
            }
        }

        private void keySchema(JsonNode owner, String path) {
            var field = path + ".KeySchema";
            var elements = array(owner, "KeySchema", field);
            for (int i = 0; i < elements.size(); i++) {
                var at = field + "[" + i + "]";
                var element = object(elements.get(i), at);
                onlyFields(element, KEY_SCHEMA_ELEMENT, at);
                string(element, "AttributeName", at);
                known(KeyType.fromValue(string(element, "KeyType", at))
                        != KeyType.UNKNOWN_TO_SDK_VERSION, at + ".KeyType");
            }
        }

        private void billingMode(JsonNode owner, String path) {
            if (field(owner, "BillingMode") != null) {
                known(BillingMode.fromValue(string(owner, "BillingMode", path))
                        != BillingMode.UNKNOWN_TO_SDK_VERSION, path + ".BillingMode");
            }
        }

        private void throughput(JsonNode owner, String path) {
            var node = field(owner, "ProvisionedThroughput");
            if (node == null) {
                return;
            }
            var at = path + ".ProvisionedThroughput";
            var throughput = object(node, at);
            onlyFields(throughput, THROUGHPUT, at);
            known(longField(throughput, "ReadCapacityUnits") != null, at + ".ReadCapacityUnits");
            known(longField(throughput, "WriteCapacityUnits") != null, at + ".WriteCapacityUnits");
        }

        private void indexes(JsonNode owner, String path) {
            var field = path + ".GlobalSecondaryIndexes";
            var elements = array(owner, "GlobalSecondaryIndexes", field);
            for (int i = 0; i < elements.size(); i++) {
                var at = field + "[" + i + "]";
                var index = object(elements.get(i), at);
                onlyFields(index, INDEX, at);
                string(index, "IndexName", at);
                keySchema(index, at);
                throughput(index, at);
                projection(index, at);
            }
        }

        private void projection(JsonNode owner, String path) {
            var node = field(owner, "Projection");
            if (node == null) {
                return;
            }
            var at = path + ".Projection";
            var projection = object(node, at);
            onlyFields(projection, PROJECTION, at);
            if (field(projection, "ProjectionType") != null) {
                known(ProjectionType.fromValue(string(projection, "ProjectionType", at))
                        != ProjectionType.UNKNOWN_TO_SDK_VERSION, at + ".ProjectionType");
            }
            var names = array(projection, "NonKeyAttributes", at + ".NonKeyAttributes");
            for (int i = 0; i < names.size(); i++) {
                known(names.get(i).isString(), at + ".NonKeyAttributes[" + i + "]");
            }
        }

        private void onlyFields(JsonNode object, Set<String> allowed, String path) {
            for (var name : object.asObject().keySet()) {
                if (!allowed.contains(name)) {
                    throw new InvalidSqlException(
                            messages.get("error.dynamodb.ddl_field_unsupported", path + "." + name));
                }
            }
        }

        /** The elements of an array field; none when the field is absent. */
        private List<JsonNode> array(JsonNode owner, String name, String path) {
            var node = field(owner, name);
            if (node == null) {
                return List.of();
            }
            known(node.isArray(), path);
            return node.asArray();
        }

        private JsonNode object(JsonNode node, String path) {
            known(node.isObject(), path);
            return node;
        }

        private String string(JsonNode owner, String name, String path) {
            var value = stringField(owner, name);
            known(value != null && !value.isBlank(), path + "." + name);
            return value;
        }

        private void known(boolean valid, String path) {
            if (!valid) {
                throw new InvalidSqlException(messages.get("error.dynamodb.ddl_field_invalid", path));
            }
        }
    }

    CreateTableRequest toCreateTable() {
        var builder = CreateTableRequest.builder()
                .tableName(tableName)
                .attributeDefinitions(attributeDefinitions(body))
                .keySchema(keySchema(field(body, "KeySchema")));
        var billingMode = stringField(body, "BillingMode");
        builder.billingMode(billingMode != null ? BillingMode.fromValue(billingMode)
                : BillingMode.PAY_PER_REQUEST);
        var throughput = provisionedThroughput(field(body, "ProvisionedThroughput"));
        if (throughput != null) {
            builder.provisionedThroughput(throughput);
        }
        var gsis = globalSecondaryIndexes(body);
        if (!gsis.isEmpty()) {
            builder.globalSecondaryIndexes(gsis);
        }
        return builder.build();
    }

    DeleteTableRequest toDeleteTable() {
        return DeleteTableRequest.builder().tableName(tableName).build();
    }

    UpdateTableRequest toUpdateTable() {
        var builder = UpdateTableRequest.builder().tableName(tableName);
        var billingMode = stringField(body, "BillingMode");
        if (billingMode != null) {
            builder.billingMode(BillingMode.fromValue(billingMode));
        }
        var throughput = provisionedThroughput(field(body, "ProvisionedThroughput"));
        if (throughput != null) {
            builder.provisionedThroughput(throughput);
        }
        var attributes = attributeDefinitions(body);
        if (!attributes.isEmpty()) {
            builder.attributeDefinitions(attributes);
        }
        return builder.build();
    }

    // ---- JSON → SDK mapping helpers ----------------------------------------------------------

    private static List<AttributeDefinition> attributeDefinitions(JsonNode body) {
        var definitions = new ArrayList<AttributeDefinition>();
        for (var element : arrayField(body, "AttributeDefinitions")) {
            var name = stringField(element, "AttributeName");
            var type = stringField(element, "AttributeType");
            if (name != null && type != null) {
                definitions.add(AttributeDefinition.builder().attributeName(name)
                        .attributeType(ScalarAttributeType.fromValue(type)).build());
            }
        }
        return definitions;
    }

    private static List<KeySchemaElement> keySchema(JsonNode keySchemaNode) {
        var elements = new ArrayList<KeySchemaElement>();
        if (keySchemaNode != null && keySchemaNode.isArray()) {
            for (var element : keySchemaNode.asArray()) {
                var name = stringField(element, "AttributeName");
                var keyType = stringField(element, "KeyType");
                if (name != null && keyType != null) {
                    elements.add(KeySchemaElement.builder().attributeName(name)
                            .keyType(KeyType.fromValue(keyType)).build());
                }
            }
        }
        return elements;
    }

    private static ProvisionedThroughput provisionedThroughput(JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        var read = longField(node, "ReadCapacityUnits");
        var write = longField(node, "WriteCapacityUnits");
        if (read == null || write == null) {
            return null;
        }
        return ProvisionedThroughput.builder().readCapacityUnits(read).writeCapacityUnits(write).build();
    }

    private static List<GlobalSecondaryIndex> globalSecondaryIndexes(JsonNode body) {
        var indexes = new ArrayList<GlobalSecondaryIndex>();
        for (var element : arrayField(body, "GlobalSecondaryIndexes")) {
            var name = stringField(element, "IndexName");
            if (name == null) {
                continue;
            }
            var builder = GlobalSecondaryIndex.builder().indexName(name)
                    .keySchema(keySchema(field(element, "KeySchema")))
                    .projection(projection(field(element, "Projection")));
            var throughput = provisionedThroughput(field(element, "ProvisionedThroughput"));
            if (throughput != null) {
                builder.provisionedThroughput(throughput);
            }
            indexes.add(builder.build());
        }
        return indexes;
    }

    private static Projection projection(JsonNode node) {
        var type = node != null ? stringField(node, "ProjectionType") : null;
        var builder = Projection.builder()
                .projectionType(type != null ? ProjectionType.fromValue(type) : ProjectionType.ALL);
        if (node != null) {
            var nonKey = arrayField(node, "NonKeyAttributes").stream()
                    .filter(JsonNode::isString).map(JsonNode::asString).toList();
            if (!nonKey.isEmpty()) {
                builder.nonKeyAttributes(nonKey);
            }
        }
        return builder.build();
    }

    private static JsonNode field(JsonNode object, String key) {
        return object != null && object.isObject() ? object.asObject().get(key) : null;
    }

    private static String stringField(JsonNode object, String key) {
        var node = field(object, key);
        return node != null && node.isString() ? node.asString() : null;
    }

    private static Long longField(JsonNode object, String key) {
        var node = field(object, key);
        if (node == null || !node.isNumber()) {
            return null;
        }
        try {
            return Long.parseLong(node.asNumber().trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static List<JsonNode> arrayField(JsonNode object, String key) {
        var node = field(object, key);
        return node != null && node.isArray() ? node.asArray() : List.of();
    }

    private static String brief(RuntimeException ex) {
        var message = ex.getMessage();
        if (message == null) {
            return ex.getClass().getSimpleName();
        }
        return message.length() > 200 ? message.substring(0, 200) : message;
    }
}
