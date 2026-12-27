package com.bablsoft.accessflow.audit.internal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

class AuditTextTest {

    private static final String BACKSLASH = "\\";
    /** The six characters a JSON text writes for U+0000. */
    private static final String NUL_ESCAPE = BACKSLASH + "u0000";
    private static final String HIGH = "\uD83D";
    private static final String LOW = "\uDE00";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void storableReplacesEveryNul() {
        assertThat(AuditText.storable("\0curl\0\0/8\0")).isEqualTo("\uFFFDcurl\uFFFD\uFFFD/8\uFFFD");
    }

    @Test
    void storableReplacesASurrogateWithoutItsPartner() {
        assertThat(AuditText.storable(HIGH)).isEqualTo("?");
        assertThat(AuditText.storable(LOW)).isEqualTo("?");
        assertThat(AuditText.storable(HIGH + "a" + LOW)).isEqualTo("?a?");
        assertThat(AuditText.storable(LOW + HIGH)).isEqualTo("??");
        assertThat(AuditText.storable("a" + HIGH + HIGH + LOW + LOW + "b"))
                .isEqualTo("a?" + HIGH + LOW + "?b");
        assertThat(AuditText.storable(HIGH + "\0" + LOW)).isEqualTo("?\uFFFD?");
    }

    // The driver sends a string as its UTF-8 bytes, which is where an unpaired surrogate becomes
    // '?'. With no U+0000 in it, the text an audit row holds is the text those bytes spell: the
    // text any other column would hold.
    @Test
    void storableLeavesWhatTheUtf8BytesOfTheTextSpell() {
        var random = new Random(20261228);
        for (int i = 0; i < 20_000; i++) {
            var text = randomText(random).replace("\0", "");

            assertThat(AuditText.storable(text))
                    .isEqualTo(new String(text.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8));
        }
    }

    @Test
    void storableKeepsNullAndTextThatHoldsNeither() {
        var text = "Mozilla/5.0 \u0001\t\u007f\u0085\u00e9\u2028\uFFFD\uFFFF " + HIGH + LOW + " " + NUL_ESCAPE;

        assertThat(AuditText.storable(null)).isNull();
        assertThat(AuditText.storable("")).isEmpty();
        assertThat(AuditText.storable(text)).isSameAs(text);
    }

    @Test
    void storableJsonReturnsTheSameTextWhenThereIsNothingToReplace() {
        var json = "{\"a\":\"b " + HIGH + LOW + "\",\"n\":1,\"t\":\"\\t\\n\\u0001\\\"\"}";

        assertThat(AuditText.storableJson(json)).isSameAs(json);
    }

    // The escape's characters are in this one, so the text is scanned, and nothing is replaced.
    @Test
    void storableJsonReturnsTheSameTextWhenAValueOnlySpellsTheEscapeOut() {
        var json = "{\"v\":\"" + BACKSLASH + NUL_ESCAPE + "\"}";

        assertThat(AuditText.storableJson(json)).isSameAs(json);
    }

    @Test
    void storableJsonReplacesANulInAValueAndInAMemberName() {
        var json = "{\"ke" + NUL_ESCAPE + "y\":\"a" + NUL_ESCAPE + NUL_ESCAPE + "b\"}";

        assertThat(AuditText.storableJson(json)).isEqualTo("{\"ke\uFFFDy\":\"a\uFFFD\uFFFDb\"}");
    }

    @Test
    void storableJsonReplacesAnUnpairedSurrogateInAValueAndInAMemberName() {
        var stored = AuditText.storableJson(objectMapper.writeValueAsString(
                Map.of("ke" + HIGH + "y", List.of(LOW + "a", "b" + HIGH + LOW))));

        assertThat(stored).isEqualTo("{\"ke?y\":[\"?a\",\"b" + HIGH + LOW + "\"]}");
    }

