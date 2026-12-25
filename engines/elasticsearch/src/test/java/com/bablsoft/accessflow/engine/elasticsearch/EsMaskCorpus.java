package com.bablsoft.accessflow.engine.elasticsearch;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Requests against an index whose {@code ssn} (at any depth) and {@code salary} are masked, each
 * with what must happen to the one returned value a request computes: {@code _score}. The unit
 * tests check the decision against it; the integration tests of both flavours seed the index on a
 * server, run every request through the engine and look for the stored values in what comes back.
 */
final class EsMaskCorpus {

    static final String INDEX = "people-mask";
    static final UUID SSN_POLICY = UUID.randomUUID();
    static final UUID SALARY_POLICY = UUID.randomUUID();
    static final List<ColumnMaskDirective> MASKS = List.of(
            new ColumnMaskDirective("ssn", MaskingStrategy.PARTIAL, Map.of(), SSN_POLICY),
            new ColumnMaskDirective("salary", MaskingStrategy.FULL, Map.of(), SALARY_POLICY));

    /** The hidden part of every stored number, and each salary in full. */
    static final List<String> HIDDEN = List.of("123-45", "987-65", "555-66", "111-22", "444-55",
            "777-88", "222-33", "91234", "87654", "76543");

    /** Everything a search may name a column after: the meta fields and the stored fields. */
    static final Set<String> KNOWN_COLUMNS = Set.of("_id", "_index", "_score", "name", "ssn", "salary",
            "profile", "profile.ssn", "contacts", "hired", "tenant");

    /**
     * {@code ssn_alias} and {@code pay} are alias fields; {@code all_ids} and {@code salary_copy}
     * are {@code copy_to} targets; {@code ssn.raw} is a sub-field. None of them is in
     * {@code _source}, and each lets a query score by a masked field under another name.
     */
    static final String MAPPING = """
            {"mappings":{"properties":{
              "name":{"type":"text","fields":{"keyword":{"type":"keyword"}}},
              "ssn":{"type":"keyword","copy_to":"all_ids","fields":{"raw":{"type":"keyword"}}},
              "all_ids":{"type":"keyword"},
              "ssn_alias":{"type":"alias","path":"ssn"},
              "salary":{"type":"long","copy_to":["salary_copy"]},
              "salary_copy":{"type":"long"},
              "pay":{"type":"alias","path":"salary"},
              "hired":{"type":"date"},
              "tenant":{"type":"keyword"},
              "profile":{"properties":{"ssn":{"type":"keyword"},"city":{"type":"keyword"}}},
              "contacts":{"type":"nested","properties":{"ssn":{"type":"keyword"},"kind":{"type":"keyword"}}}
            }}}
            """;

    /** The third document spells a nested field as one dotted key, which {@code _source} keeps. */
    static final String BULK = """
            {"index":{"_id":"1"}}
            {"name":"Ada Lovelace","ssn":"123-45-6789","salary":91234,"hired":"2019-03-04","tenant":"acme","profile":{"ssn":"111-22-3333","city":"London"},"contacts":[{"ssn":"222-33-4444","kind":"spouse"}]}
            {"index":{"_id":"2"}}
            {"name":"Bo Diddley","ssn":"987-65-4321","salary":87654,"hired":"2021-07-08","tenant":"acme","profile":{"ssn":"444-55-6666","city":"Paris"}}
            {"index":{"_id":"3"}}
            {"name":"Cy Young","ssn":"555-66-7777","salary":76543,"hired":"2023-01-02","tenant":"globex","profile.ssn":"777-88-9999"}
            """;

    /** What becomes of the score column. */
    enum Score {
        /** The number the server computed. */
        RETURNED,
        /** {@code ***}: a scoring clause reads a masked field. */
        HIDDEN,
        /** A sorted search has no score column. */
        NO_COLUMN
    }

    /**
     * @param request  the submitted envelope
     * @param score    what becomes of {@code _score}
     * @param policies the policies a hidden score must report
     */
    record Probe(String request, Score score, Set<UUID> policies) {

        @Override
        public String toString() {
            return request;
        }
    }

    private EsMaskCorpus() {
    }

    static List<Probe> probes() {
        var probes = new ArrayList<Probe>();
        documents(probes);
        partsTheEnvelopeDoesNotCarry(probes);
        sorted(probes);
        scoredByAnUnmaskedField(probes);
        scoredByAMaskedField(probes);
        scoredThroughAnotherName(probes);
        filteredOnly(probes);
        everyField(probes);
        return probes;
    }

