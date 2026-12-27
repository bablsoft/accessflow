package com.bablsoft.accessflow.engine.bigquery;

import com.bablsoft.accessflow.core.api.ColumnMasker;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class BigQueryJsonPathMaskerTest {

    private static String full(String text, String... path) {
        return BigQueryJsonPathMasker.mask(text, List.of(path), MaskingStrategy.FULL, Map.of());
    }

    @Test
    void masksTheAddressedValueAndKeepsTheRest() {
        assertThat(full("{\"ssn\":\"111-11-1111\",\"city\":\"Paris\"}", "ssn"))
                .isEqualTo("{\"ssn\":\"***\",\"city\":\"Paris\"}");
    }

    @Test
    void followsThePathThroughNestedObjects() {
        assertThat(full("{\"n\":{\"ssn\":\"9\",\"k\":1},\"ssn\":\"1\"}", "n", "ssn"))
                .isEqualTo("{\"n\":{\"ssn\":\"***\",\"k\":1},\"ssn\":\"1\"}");
    }

    @Test
    void anArrayStandsForEachOfItsElements() {
        assertThat(full("[{\"ssn\":\"1\"},{\"ssn\":\"2\",\"x\":[{\"ssn\":\"3\"}]}]", "ssn"))
                .isEqualTo("[{\"ssn\":\"***\"},{\"ssn\":\"***\",\"x\":[{\"ssn\":\"3\"}]}]");
        assertThat(full("{\"people\":[{\"ssn\":\"1\"},{\"ssn\":\"2\"}]}", "people", "ssn"))
                .isEqualTo("{\"people\":[{\"ssn\":\"***\"},{\"ssn\":\"***\"}]}");
    }

    @Test
    void keyNamesAreComparedWithoutCase() {
        assertThat(full("{\"SSN\":\"1\",\"Ssn\":\"2\"}", "ssn"))
                .isEqualTo("{\"SSN\":\"***\",\"Ssn\":\"***\"}");
    }

    @Test
    void aKeyThatHoldsADotIsMatchedAgainstTheJoinedPath() {
        assertThat(full("{\"a.b\":\"1\",\"a\":{\"b\":\"2\"},\"a.c\":\"3\"}", "a", "b"))
                .isEqualTo("{\"a.b\":\"***\",\"a\":{\"b\":\"***\"},\"a.c\":\"3\"}");
        assertThat(full("{\"a.b\":{\"c\":\"1\"}}", "a", "b", "c"))
                .isEqualTo("{\"a.b\":{\"c\":\"***\"}}");
    }

    @Test
    void aWholeSubtreeIsReplacedByAFullMask() {
        assertThat(full("{\"n\":{\"ssn\":\"9\"},\"id\":1}", "n"))
                .isEqualTo("{\"n\":\"***\",\"id\":1}");
    }

    @Test
    void anotherStrategyMasksEveryValueBelowThePath() {
        var masked = BigQueryJsonPathMasker.mask(
                "{\"n\":{\"ssn\":\"123-45-6789\",\"pins\":[1234,null,true]},\"id\":1}",
                List.of("n"), MaskingStrategy.PARTIAL, Map.of("visible_suffix", "2"));
        assertThat(masked).isEqualTo(
                "{\"n\":{\"ssn\":\"*********89\",\"pins\":[\"**34\",null,\"**ue\"]},\"id\":1}");
    }

    @Test
    void textIsReturnedAsItCameWhenThePathNamesNoneOfItsKeys() {
        // Spacing and number spelling prove the document was not written back.
        var text = "{ \"city\" : \"Paris\", \"n\" : 1.50, \"ssn\" : null }";
        assertThat(full(text, "phone")).isSameAs(text);
        assertThat(full(text, "phone", "ssn")).isSameAs(text);
        assertThat(full("[ 1, [ 2 ] ]", "ssn")).isEqualTo("[ 1, [ 2 ] ]");
    }

    @Test
    void aNamedKeyWithNothingToMaskStillHasTheDocumentWrittenBack() {
        assertThat(full("{ \"city\" : \"Paris\", \"ssn\" : null }", "ssn"))
                .isEqualTo("{\"city\":\"Paris\",\"ssn\":null}");
        assertThat(full("{ \"city\" : \"Paris\" }", "city", "zip"))
                .isEqualTo("{\"city\":\"Paris\"}");
    }

    /** The parser keeps the last of a repeated name, so the first must not survive in the text. */
    @Test
    void aRepeatedNameDoesNotLeaveItsFirstValueBehind() {
        assertThat(full("{\"ssn\":\"123-45-6789\",\"ssn\":null}", "ssn"))
                .isEqualTo("{\"ssn\":null}");
        assertThat(full("{\"ssn\":\"123-45-6789\",\"ssn\":\"1\"}", "ssn"))
                .isEqualTo("{\"ssn\":\"***\"}");
        assertThat(full("{\"profile\":{\"ssn\":\"123-45-6789\"},\"profile\":1}", "profile", "ssn"))
                .isEqualTo("{\"profile\":1}");
        assertThat(full("{\"a\":{\"ssn\":\"123-45-6789\",\"ssn\":7}}", "a", "ssn"))
                .isEqualTo("{\"a\":{\"ssn\":\"***\"}}");
    }

    @Test
    void aByteOrderMarkDoesNotHideADocument() {
        assertThat(full((char) 0xFEFF + "{\"ssn\":\"1\"}", "ssn")).isEqualTo("{\"ssn\":\"***\"}");
    }

    @Test
    void whatIsWrittenBackKeepsNumbersNullsAndMarkupCharacters() {
        assertThat(full("{\"ssn\":\"1\",\"n\":1.50,\"big\":12345678901234567890,\"z\":null,"
                + "\"h\":\"<a&b>\"}", "ssn"))
                .isEqualTo("{\"ssn\":\"***\",\"n\":1.50,\"big\":12345678901234567890,\"z\":null,"
                        + "\"h\":\"<a&b>\"}");
    }

    @Test
    void aStringThatHoldsADocumentIsFollowedInto() {
        // A whole value returned as a JSON string, the way the emulator returns a nested field.
        assertThat(full("\"{\\\"ssn\\\":\\\"1\\\",\\\"id\\\":2}\"", "ssn"))
                .isEqualTo("\"{\\\"ssn\\\":\\\"***\\\",\\\"id\\\":2}\"");
        // A document carried as a string inside another one.
        assertThat(full("{\"body\":\"{\\\"ssn\\\":\\\"1\\\"}\",\"id\":2}", "body", "ssn"))
                .isEqualTo("{\"body\":\"{\\\"ssn\\\":\\\"***\\\"}\",\"id\":2}");
        // One that cannot be read is fully masked where it sits.
        assertThat(full("{\"body\":\"{ssn:1}\",\"id\":2}", "body", "ssn"))
                .isEqualTo("{\"body\":\"***\",\"id\":2}");
        assertThat(full("\"{cut short\"", "ssn")).isEqualTo("\"***\"");
        // A string that holds plain text has nothing below it.
        var text = "{\"body\":\"ssn 1\",\"id\":2}";
        assertThat(full(text, "body", "ssn")).isEqualTo(text);
    }

    @ParameterizedTest
    @ValueSource(strings = {"plain text", "", "   ", "123", "\"quoted\"", "ssn: 1", "true",
            "\"she said\" and left", "\"plain\""})
    void textThatIsNotAnObjectOrArrayIsLeftAlone(String text) {
        assertThat(full(text, "ssn")).isSameAs(text);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"ssn\":\"111-11-1111\"",          // cut short
            "{ssn:\"111-11-1111\"}",              // unquoted name
            "{'ssn':'111-11-1111'}",              // single quotes
            "{\"ssn\":\"111-11-1111\"} trailing",
            "{\"ssn\":\"111-11-1111\"}{\"ssn\":\"2\"}",
            "[draft] ssn 111-11-1111",
    })
    void textThatStartsADocumentButCannotBeReadIsFullyMasked(String text) {
        assertThat(full(text, "ssn")).isEqualTo(ColumnMasker.FULL_MASK);
    }

    @Test
    void aDocumentNestedDeeperThanTheParserFollowsIsFullyMasked() {
        var text = "{\"a\":".repeat(300) + "{\"ssn\":\"111-11-1111\"}" + "}".repeat(300);
        assertThat(full(text, "ssn")).isEqualTo(ColumnMasker.FULL_MASK);
    }

    @Test
    void leadingWhitespaceDoesNotHideADocument() {
        assertThat(full(" \n\t{\"ssn\":\"1\"}", "ssn")).isEqualTo("{\"ssn\":\"***\"}");
    }
}
