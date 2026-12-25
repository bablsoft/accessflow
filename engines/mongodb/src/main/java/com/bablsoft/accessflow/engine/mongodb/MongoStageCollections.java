package com.bablsoft.accessflow.engine.mongodb;

import org.bson.Document;

import java.util.List;
import java.util.Set;

/**
 * The collections an aggregation pipeline reads besides its own: the targets of {@code $lookup},
 * {@code $graphLookup} and {@code $unionWith}, at any depth — inside {@code $facet}, or inside
 * another such stage's own pipeline. Both the parser (so the host's allow-list and deny-list see
 * them) and the row-security applier (so a policied one is refused) read them from here.
 */
final class MongoStageCollections {

    private MongoStageCollections() {
    }

    /**
     * @param out receives every collection named by a plain string
     * @return {@code false} when a stage names its collection in another form, which this class
     *     cannot read
     */
    static boolean collect(Object node, Set<String> out) {
        if (node instanceof List<?> list) {
            for (var element : list) {
                if (!collect(element, out)) {
                    return false;
                }
            }
            return true;
        }
        if (!(node instanceof Document document)) {
            return true;
        }
        for (var entry : document.entrySet()) {
            var value = entry.getValue();
            boolean known = switch (entry.getKey()) {
                case "$lookup", "$graphLookup" -> value instanceof Document stage
                        && add(stage.get("from"), stage.containsKey("from"), out);
                case "$unionWith" -> value instanceof Document stage
                        ? add(stage.get("coll"), stage.containsKey("coll"), out)
                        : add(value, true, out);
                default -> true;
            };
            if (!known || !collect(value, out)) {
                return false;
            }
        }
        return true;
    }

    /** A stage with no collection at all ({@code $lookup} over {@code $documents}) reads none. */
    private static boolean add(Object name, boolean present, Set<String> out) {
        if (!present) {
            return true;
        }
        if (name instanceof String collection) {
            out.add(collection);
            return true;
        }
        return false;
    }
}
