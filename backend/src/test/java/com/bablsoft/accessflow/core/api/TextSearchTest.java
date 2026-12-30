package com.bablsoft.accessflow.core.api;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class TextSearchTest {

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " ", "\t \n", "\0", " \0 "})
    void blankTextIsNoFilter(String q) {
        assertThat(TextSearch.normalize(q)).isNull();
        assertThat(TextSearch.likePattern(q)).isNull();
        assertThat(TextSearch.matches("anything", q)).isTrue();
        assertThat(TextSearch.matches(null, q)).isTrue();
    }

    @Test
    void normalizeTrimsAndKeepsTheCase() {
        assertThat(TextSearch.normalize("  Orders Prod ")).isEqualTo("Orders Prod");
    }

    @Test
    void normalizeTrimsFullWidthSpacesAndDropsNulCharacters() {
        assertThat(TextSearch.normalize(Character.toString(0x3000) + "or\0ders ")).isEqualTo("orders");
    }

    @ParameterizedTest
    @CsvSource(quoteCharacter = '"', value = {
            "Orders,%Orders%",
            "\"  Orders Prod \",%Orders Prod%",
            "100%,%100\\%%",
            "a_b,%a\\_b%",
            "a\\b,%a\\\\b%",
            "\\%_,%\\\\\\%\\_%"})
    void likePatternTrimsAndEscapesAndKeepsTheCase(String q, String expected) {
        assertThat(TextSearch.likePattern(q)).isEqualTo(expected);
    }

    @Test
    void matchesIsACaseInsensitiveLiteralSubstringMatch() {
        assertThat(TextSearch.matches("Orders-Prod", " PROD ")).isTrue();
        assertThat(TextSearch.matches("Orders-Prod", "stage")).isFalse();
        assertThat(TextSearch.matches("Orders-Prod", "%")).isFalse();
        assertThat(TextSearch.matches("Orders-Prod", "s_p")).isFalse();
        assertThat(TextSearch.matches("50%_a\\b", "%_A\\")).isTrue();
        assertThat(TextSearch.matches(null, "a")).isFalse();
    }
}