    private static void documents(List<Probe> probes) {
        returned(probes, "");
        returned(probes, "\"query\":{\"match_all\":{}}");
        probes.add(new Probe("{\"get\":\"" + INDEX + "\",\"id\":\"1\"}", Score.RETURNED, Set.of()));
        probes.add(new Probe("{\"mget\":\"" + INDEX + "\",\"ids\":[\"1\",\"2\",\"3\"]}", Score.RETURNED,
                Set.of()));
        returned(probes, "\"_source\":[\"ssn\"]");
        returned(probes, "\"_source\":[\"s*\"]");
        returned(probes, "\"_source\":[\"profile.*\",\"contacts.*\"]");
        returned(probes, "\"_source\":{\"includes\":[\"*\"],\"excludes\":[\"name\"]}");
        returned(probes, "\"_source\":false");
        returned(probes, "\"size\":2,\"from\":1");
    }

    /** Dropped before the request is sent, so the server computes none of them. */
    private static void partsTheEnvelopeDoesNotCarry(List<Probe> probes) {
        returned(probes, "\"aggs\":{\"by\":{\"terms\":{\"field\":\"ssn\"},\"aggs\":{\"top\":{\"top_hits\":{}}}}}");
        returned(probes, "\"aggregations\":{\"pay\":{\"stats\":{\"field\":\"salary\"}},"
                + "\"lo\":{\"min\":{\"field\":\"salary\"}},\"n\":{\"cardinality\":{\"field\":\"ssn\"}},"
                + "\"h\":{\"histogram\":{\"field\":\"salary\",\"interval\":10}},"
                + "\"c\":{\"composite\":{\"sources\":[{\"s\":{\"terms\":{\"field\":\"ssn\"}}}]}}}");
        returned(probes, "\"highlight\":{\"fields\":{\"ssn\":{}}}");
        returned(probes, "\"fields\":[\"ssn\",\"s*\",{\"field\":\"salary\",\"format\":\"#\"}]");
        returned(probes, "\"docvalue_fields\":[\"ssn\",\"ssn.raw\",\"salary\"]");
        returned(probes, "\"stored_fields\":[\"ssn\"]");
        returned(probes, "\"collapse\":{\"field\":\"ssn\",\"inner_hits\":{\"name\":\"same\"}}");
        returned(probes, "\"suggest\":{\"s\":{\"text\":\"123\",\"term\":{\"field\":\"ssn\"}}}");
        returned(probes, "\"explain\":true,\"profile\":true");
        returned(probes, "\"track_total_hits\":true,\"terminate_after\":10");
    }

    private static void sorted(List<Probe> probes) {
        unscored(probes, "\"sort\":[{\"ssn\":\"asc\"}]");
        unscored(probes, "\"sort\":[{\"salary\":\"desc\"}]");
        unscored(probes, "\"sort\":[{\"ssn.raw\":\"asc\"},\"_score\"]");
        unscored(probes, "\"sort\":[{\"pay\":\"desc\"}],\"query\":{\"function_score\":"
                + "{\"field_value_factor\":{\"field\":\"salary\"},\"boost_mode\":\"replace\"}}");
    }

    private static void scoredByAnUnmaskedField(List<Probe> probes) {
        returned(probes, "\"query\":{\"match\":{\"name\":\"ada\"}}");
        returned(probes, "\"query\":{\"multi_match\":{\"query\":\"ada\",\"fields\":[\"name^2\",\"tenant\"]}}");
        returned(probes, "\"query\":{\"simple_query_string\":{\"query\":\"ada\",\"fields\":[\"name\"]}}");
        returned(probes, "\"query\":{\"prefix\":{\"name.keyword\":{\"value\":\"Ada\"}}}");
        returned(probes, "\"query\":{\"nested\":{\"path\":\"contacts\",\"inner_hits\":{},"
                + "\"query\":{\"term\":{\"contacts.kind\":\"spouse\"}}}}");
        returned(probes, "\"query\":{\"distance_feature\":{\"field\":\"hired\",\"origin\":\"now\",\"pivot\":\"7d\"}}");
    }

