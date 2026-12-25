package com.bablsoft.accessflow.engine.elasticsearch;

import tools.jackson.databind.JsonNode;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * What the field names of a query stand for, read from the index mapping. A pattern
 * ({@code ss*}) stands for the mapped fields it matches. An {@code alias} field stands for its
 * {@code path}, and the target of a {@code copy_to} holds what its sources hold: neither appears
 * in {@code _source}, but a query can score by either, so a name in a scoring clause is followed
 * back to the fields behind it before it is compared with the masks. A runtime (or OpenSearch
 * derived) field is computed by a script that is not read here; a query that names one may read
 * anything, and so may a pattern that reaches into a field whose keys the mapping does not list.
 */
final class EsFieldLineage {

    /**
     * @param names   the fields the names of a query stand for, lowercased
     * @param unknown whether one of them is computed by a script
     */
    record Expanded(Set<String> names, boolean unknown) {
    }

    private final Set<String> fields = new LinkedHashSet<>();
    private final Map<String, Set<String>> sources = new LinkedHashMap<>();
    private final Set<String> computed = new LinkedHashSet<>();
    /** Fields whose keys the mapping does not list ({@code flattened}, {@code flat_object}). */
    private final Set<String> unlisted = new LinkedHashSet<>();

    private EsFieldLineage() {
    }

    /** Reads a {@code GET /<index>/_mapping} response; an index pattern answers with several. */
    static EsFieldLineage of(JsonNode mappingResponse) {
        var lineage = new EsFieldLineage();
        if (mappingResponse != null && mappingResponse.isObject()) {
            for (var index : mappingResponse.properties()) {
                var mappings = index.getValue().path("mappings");
                lineage.readProperties(mappings.path("properties"), "");
                lineage.readComputed(mappings.path("runtime"));
                lineage.readComputed(mappings.path("derived"));
            }
        }
        return lineage;
    }

    private void readProperties(JsonNode properties, String prefix) {
        if (!properties.isObject()) {
            return;
        }
        for (var entry : properties.properties()) {
            var path = (prefix + entry.getKey()).toLowerCase(Locale.ROOT);
            var field = entry.getValue();
            fields.add(path);
            if ("alias".equals(field.path("type").asString("")) && field.path("path").isString()) {
                addSource(path, field.path("path").asString());
            }
            var type = field.path("type").asString("");
            if (type.equals("flattened") || type.equals("flat_object")) {
                unlisted.add(path);
            }
            var copyTo = field.path("copy_to");
            if (copyTo.isString()) {
                addSource(copyTo.asString(), path);
            } else if (copyTo.isArray()) {
                for (var target : copyTo) {
                    if (target.isString()) {
                        addSource(target.asString(), path);
                    }
                }
            }
            if (field.path("fields").isObject()) {
                for (var subField : field.path("fields").propertyNames()) {
                    fields.add(path + "." + subField.toLowerCase(Locale.ROOT));
                }
            }
            readProperties(field.path("properties"), path + ".");
        }
    }

    private void addSource(String name, String source) {
        sources.computeIfAbsent(name.toLowerCase(Locale.ROOT), k -> new LinkedHashSet<>())
                .add(source.toLowerCase(Locale.ROOT));
    }

    private void readComputed(JsonNode computedFields) {
        if (computedFields.isObject()) {
            for (var name : computedFields.propertyNames()) {
                computed.add(name.toLowerCase(Locale.ROOT));
            }
        }
    }

    /**
     * The fields a query's names and patterns stand for. A name is kept as written (a field the
     * mapping does not list reads nothing, and a search term is no field at all); a pattern is
     * replaced by the mapped fields it matches.
     */
    Expanded expand(Collection<String> names) {
        var out = new LinkedHashSet<String>();
        boolean unknown = false;
        for (var raw : names) {
            var written = raw.trim().toLowerCase(Locale.ROOT);
            // "title^3" names the field "title"; both spellings are tried.
            int caret = written.lastIndexOf('^');
            var name = caret > 0 ? written.substring(0, caret) : written;
            var named = new LinkedHashSet<String>();
            if (name.indexOf('*') < 0) {
                named.add(written);
                named.add(name);
            } else {
                for (var field : fields) {
                    if (matches(name, field)) {
                        named.add(field);
                    }
                }
                for (var field : computed) {
                    unknown |= matches(name, field);
                }
                for (var field : unlisted) {
                    // The pattern may reach a key under it that no mapping names.
                    unknown |= matches(name, field + ".*");
                }
            }
            out.addAll(named);
            for (var field : named) {
                for (var entry : sources.entrySet()) {
                    if (isAtOrUnder(field, entry.getKey())) {
                        out.addAll(entry.getValue());
                    }
                }
                for (var scripted : computed) {
                    unknown |= isAtOrUnder(field, scripted);
                }
            }
        }
        return new Expanded(out, unknown);
    }

    /** Whether {@code name} is {@code field} or a sub-field of it. */
    private static boolean isAtOrUnder(String name, String field) {
        return name.equals(field) || name.startsWith(field + ".");
    }

    /**
     * Whether some name matches both patterns, where {@code *} stands for any run of characters.
     * With a plain name on one side this is the server's own wildcard match.
     */
    static boolean matches(String a, String b) {
        var reachable = new boolean[a.length() + 1][b.length() + 1];
        reachable[0][0] = true;
        for (int i = 0; i <= a.length(); i++) {
            for (int j = 0; j <= b.length(); j++) {
                if (!reachable[i][j]) {
                    continue;
                }
                boolean starA = i < a.length() && a.charAt(i) == '*';
                boolean starB = j < b.length() && b.charAt(j) == '*';
                if (starA) {
                    reachable[i + 1][j] = true;
                    if (j < b.length()) {
                        reachable[i][j + 1] = true;
                    }
                }
                if (starB) {
                    reachable[i][j + 1] = true;
                    if (i < a.length()) {
                        reachable[i + 1][j] = true;
                    }
                }
                if (!starA && !starB && i < a.length() && j < b.length()
                        && a.charAt(i) == b.charAt(j)) {
                    reachable[i + 1][j + 1] = true;
                }
            }
        }
        return reachable[a.length()][b.length()];
    }
}
