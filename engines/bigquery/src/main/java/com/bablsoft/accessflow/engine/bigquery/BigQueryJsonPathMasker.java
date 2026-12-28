package com.bablsoft.accessflow.engine.bigquery;

import com.bablsoft.accessflow.core.api.ColumnMasker;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.IOException;
import java.io.StringReader;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Applies a nested mask to a value BigQuery returns as text but which holds JSON: a {@code JSON}
 * column, or a {@code STRING} column that stores a JSON document. The mask's path is followed
 * through the document the way {@link BigQueryResultMapper} follows it through a STRUCT — key
 * names compared without case, an array standing for each of its elements — and the document is
 * written back with only the addressed values replaced. A document none of whose keys the path
 * names is returned as it came.
 *
 * <p>A JSON string whose text is itself a document is followed into as well — BigQuery's emulator
 * returns a JSON field of a STRUCT that way, and documents often carry another one as a string.
 *
 * <p>Text that starts none of these is returned as it is: a path cannot lead anywhere inside it.
 * Text that starts an object or array but cannot be read as strict JSON is replaced by
 * {@link ColumnMasker#FULL_MASK}, because the value the mask protects may be inside it.
 */
final class BigQueryJsonPathMasker {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();

    /** The parser skips one in front of a document, so the look at its first character does too. */
    private static final char BYTE_ORDER_MARK = (char) 0xFEFF;

    private final MaskingStrategy strategy;
    private final Map<String, String> params;
    private boolean changed;

    private BigQueryJsonPathMasker(MaskingStrategy strategy, Map<String, String> params) {
        this.strategy = strategy;
        this.params = params;
    }

    /**
     * @param text the value as BigQuery returned it
     * @param path the lowercase field names still to follow below the column, never empty
     * @return {@code text} itself when no key in it is named by {@code path}
     */
    static String mask(String text, List<String> path, MaskingStrategy strategy,
                       Map<String, String> params) {
        char first = firstCharacter(text);
        if (first != '{' && first != '[' && first != '"') {
            return text;
        }
        JsonElement root;
        try {
            root = parse(text);
        } catch (JsonParseException | IOException ex) {
            // Not strict JSON, or nested deeper than the parser follows. Text that only opens
            // with a quote is ordinary text; an object or array may hold the value.
            return first == '"' ? text : ColumnMasker.FULL_MASK;
        }
        var masker = new BigQueryJsonPathMasker(strategy, params);
        var masked = masker.follow(root, path);
        return masker.changed ? GSON.toJson(masked) : text;
    }

    /** The first character that is not whitespace; 0 when there is none. */
    private static char firstCharacter(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (!Character.isWhitespace(text.charAt(i)) && text.charAt(i) != BYTE_ORDER_MARK) {
                return text.charAt(i);
            }
        }
        return 0;
    }

    private static JsonElement parse(String text) throws IOException {
        try (var reader = new JsonReader(new StringReader(text))) {
            reader.setStrictness(Strictness.STRICT);
            var root = JsonParser.parseReader(reader);
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw new JsonParseException("trailing content");
            }
            return root;
        }
    }

    private JsonElement follow(JsonElement element, List<String> path) {
        if (path.isEmpty()) {
            return maskWhole(element);
        }
        if (element.isJsonObject()) {
            var out = new JsonObject();
            for (var entry : element.getAsJsonObject().entrySet()) {
                int used = segmentsNaming(entry.getKey(), path);
                // A document may repeat a name, and the parser keeps the last value only. Once
                // the path names a key the document is written back from what was read, so a
                // value the walk never saw cannot stay behind in the text.
                changed |= used > 0;
                out.add(entry.getKey(), used == 0 ? entry.getValue()
                        : follow(entry.getValue(), path.subList(used, path.size())));
            }
            return out;
        }
        if (element.isJsonArray()) {
            var out = new JsonArray();
            for (var item : element.getAsJsonArray()) {
                out.add(follow(item, path));
            }
            return out;
        }
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
            var inner = element.getAsString();
            var masked = mask(inner, path, strategy, params);
            if (!masked.equals(inner)) {
                changed = true;
                return new JsonPrimitive(masked);
            }
        }
        return element;
    }

    /**
     * How many leading segments of {@code path} spell {@code key}; 0 when it is not named. A JSON
     * key may itself contain dots, which a mask reference cannot tell from nesting, so a key is
     * also matched against the segments joined back together.
     */
    private static int segmentsNaming(String key, List<String> path) {
        var name = key.toLowerCase(Locale.ROOT);
        var joined = new StringBuilder();
        for (int used = 1; used <= path.size(); used++) {
            if (used > 1) {
                joined.append('.');
            }
            joined.append(path.get(used - 1));
            if (name.contentEquals(joined)) {
                return used;
            }
            if (!name.startsWith(joined.toString())) {
                return 0;
            }
        }
        return 0;
    }

    private JsonElement maskWhole(JsonElement element) {
        if (element.isJsonNull()) {
            return JsonNull.INSTANCE;
        }
        changed = true;
        if (strategy == MaskingStrategy.FULL) {
            return new JsonPrimitive(ColumnMasker.FULL_MASK);
        }
        if (element.isJsonObject()) {
            var out = new JsonObject();
            for (var entry : element.getAsJsonObject().entrySet()) {
                out.add(entry.getKey(), maskWhole(entry.getValue()));
            }
            return out;
        }
        if (element.isJsonArray()) {
            var out = new JsonArray();
            for (var item : element.getAsJsonArray()) {
                out.add(maskWhole(item));
            }
            return out;
        }
        return new JsonPrimitive(ColumnMasker.apply(strategy, element.getAsString(), params));
    }
}
