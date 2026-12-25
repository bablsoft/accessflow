package com.bablsoft.accessflow.engine.elasticsearch;

import tools.jackson.databind.JsonNode;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * What the scoring clauses of a query may read. {@code _score} is the one value of a hit that the
 * query computes: {@code field_value_factor} returns a field's number as the score, a decay or
 * {@code distance_feature} function a number its value can be worked back from, and a plain
 * {@code match} a number that follows how often and where the term occurs. A clause in filter
 * context ({@code bool.filter}, {@code bool.must_not}, {@code constant_score.filter}) contributes
 * nothing to the score and is not read.
 *
 * <p>The Query DSL names a field either as an object key ({@code {"match": {"ssn": …}}}) or as a
 * string ({@code "field": "ssn"}, {@code "fields": ["ss*^2"]}), so every key and every string of a
 * scoring clause is collected as a name a field may have; a search term that happens to spell a
 * masked field only masks a score too many. Clauses that search every field unless told
 * otherwise, and {@code query_string}, whose text names fields itself, read every field.
 *
 * @param names      the keys and strings of the scoring clauses, as written
 * @param everyField whether a scoring clause may read any field of the index
 */
record EsScoreReads(Set<String> names, boolean everyField) {

    private static final EsScoreReads NOTHING = new EsScoreReads(Set.of(), false);

    /** Clauses that search every field when they carry no {@code fields}. */
    private static final Set<String> DEFAULT_TO_EVERY_FIELD = Set.of(
            "multi_match", "simple_query_string", "more_like_this", "combined_fields");

    boolean nothing() {
        return names.isEmpty() && !everyField;
    }

    static EsScoreReads of(JsonNode query) {
        if (query == null || !query.isObject() || query.isEmpty() || scoresEveryHitAlike(query)) {
            return NOTHING;
        }
        var collector = new Collector();
        collector.walk(query);
        return new EsScoreReads(collector.names, collector.everyField);
    }

    /** {@code match_all} and {@code ids} give every hit the same score, whatever its fields hold. */
    private static boolean scoresEveryHitAlike(JsonNode query) {
        return query.size() == 1 && (query.has("match_all") || query.has("ids"));
    }

    private static final class Collector {

        private final Set<String> names = new LinkedHashSet<>();
        private boolean everyField;

        void walk(JsonNode node) {
            if (node.isObject()) {
                for (var entry : node.properties()) {
                    clause(entry.getKey(), entry.getValue());
                }
            } else if (node.isArray()) {
                for (var element : node) {
                    walk(element);
                }
            } else if (node.isString()) {
                names.add(node.asString());
            }
        }

        private void clause(String key, JsonNode body) {
            names.add(key);
            var name = key.toLowerCase(Locale.ROOT);
            if (name.equals("query_string")
                    || (DEFAULT_TO_EVERY_FIELD.contains(name) && !namesItsFields(body))) {
                everyField = true;
            }
            if (!body.isObject()) {
                walk(body);
                return;
            }
            for (var entry : body.properties()) {
                // Matched as the server spells them: a clause spelled any other way is read in full.
                boolean filterContext = (key.equals("bool")
                        && (entry.getKey().equals("filter") || entry.getKey().equals("must_not")))
                        || (key.equals("constant_score") && entry.getKey().equals("filter"));
                if (!filterContext) {
                    clause(entry.getKey(), entry.getValue());
                }
            }
        }

        private static boolean namesItsFields(JsonNode body) {
            var fields = body.path("fields");
            return fields.isArray() && !fields.isEmpty();
        }
    }
}