    // One backslash in a value is written as two, so a value that only spells the escape out is
    // told from a NUL by counting the backslashes in front of it.
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4, 5})
    void storableJsonTellsAnEscapeFromTheSameCharactersAsPlainText(int backslashes) {
        var value = BACKSLASH.repeat(backslashes) + "u0000";

        var stored = AuditText.storableJson(objectMapper.writeValueAsString(Map.of("v", value + "\0")));

        assertThat(objectMapper.readValue(stored, Map.class)).isEqualTo(Map.of("v", value + "\uFFFD"));
    }

    // record() only ever passes what Jackson wrote, but text that is no JSON must still come back
    // without an exception: a backslash with nothing after it, an escape cut short. In the cases
    // '@' stands for a backslash, '!' for a double quote and '~' for U+FFFD.
    @ParameterizedTest
    @CsvSource({
            "@u0000@,        ~@",
            "@u0000@u00,     ~@u00",
            "@u0000@u000,    ~@u000",
            "@@@u0000@,      @@~@",
            "{!a!:!@u0000,   {!a!:!~"})
    void storableJsonReadsTextThatIsNotJsonWithoutFailing(String text, String expected) {
        assertThat(AuditText.storableJson(text.replace("@", BACKSLASH).replace('!', '"')))
                .isEqualTo(expected.replace("@", BACKSLASH).replace('!', '"').replace('~', '\uFFFD'));
    }

    @Test
    void storableJsonKeepsEveryOtherEscape() {
        var value = "\"quoted\" back\\slash / \b\f\n\r\t \u0001\u001f";

        var stored = AuditText.storableJson(objectMapper.writeValueAsString(List.of(value, "\0")));

        assertThat(objectMapper.readValue(stored, List.class)).isEqualTo(List.of(value, "\uFFFD"));
    }

    @Test
    void storableJsonReachesTextInsideWhateverWasSerialized() {
        record Filter(String include, List<String> exclude) {
        }

        var stored = AuditText.storableJson(objectMapper.writeValueAsString(
                Map.of("filter", new Filter("a\0", List.of("b" + LOW + "c")))));

        assertThat(objectMapper.readValue(stored, Map.class))
                .isEqualTo(Map.of("filter", Map.of("include", "a\uFFFD", "exclude", List.of("b?c"))));
    }

    // What comes out is the same document with each U+0000 and each unpaired surrogate replaced
    // and nothing else touched, for text built from the characters the scan has to tell apart.
    @Test
    void storableJsonOfAnyDocumentIsThatDocumentWithEachOfThemReplaced() {
        var random = new Random(20261227);
        for (int i = 0; i < 5_000; i++) {
            var document = randomDocument(random, 3);

            var stored = AuditText.storableJson(objectMapper.writeValueAsString(document));

            assertThat(objectMapper.readValue(stored, Object.class)).isEqualTo(replaced(document));
        }
    }

    private static Object randomDocument(Random random, int depth) {
        int kind = random.nextInt(depth == 0 ? 2 : 4);
        if (kind == 0) {
            return randomText(random);
        }
        if (kind == 1) {
            return random.nextInt(1_000);
        }
        int size = random.nextInt(4);
        if (kind == 2) {
            var list = new ArrayList<>();
            for (int i = 0; i < size; i++) {
                list.add(randomDocument(random, depth - 1));
            }
            return list;
        }
        var map = new LinkedHashMap<String, Object>();
        for (int i = 0; i < size; i++) {
            // A distinct prefix: two names must not become one once they have been replaced in.
            map.put(i + randomText(random), randomDocument(random, depth - 1));
        }
        return map;
    }

    private static String randomText(Random random) {
        var alphabet = new String[] {"\0", BACKSLASH, "u0000", "u", "0", "\"", "\uFFFD", "?", "a", "\n", "/",
                HIGH, LOW, HIGH + LOW};
        var text = new StringBuilder();
        int length = random.nextInt(9);
        for (int i = 0; i < length; i++) {
            text.append(alphabet[random.nextInt(alphabet.length)]);
        }
        return text.toString();
    }

    /** The rule written a second way: by code point, where an unpaired surrogate is one of its own. */
    private static Object replaced(Object document) {
        return switch (document) {
            case String text -> text.codePoints()
                    .map(c -> c == 0 ? 0xFFFD : c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE ? '?' : c)
                    .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
                    .toString();
            case List<?> list -> list.stream().map(AuditTextTest::replaced).toList();
            case Map<?, ?> map -> {
                var copy = new LinkedHashMap<Object, Object>();
                map.forEach((name, value) -> copy.put(replaced(name), replaced(value)));
                yield copy;
            }
            default -> document;
        };
    }
}
