package com.bablsoft.accessflow.engine.elasticsearch;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.core.api.QueryEngine;
import com.bablsoft.accessflow.core.api.QueryEngineExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryEngineSampleRequest;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SampleTableRequest;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.engine.elasticsearch.EsMaskCorpus.Probe;
import com.bablsoft.accessflow.engine.elasticsearch.EsMaskCorpus.Score;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Runs {@link EsMaskCorpus} through the engine against a live server: every request, with the
 * masks and without, and a search of everything that comes back for the stored values. One
 * subclass per flavour starts the server and seeds the index.
 */
abstract class EsMaskCorpusLiveChecks {

    abstract QueryEngine engine();

    abstract DatasourceConnectionDescriptor descriptor();

    static List<Probe> probes() {
        return EsMaskCorpus.probes();
    }

    static List<String> refused() {
        return EsMaskCorpus.refused();
    }

    /** Creates the corpus index and its documents straight on the server. */
    static void seed(String baseUrl) {
        send(baseUrl, "PUT", "/" + EsMaskCorpus.INDEX, EsMaskCorpus.MAPPING);
        var bulk = send(baseUrl, "POST", "/" + EsMaskCorpus.INDEX + "/_bulk?refresh=true",
                EsMaskCorpus.BULK);
        assertThat(bulk).contains("\"errors\":false");
    }

    private static String send(String baseUrl, String method, String path, String body) {
        var request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(body)).build();
        try {
            var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).as(response.body()).isLessThan(300);
            return response.body();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("probes")
    void noStoredValueComesBackRaw(Probe probe) {
        var unmasked = execute(probe.request(), List.of(), List.of());
        var masked = execute(probe.request(), List.of(), EsMaskCorpus.MASKS);
        EsMaskCorpus.check(probe, unmasked, masked);
    }

    /** The corpus would prove nothing if the unmasked requests did not return the values. */
    @Test
    void theStoredValuesAreThereToFind() {
        int documents = 0;
        int scores = 0;
        for (var probe : probes()) {
            var result = execute(probe.request(), List.of(), List.of());
            var names = result.columns().stream().map(column -> column.name()).toList();
            if (EsMaskCorpus.HIDDEN.stream().anyMatch(String.valueOf(result.rows())::contains)) {
                documents++;
            }
            int score = names.indexOf("_score");
            if (probe.score() == Score.HIDDEN && result.rows().stream()
                    .anyMatch(row -> String.valueOf(row.get(score)).matches("(91234|87654|76543)(\\.0)?"))) {
                scores++;
            }
        }
        assertThat(documents).isGreaterThan(50);
        // field_value_factor on the salary, its alias and its copy_to target.
        assertThat(scores).isEqualTo(3);
    }

    @ParameterizedTest
    @MethodSource("refused")
    void aScriptedOrUnreadableRequestIsRefusedAsBefore(String request) {
        assertThatThrownBy(() -> execute(request, List.of(), EsMaskCorpus.MASKS))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("error.elasticsearch.forbidden_construct");
        assertThatThrownBy(() -> execute(request, List.of(), List.of()))
                .isInstanceOf(InvalidSqlException.class);
    }

    @Test
    void aRestrictedColumnsEntryHidesTheScoreToo() {
        var request = EsMaskCorpus.search("\"query\":{\"function_score\":{\"field_value_factor\":"
                + "{\"field\":\"pay\"},\"boost_mode\":\"replace\"}}");
        var result = execute(request, List.of(EsMaskCorpus.INDEX + ".salary", "ssn"), List.of());
        int score = result.columns().stream().map(column -> column.name()).toList().indexOf("_score");
        assertThat(result.rows()).hasSize(3).allSatisfy(row -> assertThat(row.get(score)).isEqualTo("***"));
        assertThat(result.columns().get(score).restricted()).isTrue();
        assertThat(result.appliedMaskingPolicyIds()).isEmpty();
        assertThat(EsMaskCorpus.HIDDEN).allSatisfy(
                part -> assertThat(String.valueOf(result.rows())).doesNotContain(part));
    }

