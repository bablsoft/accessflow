package com.bablsoft.accessflow.engine.mongodb;

import com.bablsoft.accessflow.core.api.EngineMessages;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.SqlParseResult;
import org.bson.Document;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Parses and validates a submitted MongoDB query in either supported form — the mongo-shell method
 * chain ({@code db.users.find({ age: { $gt: 21 } }).limit(10)}) or the native JSON command document
 * ({@code { "find": "users", "filter": { ... } }}) — into a {@link MongoBatch}. The form is
 * auto-detected per statement: one that begins with {@code db.} is shell, one that begins with
 * <code>{</code> is a command document.
 *
 * <p>A submission is usually one statement. Several write statements separated by {@code ;}, a
 * {@code db.c.bulkWrite([...])}, and a JSON {@code update}/{@code delete} command with several
 * elements all become a batch, and a {@code BEGIN; … COMMIT;} (or
 * {@code session.startTransaction(); … session.commitTransaction();}) envelope marks the batch as
 * one transaction. Comments are stripped first.
 *
 * <p>Anything else, an unsupported operation, a write option the engine does not honour, or a
 * forbidden operator ({@code $where}/{@code $function}/{@code $out}/{@code $merge}) is rejected
 * with {@link InvalidSqlException} (HTTP 422), matching the SQL engine. Nothing is ever dropped
 * silently from a write: what runs is what a reviewer read.
 */
class MongoQueryParser {

    private static final Set<String> READ_MODIFIERS = Set.of("limit", "skip", "sort");
    private static final String BULK_WRITE = "bulkWrite";
    private static final String UPSERT = "upsert";
    private static final String ORDERED = "ordered";
    private static final String ARG_REQUIRED = "error.mongo.argument_required";
    private static final String UNSUPPORTED_OPTION = "error.mongo.unsupported_option";

    /** The operations a {@code bulkWrite} array may contain — MongoDB's own list. */
    private static final Set<MongoOperation> BULK_OPERATIONS = EnumSet.of(
            MongoOperation.INSERT_ONE, MongoOperation.UPDATE_ONE, MongoOperation.UPDATE_MANY,
            MongoOperation.REPLACE_ONE, MongoOperation.DELETE_ONE, MongoOperation.DELETE_MANY);

    /** DBRef fields: the only {@code $}-prefixed keys a replacement document may carry. */
    private static final Set<String> REPLACEMENT_DOLLAR_KEYS = Set.of("$db", "$ref", "$id");

    private static final Set<String> BEGIN_MARKERS = Set.of("begin", "begin transaction",
            "begin work", "start transaction", "session.starttransaction()");
    private static final Set<String> COMMIT_MARKERS = Set.of("commit", "commit transaction",
            "commit work", "end", "session.committransaction()");
    private static final Set<String> ROLLBACK_MARKERS = Set.of("rollback", "rollback transaction",
            "rollback work", "session.aborttransaction()");

    private final EngineMessages messages;

    MongoQueryParser(EngineMessages messages) {
        this.messages = messages;
    }

    /** Reported when a stage reads a collection it does not name by a plain string. */
    static final String ANY_COLLECTION = "*";

    /**
     * The command's own collection and every collection a pipeline stage reads on its own
     * ({@code $lookup}, {@code $graphLookup}, {@code $unionWith}). The host checks these against the
     * allow-list and the deny-list; a stage whose collection cannot be read off the text reports
     * {@link #ANY_COLLECTION}, which neither list can vouch for.
     */
    private static Set<String> referencedCollections(MongoCommand command) {
        var collections = new LinkedHashSet<String>();
        collections.add(command.collection().toLowerCase(Locale.ROOT));
        var staged = new LinkedHashSet<String>();
        if (!MongoStageCollections.collect(command.pipeline(), staged)) {
            collections.add(ANY_COLLECTION);
        }
        for (var collection : staged) {
            collections.add(collection.toLowerCase(Locale.ROOT));
        }
        return collections;
    }

    /** Engine-neutral parse result for the workflow layer (query type, collection, routing hints). */
    SqlParseResult parse(String query) {
        var batch = parseBatch(query);
        if (batch.isSingle()) {
            var command = batch.single();
            boolean hasFilter = (command.filter() != null && !command.filter().isEmpty())
                    || command.pipeline().stream().anyMatch(stage -> stage.containsKey("$match"));
            boolean hasLimit = command.limit() != null;
            return new SqlParseResult(
                    command.operation().queryType(),
                    false,
                    List.of(query),
                    referencedCollections(command),
                    hasFilter,
                    hasLimit && command.operation().isRead(),
                    Set.of(),
                    false,
                    Set.of(),
                    false,
                    command.queryTypes());
        }
        return new SqlParseResult(
                batch.queryType(),
                batch.transactional(),
                batch.transactional() ? batch.statements() : List.of(query),
                batch.collections(),
                batch.everyWriteIsFiltered(),
                false,
                Set.of(),
                false,
                Set.of(),
                false,
                batch.queryTypes());
    }

    /** Parse a submission that must be exactly one command outside a transaction. */
    MongoCommand parseCommand(String query) {
        return parseBatch(query).single();
    }

    /** Full parse to the executable {@link MongoBatch}; reused by the executor. */
    MongoBatch parseBatch(String query) {
        if (query == null || query.isBlank()) {
            throw invalid("error.mongo.blank");
        }
        try {
            var statements = MongoJson.splitStatements(MongoJson.stripComments(query));
            if (statements.isEmpty()) {
                throw new MongoParseException("error.mongo.blank");
            }
            boolean transactional = isEnvelope(statements);
            var body = transactional
                    ? statements.subList(1, statements.size() - 1)
                    : statements;
            rejectStrayMarkers(body, transactional);
            if (body.isEmpty()) {
                throw new MongoParseException("error.transaction_empty_body");
            }
            var steps = new ArrayList<MongoBatch.Step>(body.size());
            for (var statement : body) {
                steps.add(parseStatement(statement));
            }
            var batch = new MongoBatch(steps, transactional, body);
            requireBatchable(batch);
            return batch;
        } catch (MongoParseException ex) {
            throw invalid(ex.messageKey(), ex.args());
        }
    }

    private MongoBatch.Step parseStatement(String statement) {
        MongoBatch.Step step = statement.startsWith("{")
                ? parseCommandDocument(statement)
                : statement.startsWith("db.")
                ? parseShell(statement)
                : raise("error.mongo.unrecognized_form");
        step.operations().forEach(MongoQueryParser::validate);
        return step;
    }

    // ---- batches and transactions -----------------------------------------------------------

    /**
     * True when the statements are wrapped in a transaction envelope. A lone opening or closing
     * marker is an error rather than a statement, mirroring the SQL envelope.
     */
    private static boolean isEnvelope(List<String> statements) {
        boolean opens = BEGIN_MARKERS.contains(marker(statements.get(0)));
        boolean closes = COMMIT_MARKERS.contains(marker(statements.get(statements.size() - 1)));
        if (opens && closes) {
            return true;
        }
        if (opens) {
            throw new MongoParseException("error.transaction_unmatched_begin");
        }
        if (closes) {
            throw new MongoParseException("error.transaction_unmatched_commit");
        }
        return false;
    }

    private static void rejectStrayMarkers(List<String> body, boolean transactional) {
        for (var statement : body) {
            var marker = marker(statement);
            if (ROLLBACK_MARKERS.contains(marker)) {
                throw new MongoParseException("error.transaction_rollback_not_allowed");
            }
            if (BEGIN_MARKERS.contains(marker)) {
                throw new MongoParseException(transactional
                        ? "error.transaction_nested_not_allowed"
                        : "error.transaction_unmatched_begin");
            }
            if (COMMIT_MARKERS.contains(marker)) {
                throw new MongoParseException(transactional
                        ? "error.transaction_nested_not_allowed"
                        : "error.transaction_unmatched_commit");
            }
        }
    }

    /** A statement reduced to marker form: lower-cased, with whitespace collapsed. */
    private static String marker(String statement) {
        if (statement.indexOf('{') >= 0 || statement.indexOf('[') >= 0) {
            // A marker carries no document or array; skip normalising a large write to find out.
            return "";
        }
        return statement.toLowerCase(Locale.ROOT)
                .replaceAll("\\s+", " ")
                .replaceAll(" ?([.()]) ?", "$1")
                .strip();
    }

    private static void requireBatchable(MongoBatch batch) {
        if (batch.isSingle()) {
            return;
        }
        for (var command : batch.operations()) {
            if (!command.operation().isBatchable()) {
                throw new MongoParseException("error.mongo.batch_unsupported_operation",
                        command.operation().shellName());
            }
        }
    }

    // ---- shell form -------------------------------------------------------------------------

    private MongoBatch.Step parseShell(String query) {
        var segments = tokenize(query);
        if (segments.isEmpty()) {
            throw new MongoParseException("error.mongo.unrecognized_form");
        }
        var first = segments.get(0);
        // Database-level helper: db.createCollection("name", options?)
        if (first.name().equals("createCollection") && first.args() != null) {
            var args = MongoJson.splitArgs(first.args());
            requireExtraSegments(segments, 1);
            var name = requireString(args, 0, "collection name");
            Document options = args.size() > 1 ? MongoJson.parseDocument(args.get(1)) : null;
            return single(MongoCommand.builder(name, MongoOperation.CREATE_COLLECTION)
                    .options(options).build());
        }
        String collection;
        int opIndex;
        if (first.name().equals("getCollection") && first.args() != null) {
            var args = MongoJson.splitArgs(first.args());
            collection = requireString(args, 0, "collection name");
            opIndex = 1;
        } else if (first.args() == null) {
            collection = first.name();
            opIndex = 1;
        } else {
            throw new MongoParseException("error.mongo.unrecognized_form");
        }
        if (segments.size() <= opIndex) {
            throw new MongoParseException("error.mongo.operation_required");
        }
        var opSegment = segments.get(opIndex);
        if (opSegment.args() != null && BULK_WRITE.equalsIgnoreCase(opSegment.name())) {
            requireExtraSegments(segments, opIndex + 1);
            return parseBulkWrite(collection, MongoJson.splitArgs(opSegment.args()));
        }
        var operation = MongoOperation.fromShell(opSegment.name());
        if (operation == null || opSegment.args() == null) {
            throw new MongoParseException("error.mongo.unsupported_operation", opSegment.name());
        }
        var args = MongoJson.splitArgs(opSegment.args());
        var builder = buildShellOperation(collection, operation, args);
        applyModifiers(builder, operation, segments, opIndex + 1);
        return single(builder.build());
    }

    private MongoCommand.Builder buildShellOperation(String collection, MongoOperation operation,
                                                     List<String> args) {
        var b = MongoCommand.builder(collection, operation);
        var name = operation.shellName();
        switch (operation) {
            case FIND -> b.filter(docArg(args, 0)).projection(docArg(args, 1));
            case AGGREGATE -> b.pipeline(arrayArg(args, 0, "pipeline"));
            case COUNT_DOCUMENTS -> b.filter(docArg(args, 0));
            case DISTINCT -> b.distinctKey(requireString(args, 0, "distinct key"))
                    .filter(docArg(args, 1));
            case INSERT_ONE -> b.documents(List.of(requireDoc(args, 0, "document")))
                    .options(writeOptions(docArg(args, 1), name, Set.of()));
            case INSERT_MANY -> b.documents(arrayArg(args, 0, "documents"))
                    .options(writeOptions(docArg(args, 1), name, Set.of(ORDERED)));
            case UPDATE_ONE, UPDATE_MANY, REPLACE_ONE, FIND_ONE_AND_UPDATE -> b
                    .filter(requireDoc(args, 0, "filter"))
                    .update(requireDoc(args, 1, "update"))
                    .options(writeOptions(docArg(args, 2), name, Set.of(UPSERT)));
            case DELETE_ONE, DELETE_MANY -> b.filter(requireDoc(args, 0, "filter"))
                    .options(writeOptions(docArg(args, 1), name, Set.of()));
            case CREATE_COLLECTION -> { /* handled at the db level */ }
            case CREATE_INDEX -> b.indexKeys(requireDoc(args, 0, "index keys"))
                    .options(docArg(args, 1));
            case DROP_COLLECTION -> { /* no args */ }
            case DROP_INDEX -> b.options(new Document("name",
                    requireString(args, 0, "index name")));
        }
        return b;
    }

    /** {@code db.c.bulkWrite([ { updateOne: { filter, update } }, … ], { ordered })}. */
    private MongoBatch.Step parseBulkWrite(String collection, List<String> args) {
        if (args.isEmpty()) {
            throw new MongoParseException(ARG_REQUIRED, "operations");
        }
        var entries = MongoJson.parseDocumentArray(args.get(0));
        if (entries.isEmpty()) {
            throw new MongoParseException(ARG_REQUIRED, "operations");
        }
        var options = writeOptions(docArg(args, 1), BULK_WRITE, Set.of(ORDERED));
        var operations = new ArrayList<MongoCommand>(entries.size());
        for (var entry : entries) {
            operations.add(parseBulkOperation(collection, entry));
        }
        return new MongoBatch.Step(operations, isOrdered(options));
    }

    private MongoCommand parseBulkOperation(String collection, Document entry) {
        if (entry.size() != 1) {
            throw new MongoParseException(ARG_REQUIRED, "operation");
        }
        var name = entry.keySet().iterator().next();
        var operation = MongoOperation.fromShell(name);
        if (operation == null || !BULK_OPERATIONS.contains(operation)) {
            throw new MongoParseException("error.mongo.unsupported_operation", name);
        }
        if (!(entry.get(name) instanceof Document body)) {
            throw new MongoParseException("error.mongo.expected_object");
        }
        var b = MongoCommand.builder(collection, operation);
        switch (operation) {
            case INSERT_ONE -> {
                allowKeys(body, name, Set.of("document"));
                b.documents(List.of(requireField(body, "document", "document")));
            }
            case UPDATE_ONE, UPDATE_MANY -> {
                allowKeys(body, name, Set.of("filter", "update", UPSERT));
                b.filter(requireField(body, "filter", "filter"))
                        .update(requireField(body, "update", "update"))
                        .options(upsertOption(body));
            }
            case REPLACE_ONE -> {
                allowKeys(body, name, Set.of("filter", "replacement", UPSERT));
                b.filter(requireField(body, "filter", "filter"))
                        .update(requireField(body, "replacement", "replacement"))
                        .options(upsertOption(body));
            }
            default -> {
                allowKeys(body, name, Set.of("filter"));
                b.filter(requireField(body, "filter", "filter"));
            }
        }
        return b.build();
    }

    private void applyModifiers(MongoCommand.Builder builder, MongoOperation operation,
                                List<Segment> segments, int from) {
        for (int i = from; i < segments.size(); i++) {
            var segment = segments.get(i);
            if (segment.args() == null || !READ_MODIFIERS.contains(segment.name())
                    || operation != MongoOperation.FIND) {
                throw new MongoParseException("error.mongo.unsupported_modifier", segment.name());
            }
            var args = MongoJson.splitArgs(segment.args());
            switch (segment.name()) {
                case "limit" -> builder.limit(requireInt(args, "limit"));
                case "skip" -> builder.skip(requireInt(args, "skip"));
                case "sort" -> builder.sort(requireDoc(args, 0, "sort"));
                default -> throw new MongoParseException("error.mongo.unsupported_modifier",
                        segment.name());
            }
        }
    }

    /** Tokenize {@code db.<seg>[.<seg>]*} into property/method segments. */
    private List<Segment> tokenize(String query) {
        var segments = new ArrayList<Segment>();
        int i = 2; // skip leading "db"
        int len = query.length();
        while (i < len) {
            if (query.charAt(i) != '.') {
                throw new MongoParseException("error.mongo.unrecognized_form");
            }
            i++;
            int nameStart = i;
            while (i < len && (Character.isLetterOrDigit(query.charAt(i))
                    || query.charAt(i) == '_' || query.charAt(i) == '$')) {
                i++;
            }
            if (i == nameStart) {
                throw new MongoParseException("error.mongo.unrecognized_form");
            }
            var name = query.substring(nameStart, i);
            if (i < len && query.charAt(i) == '(') {
                int close = matchingParen(query, i);
                segments.add(new Segment(name, query.substring(i + 1, close)));
                i = close + 1;
            } else {
                segments.add(new Segment(name, null));
            }
        }
        return segments;
    }

    private int matchingParen(String query, int open) {
        int depth = 0;
        int i = open;
        while (i < query.length()) {
            int past = MongoJson.skipLiteral(query, i);
            if (past > i) {
                i = past;
                continue;
            }
            char c = query.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')' && --depth == 0) {
                return i;
            }
            i++;
        }
        throw new MongoParseException("error.mongo.unbalanced");
    }

    // ---- JSON command form ------------------------------------------------------------------

    private MongoBatch.Step parseCommandDocument(String query) {
        var doc = MongoJson.parseDocument(query);
        if (doc == null || doc.isEmpty()) {
            throw new MongoParseException("error.mongo.unrecognized_form");
        }
        String commandKey = null;
        MongoOperation operation = null;
        for (var key : doc.keySet()) {
            var candidate = MongoOperation.fromCommandKey(key);
            if (candidate != null) {
                commandKey = key;
                operation = candidate;
                break;
            }
        }
        if (operation == null) {
            throw new MongoParseException("error.mongo.unsupported_operation",
                    doc.keySet().iterator().next());
        }
        var collection = asString(doc.get(commandKey), "collection name");
        return switch (operation) {
            case UPDATE_MANY -> commandUpdates(collection, commandKey, doc);
            case DELETE_MANY -> commandDeletes(collection, commandKey, doc);
            default -> single(buildCommand(collection, operation, commandKey, doc));
        };
    }

    private MongoCommand buildCommand(String collection, MongoOperation operation,
                                      String commandKey, Document doc) {
        var b = MongoCommand.builder(collection, operation);
        switch (operation) {
            case FIND -> b.filter(docField(doc, "filter")).projection(docField(doc, "projection"))
                    .sort(docField(doc, "sort")).limit(intField(doc, "limit"))
                    .skip(intField(doc, "skip"));
            case AGGREGATE -> b.pipeline(docArrayField(doc, "pipeline", "pipeline"));
            case COUNT_DOCUMENTS -> b.filter(docField(doc, "query"));
            case DISTINCT -> b.distinctKey(asString(doc.get("key"), "distinct key"))
                    .filter(docField(doc, "query"));
            case INSERT_MANY -> {
                allowKeys(doc, commandKey, Set.of(commandKey, "documents", ORDERED));
                b.documents(docArrayField(doc, "documents", "documents"))
                        .options(orderedOption(doc));
            }
            case FIND_ONE_AND_UPDATE -> {
                allowKeys(doc, commandKey, Set.of(commandKey, "query", "update", UPSERT));
                b.filter(docField(doc, "query"))
                        .update(requireField(doc, "update", "update"))
                        .options(upsertOption(doc));
            }
            case CREATE_COLLECTION -> { /* collection name only */ }
            case CREATE_INDEX -> applyCommandCreateIndex(b, doc);
            case DROP_COLLECTION -> { /* collection name only */ }
            case DROP_INDEX -> b.options(new Document("name",
                    asString(doc.get("index"), "index name")));
            default -> throw new MongoParseException("error.mongo.unsupported_operation", commandKey);
        }
        return b.build();
    }

    /** One operation per {@code updates} element — none is ever dropped. */
    private MongoBatch.Step commandUpdates(String collection, String commandKey, Document doc) {
        allowKeys(doc, commandKey, Set.of(commandKey, "updates", ORDERED));
        var operations = new ArrayList<MongoCommand>();
        for (var element : docArrayField(doc, "updates", "update")) {
            allowKeys(element, commandKey, Set.of("q", "u", "multi", UPSERT));
            var multi = element.get("multi");
            var operation = multi != null && requireFlag(multi, "multi")
                    ? MongoOperation.UPDATE_MANY
                    : MongoOperation.UPDATE_ONE;
            operations.add(MongoCommand.builder(collection, operation)
                    .filter(requireField(element, "q", "q"))
                    .update(asDocument(element.get("u")))
                    .options(upsertOption(element))
                    .build());
        }
        return new MongoBatch.Step(operations, isOrdered(orderedOption(doc)));
    }

    /** One operation per {@code deletes} element — none is ever dropped. */
    private MongoBatch.Step commandDeletes(String collection, String commandKey, Document doc) {
        allowKeys(doc, commandKey, Set.of(commandKey, "deletes", ORDERED));
        var operations = new ArrayList<MongoCommand>();
        for (var element : docArrayField(doc, "deletes", "filter")) {
            allowKeys(element, commandKey, Set.of("q", "limit"));
            operations.add(MongoCommand.builder(collection, deleteOperation(element.get("limit")))
                    .filter(requireField(element, "q", "q"))
                    .build());
        }
        return new MongoBatch.Step(operations, isOrdered(orderedOption(doc)));
    }

    /**
     * MongoDB's {@code limit} is {@code 1} (one document) or {@code 0} (every match), nothing
     * else. Reading {@code 10} or a missing limit as "every match" would delete more than the
     * text says.
     */
    private static MongoOperation deleteOperation(Object limit) {
        if (limit instanceof Number n && n.doubleValue() == 1) {
            return MongoOperation.DELETE_ONE;
        }
        if (limit instanceof Number n && n.doubleValue() == 0) {
            return MongoOperation.DELETE_MANY;
        }
        throw new MongoParseException(ARG_REQUIRED, "limit");
    }

    private void applyCommandCreateIndex(MongoCommand.Builder b, Document doc) {
        var indexes = docArrayField(doc, "indexes", "index keys");
        var first = indexes.get(0);
        b.indexKeys(asDocument(first.get("key")));
        if (first.get("name") != null) {
            b.options(new Document("name", first.get("name")));
        }
    }

    // ---- write options ----------------------------------------------------------------------

    /**
     * The honoured options of a write, or {@code null} when it carries none. An option outside
     * {@code allowed} is refused rather than ignored: dropping a {@code collation} or an
     * {@code arrayFilters} would run a different write from the one that was reviewed.
     */
    private static Document writeOptions(Document raw, String operationName, Set<String> allowed) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        allowKeys(raw, operationName, allowed);
        var options = new Document();
        for (var entry : raw.entrySet()) {
            options.put(entry.getKey(), requireFlag(entry.getValue(), entry.getKey()));
        }
        return options;
    }

    private static void allowKeys(Document doc, String operationName, Set<String> allowed) {
        for (var key : doc.keySet()) {
            if (!allowed.contains(key)) {
                throw new MongoParseException(UNSUPPORTED_OPTION, key, operationName);
            }
        }
    }

    private static Document upsertOption(Document source) {
        var value = source.get(UPSERT);
        return value != null && requireFlag(value, UPSERT) ? new Document(UPSERT, true) : null;
    }

    private static Document orderedOption(Document source) {
        var value = source.get(ORDERED);
        return value != null && !requireFlag(value, ORDERED) ? new Document(ORDERED, false) : null;
    }

    private static boolean isOrdered(Document options) {
        return options == null || !Boolean.FALSE.equals(options.get(ORDERED));
    }

    private static boolean requireFlag(Object value, String what) {
        if (value instanceof Boolean flag) {
            return flag;
        }
        throw new MongoParseException(ARG_REQUIRED, what);
    }

    // ---- validation -------------------------------------------------------------------------

    private static void validate(MongoCommand command) {
        if (command.collection() == null || command.collection().isBlank()) {
            throw new MongoParseException("error.mongo.collection_required");
        }
        MongoJson.assertNoForbiddenOperators(command.filter());
        MongoJson.assertNoForbiddenOperators(command.update());
        // A find projection takes aggregation expressions, $function included.
        MongoJson.assertNoForbiddenOperators(command.projection());
        MongoJson.assertNoForbiddenOperators(command.sort());
        MongoJson.assertNoForbiddenOperators(command.options());
        command.pipeline().forEach(MongoJson::assertNoForbiddenOperators);
        command.documents().forEach(MongoJson::assertNoForbiddenOperators);
        if (command.operation() == MongoOperation.AGGREGATE && command.pipeline().isEmpty()) {
            throw new MongoParseException(ARG_REQUIRED, "pipeline");
        }
        if ((command.operation() == MongoOperation.INSERT_ONE
                || command.operation() == MongoOperation.INSERT_MANY)
                && command.documents().isEmpty()) {
            throw new MongoParseException(ARG_REQUIRED, "documents");
        }
        requireWritableUpdate(command);
    }

    /**
     * The driver refuses these shapes only when the write is sent. Refusing them here keeps a bad
     * update from failing part-way through a batch whose earlier operations already ran.
     */
    private static void requireWritableUpdate(MongoCommand command) {
        var update = command.update();
        switch (command.operation()) {
            case UPDATE_ONE, UPDATE_MANY, FIND_ONE_AND_UPDATE -> {
                if (update == null || update.isEmpty()
                        || !update.keySet().stream().allMatch(key -> key.startsWith("$"))) {
                    throw new MongoParseException(ARG_REQUIRED, "update");
                }
            }
            case REPLACE_ONE -> {
                if (update == null || update.keySet().stream().anyMatch(key ->
                        key.startsWith("$") && !REPLACEMENT_DOLLAR_KEYS.contains(key))) {
                    throw new MongoParseException(ARG_REQUIRED, "replacement");
                }
            }
            default -> { /* no update document */ }
        }
    }

    // ---- helpers ----------------------------------------------------------------------------

    private record Segment(String name, String args) {
    }

    private static MongoBatch.Step single(MongoCommand command) {
        return new MongoBatch.Step(List.of(command), true);
    }

    private static void requireExtraSegments(List<Segment> segments, int expected) {
        if (segments.size() > expected) {
            throw new MongoParseException("error.mongo.unsupported_modifier",
                    segments.get(expected).name());
        }
    }

    private static Document docArg(List<String> args, int index) {
        if (index >= args.size()) {
            return null;
        }
        return MongoJson.parseDocument(args.get(index));
    }

    private static Document requireDoc(List<String> args, int index, String what) {
        var doc = docArg(args, index);
        if (doc == null) {
            throw new MongoParseException(ARG_REQUIRED, what);
        }
        return doc;
    }

    private static List<Document> arrayArg(List<String> args, int index, String what) {
        if (index >= args.size()) {
            throw new MongoParseException(ARG_REQUIRED, what);
        }
        return MongoJson.parseDocumentArray(args.get(index));
    }

    private static String requireString(List<String> args, int index, String what) {
        if (index >= args.size()) {
            throw new MongoParseException(ARG_REQUIRED, what);
        }
        return asString(MongoJson.parseValue(args.get(index)), what);
    }

    private static int requireInt(List<String> args, String what) {
        if (args.isEmpty()) {
            throw new MongoParseException(ARG_REQUIRED, what);
        }
        var value = MongoJson.parseValue(args.get(0));
        if (value instanceof Number n) {
            return n.intValue();
        }
        throw new MongoParseException(ARG_REQUIRED, what);
    }

    private static String asString(Object value, String what) {
        if (value instanceof String s && !s.isBlank()) {
            return s;
        }
        throw new MongoParseException(ARG_REQUIRED, what);
    }

    private static Document asDocument(Object value) {
        if (value == null) {
            return new Document();
        }
        if (value instanceof Document d) {
            return d;
        }
        throw new MongoParseException("error.mongo.expected_object");
    }

    private static Document docField(Document doc, String field) {
        var value = doc.get(field);
        return value == null ? null : asDocument(value);
    }

    private static Document requireField(Document doc, String field, String what) {
        var value = doc.get(field);
        if (value == null) {
            throw new MongoParseException(ARG_REQUIRED, what);
        }
        return asDocument(value);
    }

    private static Integer intField(Document doc, String field) {
        var value = doc.get(field);
        return value instanceof Number n ? n.intValue() : null;
    }

    @SuppressWarnings("unchecked")
    private static List<Document> docArrayField(Document doc, String field, String what) {
        var value = doc.get(field);
        if (!(value instanceof List<?> list) || list.isEmpty()) {
            throw new MongoParseException(ARG_REQUIRED, what);
        }
        for (var element : list) {
            if (!(element instanceof Document)) {
                throw new MongoParseException("error.mongo.expected_object");
            }
        }
        return (List<Document>) list;
    }

    private static <T> T raise(String key) {
        throw new MongoParseException(key);
    }

    private InvalidSqlException invalid(String key, Object... args) {
        return new InvalidSqlException(messages.get(key, args));
    }
}
