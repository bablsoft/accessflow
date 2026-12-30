package com.bablsoft.accessflow.core.internal;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.json.JsonMapper;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class OpaqueJsonTest {

    private final OpaqueJson json = new OpaqueJson(JsonMapper.builder()
            .changeDefaultPropertyInclusion(inclusion -> inclusion
                    .withValueInclusion(JsonInclude.Include.NON_NULL)
                    .withContentInclusion(JsonInclude.Include.NON_NULL))
            .build());

    @Test
    void keepsNullsThatTheApplicationMapperWouldDrop() {
        var value = Collections.<String, Object>singletonMap("size", null);

        assertThat(json.write(value)).isEqualTo("{\"size\":null}");
        assertThat(json.readObject("{\"size\":null}")).isEqualTo(value);
    }

    @Test
    void writesAndMeasuresNumbersWithoutAnExponent() {
        assertThat(json.write(1.0e21)).isEqualTo("1000000000000000000000");
        assertThat(json.sizeOf(1.0e21)).isEqualTo(22);
    }

    @Test
    void measuresUtf8BytesNotCharacters() {
        assertThat(json.sizeOf("é")).isEqualTo(4);
    }

    static Stream<Object> storable() {
        return Stream.of("text", "\uD83D\uDE00", 1, 1.5, true, List.of(), Map.of("a", List.of(1, "b")),
                Collections.singletonMap("a", null));
    }

    @ParameterizedTest
    @MethodSource("storable")
    void acceptsWhatPostgresCanStore(Object value) {
        assertThat(OpaqueJson.isStorable(value)).isTrue();
    }

    @Test
    void countsNestedObjectsAndArrays() {
        assertThat(OpaqueJson.isDeeperThan(0, null)).isFalse();
        assertThat(OpaqueJson.isDeeperThan(0, "text")).isFalse();
        assertThat(OpaqueJson.isDeeperThan(0, Map.of())).isTrue();
        assertThat(OpaqueJson.isDeeperThan(1, List.of(1, "b"))).isFalse();
        assertThat(OpaqueJson.isDeeperThan(1, Arrays.asList(null, List.of()))).isTrue();
        assertThat(OpaqueJson.isDeeperThan(2, Map.of("a", 1, "b", List.of(1)))).isFalse();
        assertThat(OpaqueJson.isDeeperThan(2, Map.of("a", 1, "b", List.of(Map.of())))).isTrue();
    }

    static Stream<Object> notStorable() {
        return Stream.of("a\0b", "\uD83D", Double.POSITIVE_INFINITY, Double.NaN, Map.of("a\0", 1),
                Map.of("a", Map.of("b", "\0")), Arrays.asList(null, List.of("\uDE00")));
    }

    @ParameterizedTest
    @MethodSource("notStorable")
    void refusesWhatPostgresCannotStoreAtAnyDepth(Object value) {
        assertThat(OpaqueJson.isStorable(value)).isFalse();
    }
}
