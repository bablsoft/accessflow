package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.UserPreferenceInvalidException;
import com.bablsoft.accessflow.core.api.UserPreferenceInvalidException.Reason;
import com.bablsoft.accessflow.core.api.UserPreferenceNamespace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UserPreferenceDocumentValidatorTest {

    private static final String SEGMENT_32 = "a".repeat(32);

    private final UserPreferenceDocumentValidator validator =
            new UserPreferenceDocumentValidator(DefaultUserPreferenceService.documentMapper(
                    JsonMapper.builder().build()));

    @ParameterizedTest
    @EnumSource(UserPreferenceNamespace.class)
    void acceptsEveryNamespace(UserPreferenceNamespace namespace) {
        accepts(namespace.prefix() + ".key", true);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ui.theme", "lists.queries.hiddenColumns", "ui.a_1", "ui.language.hint", "nav.a"})
    void acceptsAWellFormedKey(String key) {
        accepts(key, "x");
    }

    @Test
    void acceptsASegmentOf32CharactersAndRefusesOneMore() {
        accepts("ui." + SEGMENT_32 + "." + SEGMENT_32, 1);
        refuses("ui." + SEGMENT_32 + "a", 1, Reason.KEY_INVALID);
        refuses("ui.x." + SEGMENT_32 + "a", 1, Reason.KEY_INVALID);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "ui", "ui.", ".theme", "ui..theme", "ui.a.b.c", "UI.theme", "uI.theme", "1ui.theme",
        "ui.Theme", "ui.1theme", "ui._theme", "ui.the-me", "ui.the me", "ui.theme\n", " ui.theme", "ui.thème"})
    void refusesAMalformedKey(String key) {
        refuses(key, "x", Reason.KEY_INVALID);
    }

    @Test
    void refusesTheLanguageKey() {
        refuses("ui.language", "de", Reason.KEY_INVALID);
    }

    @ParameterizedTest
    @ValueSource(strings = {"theme.ui", "uix.theme", "u.theme"})
    void refusesAnUnknownNamespace(String key) {
        refuses(key, "x", Reason.NAMESPACE_UNKNOWN);
    }

    static Stream<Object> storableValues() {
        return Stream.of("", "naïve \uD83D\uDE00 \n", 1, 1.5, Long.MAX_VALUE, true, List.of(), Map.of(),
                Arrays.asList(1, null), singleNull(), Map.of("a", List.of(Map.of("b", "c"))));
    }

    private static Map<String, Object> singleNull() {
        var map = new HashMap<String, Object>();
        map.put("a", null);
        return map;
    }

    @ParameterizedTest
    @MethodSource("storableValues")
    void acceptsAnyJsonValue(Object value) {
        accepts("ui.x", value);
    }

    static Stream<Object> unstorableValues() {
        return Stream.of("a\0b", "\uD83D", "\uDE00x", Double.POSITIVE_INFINITY, Double.NaN,
                List.of(1, "\0"), Map.of("a", Map.of("b", "\0")), Map.of("\0", 1),
                Map.of("a", List.of(Double.NEGATIVE_INFINITY)));
    }

    @ParameterizedTest
    @MethodSource("unstorableValues")
    void refusesAValueTheDatabaseCannotStore(Object value) {
        refuses("ui.x", value, Reason.VALUE_INVALID);
    }

    @Test
    void capsAValueAtSixteenKibibytesOfJson() {
        // The two quotes count.
        accepts("ui.x", "a".repeat(16 * 1024 - 2));
        refuses("ui.x", "a".repeat(16 * 1024 - 1), Reason.VALUE_TOO_LARGE);
    }

    @Test
    void measuresAValueInBytesNotCharacters() {
        accepts("ui.x", "é".repeat(8 * 1024 - 1));
        refuses("ui.x", "é".repeat(8 * 1024), Reason.VALUE_TOO_LARGE);
    }

    @Test
    void measuresANumberInTheDigitsTheDatabaseKeeps() {
        accepts("ui.x", Collections.nCopies(50, 1e308));
        refuses("ui.x", Collections.nCopies(2000, 1e308), Reason.VALUE_TOO_LARGE);
    }

    @Test
    void capsTheNumberOfKeys() {
        assertThatCode(() -> validator.validateDocument(keys(64))).doesNotThrowAnyException();
        refusesDocument(keys(65));
    }

    @Test
    void capsTheDocumentAtSixtyFourKibibytesOfJson() {
        // {"ui.x":"…"} is eleven bytes around the text.
        assertThatCode(() -> validator.validateDocument(Map.of("ui.x", "a".repeat(64 * 1024 - 11))))
                .doesNotThrowAnyException();
        refusesDocument(Map.of("ui.x", "a".repeat(64 * 1024 - 10)));
    }

    private static Map<String, Object> keys(int count) {
        return IntStream.range(0, count).boxed().collect(Collectors.toMap(i -> "ui.k" + i, i -> i));
    }

    private void accepts(String key, Object value) {
        assertThatCode(() -> validator.validateEntry(key, value)).doesNotThrowAnyException();
    }

    private void refuses(String key, Object value, Reason reason) {
        assertThatThrownBy(() -> validator.validateEntry(key, value))
                .isInstanceOfSatisfying(UserPreferenceInvalidException.class, ex -> {
                    assertThat(ex.reason()).isEqualTo(reason);
                    assertThat(ex.key()).isEqualTo(key);
                });
    }

    private void refusesDocument(Map<String, Object> document) {
        assertThatThrownBy(() -> validator.validateDocument(document))
                .isInstanceOfSatisfying(UserPreferenceInvalidException.class, ex -> {
                    assertThat(ex.reason()).isEqualTo(Reason.DOCUMENT_TOO_LARGE);
                    assertThat(ex.key()).isNull();
                });
    }
}