    private static void scoredByAMaskedField(List<Probe> probes) {
        hidden(probes, "\"query\":{\"term\":{\"ssn\":\"123-45-6789\"}}", SSN_POLICY);
        hidden(probes, "\"query\":{\"match\":{\"ssn\":{\"query\":\"123-45-6789\"}}}", SSN_POLICY);
        hidden(probes, "\"query\":{\"exists\":{\"field\":\"ssn\"}}", SSN_POLICY);
        hidden(probes, "\"query\":{\"term\":{\"profile.ssn\":\"111-22-3333\"}}", SSN_POLICY);
        hidden(probes, "\"query\":{\"range\":{\"salary\":{\"gte\":80000}}}", SALARY_POLICY);
        // The score is the salary itself.
        hidden(probes, "\"query\":{\"function_score\":{\"field_value_factor\":{\"field\":\"salary\"},"
                + "\"boost_mode\":\"replace\"}}", SALARY_POLICY);
        hidden(probes, "\"query\":{\"function_score\":{\"gauss\":{\"salary\":{\"origin\":90000,"
                + "\"scale\":1000}}}}", SALARY_POLICY);
        hidden(probes, "\"query\":{\"dis_max\":{\"queries\":[{\"match\":{\"name\":\"ada\"}},"
                + "{\"term\":{\"ssn\":\"987-65-4321\"}}]}}", SSN_POLICY);
        hidden(probes, "\"query\":{\"bool\":{\"should\":[{\"term\":{\"ssn\":\"987-65-4321\"}},"
                + "{\"range\":{\"salary\":{\"gte\":1}}}]}}", SSN_POLICY, SALARY_POLICY);
        hidden(probes, "\"query\":{\"multi_match\":{\"query\":\"123-45-6789\",\"fields\":[\"ssn^2\"]}}",
                SSN_POLICY);
        hidden(probes, "\"query\":{\"multi_match\":{\"query\":\"123-45-6789\",\"fields\":[\"ss*\"]}}",
                SSN_POLICY);
        hidden(probes, "\"query\":{\"nested\":{\"path\":\"contacts\",\"inner_hits\":{},"
                + "\"query\":{\"term\":{\"contacts.ssn\":\"222-33-4444\"}}}}", SSN_POLICY);
    }

    /** Names the masked field does not carry; only the index mapping says what they stand for. */
    private static void scoredThroughAnotherName(List<Probe> probes) {
        hidden(probes, "\"query\":{\"term\":{\"ssn.raw\":\"123-45-6789\"}}", SSN_POLICY);
        hidden(probes, "\"query\":{\"term\":{\"ssn_alias\":\"123-45-6789\"}}", SSN_POLICY);
        hidden(probes, "\"query\":{\"term\":{\"all_ids\":\"123-45-6789\"}}", SSN_POLICY);
        hidden(probes, "\"query\":{\"function_score\":{\"field_value_factor\":{\"field\":\"pay\"},"
                + "\"boost_mode\":\"replace\"}}", SALARY_POLICY);
        hidden(probes, "\"query\":{\"function_score\":{\"field_value_factor\":{\"field\":\"salary_copy\"},"
                + "\"boost_mode\":\"replace\"}}", SALARY_POLICY);
        hidden(probes, "\"query\":{\"multi_match\":{\"query\":\"123-45-6789\",\"fields\":[\"all_*\"]}}",
                SSN_POLICY);
    }

    /** A filter decides which hits come back and adds nothing to their score. */
    private static void filteredOnly(List<Probe> probes) {
        returned(probes, "\"query\":{\"bool\":{\"filter\":[{\"term\":{\"ssn\":\"123-45-6789\"}}]}}");
        returned(probes, "\"query\":{\"bool\":{\"must\":[{\"match\":{\"name\":\"ada\"}}],"
                + "\"filter\":{\"range\":{\"salary\":{\"gte\":1}}}}}");
        returned(probes, "\"query\":{\"bool\":{\"must_not\":[{\"term\":{\"ssn\":\"987-65-4321\"}}]}}");
        returned(probes, "\"query\":{\"constant_score\":{\"filter\":{\"term\":{\"ssn\":\"123-45-6789\"}}}}");
        returned(probes, "\"query\":{\"bool\":{\"filter\":[{\"query_string\":{\"query\":\"ssn:123*\"}}]}}");
    }

    /** No field is named, or the text of the query names them itself: any field may be read. */
    private static void everyField(List<Probe> probes) {
        hidden(probes, "\"query\":{\"query_string\":{\"query\":\"ssn:123*\"}}", SSN_POLICY, SALARY_POLICY);
        hidden(probes, "\"query\":{\"query_string\":{\"query\":\"ada\",\"default_field\":\"name\"}}",
                SSN_POLICY, SALARY_POLICY);
        hidden(probes, "\"query\":{\"multi_match\":{\"query\":\"123-45-6789\"}}", SSN_POLICY,
                SALARY_POLICY);
        hidden(probes, "\"query\":{\"simple_query_string\":{\"query\":\"ada\"}}", SSN_POLICY,
                SALARY_POLICY);
        hidden(probes, "\"query\":{\"multi_match\":{\"query\":\"ada\",\"fields\":[\"*\"]}}", SSN_POLICY,
                SALARY_POLICY);
    }

