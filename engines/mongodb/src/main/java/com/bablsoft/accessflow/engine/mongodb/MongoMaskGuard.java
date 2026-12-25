package com.bablsoft.accessflow.engine.mongodb;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.EngineMessages;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import org.bson.Document;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Keeps a masked or restricted field masked when a read gives its documents a new shape.
 *
 * <p>{@link MongoResultMapper} masks a value by the field it is returned under. A pipeline stage or
 * a computed find projection can return a field under another name ({@code {x: "$ssn"}},
 * {@code {_id: "$ssn"}}) or as part of a computed value, where no rule would find it. Such a read
 * is refused: a masked field can only be returned under its own name.
 *
 * <p>A stage can also move a whole document or sub-document ({@code "$$ROOT"}, {@code "$profile"},
 * the documents a {@code $lookup} adds). The field names inside survive that, so the mapper is told
 * the result is {@linkplain #inspect reshaped} and follows the names instead. The operators that
 * do not keep field names — they turn names into data, read a field by a computed name or render a
 * document as text — are refused as well.
 */
final class MongoMaskGuard {

    /** Stages that return the documents they receive, unchanged: they only pick, order or split. */
    private static final Set<String> PASS_THROUGH = Set.of(
            "$match", "$sort", "$limit", "$skip", "$sample", "$count", "$unwind");

    /** Operators whose result no longer carries the field names of what they read (lower-cased). */
    private static final Set<String> DETACHING = Set.of(
            "$objecttoarray", "$getfield", "$tostring", "$convert");

    private static final String REFUSED = "error.mongo.masked_field_reference";

    private final EngineMessages messages;

    MongoMaskGuard(EngineMessages messages) {
        this.messages = messages;
    }

    /**
     * Refuse a read that would return a masked or restricted field under another name.
     *
     * @return whether the read reshapes its documents, so that a field can come back under another
     *         parent than it has in the collection
     */
    boolean inspect(MongoCommand command, List<String> restrictedColumns,
                    List<ColumnMaskDirective> columnMasks) {
        var reshaping = reshapingPart(command);
        if (reshaping == null) {
            // A distinct only returns the values of its key, named after it.
            return command.operation() == MongoOperation.DISTINCT;
        }
        var names = protectedNames(restrictedColumns, columnMasks);
        if (names.isEmpty()) {
            return true;
        }
        if (command.operation() == MongoOperation.AGGREGATE) {
            scanPipeline(reshaping, names);
        } else {
            scan(reshaping, names);
        }
        return true;
    }

    /** The part of the command that shapes its output, or {@code null} when nothing does. */
    private static Object reshapingPart(MongoCommand command) {
        return switch (command.operation()) {
            case FIND -> computes(command.projection()) ? command.projection() : null;
            case AGGREGATE -> command.pipeline().stream()
                    .anyMatch(stage -> !PASS_THROUGH.containsAll(stage.keySet()))
                    ? command.pipeline()
                    : null;
            default -> null;
        };
    }

    /** A projection of plain include / exclude flags returns each field under its own path. */
    private static boolean computes(Object projection) {
        return switch (projection) {
            case null -> false;
            case Number ignored -> false;
            case Boolean ignored -> false;
            case Document fields -> fields.entrySet().stream()
                    .anyMatch(field -> field.getKey().startsWith("$") || computes(field.getValue()));
            default -> true;
        };
    }

    /** The last segment of every rule: the name of the field it protects. */
    private static Set<String> protectedNames(List<String> restrictedColumns,
                                              List<ColumnMaskDirective> columnMasks) {
        var names = new HashSet<String>();
        if (restrictedColumns != null) {
            restrictedColumns.forEach(ref -> addName(ref, names));
        }
        if (columnMasks != null) {
            columnMasks.forEach(mask -> addName(mask == null ? null : mask.columnRef(), names));
        }
        return names;
    }

    private static void addName(String ref, Set<String> names) {
        if (ref != null && !ref.isBlank()) {
            var path = ref.trim().toLowerCase(Locale.ROOT);
            names.add(path.substring(path.lastIndexOf('.') + 1));
        }
    }

    /**
     * A pass-through stage may read a protected field — to filter or order by it — because none
     * of what it reads comes back. That holds only for a stage, so the names are skipped here and
     * in the sub-pipelines of other stages, never inside an expression.
     */
    private void scanPipeline(Object pipeline, Set<String> names) {
        if (!(pipeline instanceof List<?> stages)) {
            scan(pipeline, names);
            return;
        }
        for (var stage : stages) {
            if (!(stage instanceof Map<?, ?> body)) {
                scan(stage, names);
                continue;
            }
            for (var entry : body.entrySet()) {
                var name = String.valueOf(entry.getKey());
                if (!PASS_THROUGH.contains(name)) {
                    scanStage(name, entry.getValue(), names);
                }
            }
        }
    }

    private void scanStage(String name, Object body, Set<String> names) {
        boolean facet = name.equals("$facet");
        boolean nests = facet || name.equals("$lookup") || name.equals("$unionWith");
        if (!nests || !(body instanceof Map<?, ?> fields)) {
            scan(body, names);
            return;
        }
        for (var field : fields.entrySet()) {
            if (facet || "pipeline".equals(field.getKey())) {
                scanPipeline(field.getValue(), names);
            } else {
                scan(field.getValue(), names);
            }
        }
    }

    private void scan(Object value, Set<String> names) {
        switch (value) {
            case Map<?, ?> document -> {
                for (var entry : document.entrySet()) {
                    var key = String.valueOf(entry.getKey());
                    if (DETACHING.contains(key.toLowerCase(Locale.ROOT))) {
                        throw refused(key);
                    }
                    scan(entry.getValue(), names);
                }
            }
            case List<?> list -> list.forEach(element -> scan(element, names));
            case String text when text.startsWith("$") -> requireUnprotected(text, names);
            case null, default -> { /* a literal */ }
        }
    }

    /**
     * {@code "$a.b"} reads the path {@code a.b}; {@code "$$var.a.b"} reads it from a variable.
     * Naming a protected field anywhere on the path reads it, or something inside it.
     */
    private void requireUnprotected(String reference, Set<String> names) {
        boolean variable = reference.startsWith("$$");
        var segments = reference.substring(variable ? 2 : 1).split("\\.");
        for (int i = variable ? 1 : 0; i < segments.length; i++) {
            if (names.contains(segments[i].toLowerCase(Locale.ROOT))) {
                throw refused(reference);
            }
        }
    }

    private InvalidSqlException refused(String reference) {
        var message = messages.get(REFUSED, reference);
        if (message.equals(REFUSED)) {
            // A host older than this key answers with the key itself, which would not say what
            // was refused; the message it does have names the reference.
            message = messages.get("error.mongo.forbidden_operator", reference);
        }
        return new InvalidSqlException(message);
    }
}