    /** A mask names its index; the matcher has never held it to that index, and neither does the score. */
    @Test
    void aMaskOnAnotherIndexCoversTheFieldAndItsScoreAlike() {
        var elsewhere = List.of(new ColumnMaskDirective("payroll.salary", MaskingStrategy.FULL, Map.of(),
                EsMaskCorpus.SALARY_POLICY));
        var plain = execute(EsMaskCorpus.search(""), List.of(), elsewhere);
        var names = plain.columns().stream().map(column -> column.name()).toList();
        assertThat(plain.rows()).allSatisfy(
                row -> assertThat(row.get(names.indexOf("salary"))).isEqualTo("***"));

        for (var field : List.of("salary", "pay", "salary_copy")) {
            var scored = execute(EsMaskCorpus.search("\"query\":{\"function_score\":{\"field_value_factor\":"
                    + "{\"field\":\"" + field + "\"},\"boost_mode\":\"replace\"}}"), List.of(), elsewhere);
            var columns = scored.columns().stream().map(column -> column.name()).toList();
            assertThat(scored.rows()).as(field).hasSize(3).allSatisfy(row -> {
                assertThat(row.get(columns.indexOf("_score"))).isEqualTo("***");
                assertThat(row.get(columns.indexOf("salary"))).isEqualTo("***");
            });
            assertThat(scored.appliedMaskingPolicyIds()).containsExactly(EsMaskCorpus.SALARY_POLICY);
        }
    }

    @Test
    void aMaskOnAnObjectCoversADottedKeyUnderIt() {
        var mask = new ColumnMaskDirective("profile", MaskingStrategy.FULL, Map.of(), UUID.randomUUID());
        var result = execute(EsMaskCorpus.search(""), List.of(), List.of(mask));
        var names = result.columns().stream().map(column -> column.name()).toList();
        assertThat(names).contains("profile", "profile.ssn");
        assertThat(result.rows()).allSatisfy(row -> {
            assertThat(row.get(names.indexOf("profile"))).isIn("***", null);
            assertThat(row.get(names.indexOf("profile.ssn"))).isIn("***", null);
        });
        assertThat(String.valueOf(result.rows())).doesNotContain("777-88", "111-22", "444-55");
        assertThat(result.columns().get(names.indexOf("profile.ssn")).restricted()).isTrue();
    }

    @Test
    void aSampleOfTheIndexIsMaskedByPath() {
        var request = new SampleTableRequest(descriptor().id(), descriptor().databaseName(),
                EsMaskCorpus.INDEX, List.of(), EsMaskCorpus.MASKS, List.of(), null, null);
        var result = (SelectExecutionResult) engine().sampleTable(new QueryEngineSampleRequest(request,
                descriptor(), 100, Duration.ofSeconds(30)));
        assertThat(result.rows()).hasSize(3);
        assertThat(EsMaskCorpus.HIDDEN).allSatisfy(
                part -> assertThat(String.valueOf(result.rows())).doesNotContain(part));
        assertThat(result.appliedMaskingPolicyIds())
                .containsExactlyInAnyOrder(EsMaskCorpus.SSN_POLICY, EsMaskCorpus.SALARY_POLICY);
    }

    @Test
    void aCountOverAMaskedFieldIsACountOfDocuments() {
        var request = "{\"count\":\"" + EsMaskCorpus.INDEX + "\",\"query\":{\"range\":{\"salary\":{\"gte\":80000}}}}";
        var result = execute(request, List.of(), EsMaskCorpus.MASKS);
        assertThat(result.rows()).containsExactly(List.of(2L));
        assertThat(result.appliedMaskingPolicyIds()).isEmpty();
    }

    private SelectExecutionResult execute(String request, List<String> restricted,
                                          List<ColumnMaskDirective> masks) {
        var execution = new QueryExecutionRequest(descriptor().id(), request, QueryType.SELECT, null,
                null, restricted, masks, List.of(), false, null);
        return (SelectExecutionResult) engine().execute(new QueryEngineExecutionRequest(execution,
                descriptor(), 1000, Duration.ofSeconds(30)));
    }
}