    /** Requests the engine refuses before they reach the server, masks or not. */
    static List<String> refused() {
        return List.of(
                search("\"script_fields\":{\"x\":{\"script\":\"doc['ssn'].value\"}}"),
                search("\"runtime_mappings\":{\"x\":{\"type\":\"keyword\",\"script\":\"emit(doc['ssn'].value)\"}}"),
                search("\"aggs\":{\"a\":{\"scripted_metric\":{\"map_script\":\"1\"}}}"),
                search("\"aggs\":{\"a\":{\"terms\":{\"script\":\"doc['ssn'].value\"}}}"),
                search("\"sort\":[{\"_script\":{\"type\":\"string\",\"script\":\"doc['ssn'].value\"}}]"),
                search("\"query\":{\"script_score\":{\"query\":{\"match_all\":{}},"
                        + "\"script\":{\"source\":\"doc['salary'].value\"}}}"),
                search("\"query\":{\"function_score\":{\"script_score\":{\"script\":\"doc['salary'].value\"}}}"),
                search("\"query\":{\"wrapper\":{\"query\":\"eyJtYXRjaF9hbGwiOnt9fQ==\"}}"),
                search("\"query\":{\"terms\":{\"name\":{\"index\":\"" + INDEX + "\",\"id\":\"1\",\"path\":\"ssn\"}}}"));
    }

    static String search(String rest) {
        return "{\"search\":\"" + INDEX + "\"" + (rest.isEmpty() ? "" : "," + rest) + "}";
    }

    private static void returned(List<Probe> probes, String rest) {
        probes.add(new Probe(search(rest), Score.RETURNED, Set.of()));
    }

    private static void unscored(List<Probe> probes, String rest) {
        probes.add(new Probe(search(rest), Score.NO_COLUMN, Set.of()));
    }

    private static void hidden(List<Probe> probes, String rest, UUID... policies) {
        probes.add(new Probe(search(rest), Score.HIDDEN, Set.of(policies)));
    }

    // ---- what a live result must look like -------------------------------------------------------

    /** Checks one probe's result under the masks against the same request run without them. */
    static void check(Probe probe, SelectExecutionResult unmasked, SelectExecutionResult masked) {
        var names = masked.columns().stream().map(column -> column.name()).toList();
        assertThat(KNOWN_COLUMNS).as("only meta fields and stored fields come back").containsAll(names);
        assertThat(masked.rows()).hasSameSizeAs(unmasked.rows());
        var rendered = String.valueOf(masked.rows());
        assertThat(HIDDEN).allSatisfy(part -> assertThat(rendered).doesNotContain(part));

        for (var row : masked.rows()) {
            assertFieldsAreMasked(names, row);
        }
        int name = names.indexOf("name");
        if (name >= 0) {
            assertThat(column(masked, name)).isEqualTo(column(unmasked, name));
        }
        int score = names.indexOf("_score");
        switch (probe.score()) {
            case NO_COLUMN -> assertThat(score).isNegative();
            case RETURNED -> {
                assertThat(column(masked, score)).isEqualTo(column(unmasked, score));
                assertThat(masked.columns().get(score).restricted()).isFalse();
            }
            case HIDDEN -> {
                assertThat(masked.rows()).isNotEmpty();
                assertThat(column(masked, score)).containsOnly("***");
                assertThat(masked.columns().get(score).restricted()).isTrue();
                assertThat(masked.appliedMaskingPolicyIds()).containsAll(probe.policies());
            }
        }
    }

    private static void assertFieldsAreMasked(List<String> names, List<Object> row) {
        for (int i = 0; i < names.size(); i++) {
            var value = row.get(i);
            if (value == null) {
                continue;
            }
            switch (names.get(i)) {
                case "ssn", "profile.ssn" -> assertThat(String.valueOf(value)).matches("\\*{7}\\d{4}");
                case "salary" -> assertThat(value).isEqualTo("***");
                case "profile" -> assertThat(String.valueOf(((Map<?, ?>) value).get("ssn")))
                        .matches("\\*{7}\\d{4}|null");
                default -> {
                    // Not a masked field; the search for the stored values covers it.
                }
            }
        }
    }

    private static List<String> column(SelectExecutionResult result, int index) {
        return result.rows().stream().map(row -> String.valueOf(row.get(index))).sorted().toList();
    }
}
