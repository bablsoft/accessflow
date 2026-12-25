package com.bablsoft.accessflow.engine.mongodb;

import org.bson.Document;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The collections an aggregation pipeline reads besides the one it runs on: the targets of
 * {@code $lookup}, {@code $graphLookup} and {@code $unionWith}, at any depth (a join stage may sit
 * in the sub-pipeline of another, or under {@code $facet}).
 *
 * <p>This is what the parser reports as referenced tables: the allow-list and the deny-list work
 * from collection names, so a stage whose source is not a plain name — an object, or no name at
 * all — is reported as {@link #UNKNOWN} instead of being left out. Refusing a join onto a policied
 * collection is {@link MongoRowSecurityApplier}'s job, not this class's.
 */
final class MongoPipelineSources {

    /** A source the pipeline does not name; no allow-list covers it and every deny-list refuses it. */
    static final String UNKNOWN = "*";

    private MongoPipelineSources() {
    }

    /** Lower-cased collection names, with {@link #UNKNOWN} for each source that has none. */
    static Set<String> of(List<Document> pipeline) {
        var sources = new LinkedHashSet<String>();
        collect(pipeline, sources);
        return sources;
    }

    private static void collect(Object value, Set<String> sources) {
        if (value instanceof Map<?, ?> map) {
            for (var entry : map.entrySet()) {
                var stage = String.valueOf(entry.getKey()).toLowerCase(Locale.ROOT);
                switch (stage) {
                    case "$lookup", "$graphlookup" -> sources.add(field(entry.getValue(), "from"));
                    case "$unionwith" -> sources.add(entry.getValue() instanceof String name
                            ? name(name)
                            : field(entry.getValue(), "coll"));
                    default -> { /* not a stage that reads another collection */ }
                }
                collect(entry.getValue(), sources);
            }
        } else if (value instanceof List<?> list) {
            for (var element : list) {
                collect(element, sources);
            }
        }
    }

    private static String field(Object stage, String field) {
        return stage instanceof Map<?, ?> body ? name(body.get(field)) : UNKNOWN;
    }

    private static String name(Object value) {
        return value instanceof String name && !name.isBlank()
                ? name.toLowerCase(Locale.ROOT)
                : UNKNOWN;
    }
}
