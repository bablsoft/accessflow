package com.bablsoft.accessflow.engine.cassandra;

import com.bablsoft.accessflow.engine.cassandra.CqlTokenizer.Kind;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CqlTokenizerTest {

    @Test
    void tokenizesKeywordsUppercaseAndTracksDepth() {
        var tokens = CqlTokenizer.tokenize("SELECT * FROM users WHERE id IN (1, 2)");
        assertThat(tokens.get(0).kind()).isEqualTo(Kind.WORD);
        assertThat(tokens.get(0).value()).isEqualTo("SELECT");
        var open = tokens.stream().filter(t -> t.isSymbol("(")).findFirst().orElseThrow();
        var innerNumber = tokens.stream()
                .filter(t -> t.kind() == Kind.NUMBER && t.value().equals("1")).findFirst().orElseThrow();
        assertThat(open.depth()).isZero();
        assertThat(innerNumber.depth()).isEqualTo(1);
    }

    @Test
    void singleQuotedStringIsOneTokenAndShieldsKeywords() {
        var tokens = CqlTokenizer.tokenize("SELECT * FROM t WHERE s = 'FROM where'");
        var string = tokens.stream().filter(t -> t.kind() == Kind.STRING).findFirst().orElseThrow();
        assertThat(string.text()).isEqualTo("'FROM where'");
        assertThat(tokens.stream().filter(t -> t.isWord("WHERE")).count()).isEqualTo(1);
    }

    @Test
    void doubleQuotedIdentifierPreservesCase() {
        var tokens = CqlTokenizer.tokenize("SELECT \"MixedCase\" FROM t");
        var ident = tokens.stream().filter(t -> t.kind() == Kind.QUOTED_IDENT).findFirst().orElseThrow();
        assertThat(ident.value()).isEqualTo("MixedCase");
        assertThat(ident.identifier()).isEqualTo("MixedCase");
    }

    @Test
    void unquotedWordIdentifierFoldsToLowercase() {
        var tokens = CqlTokenizer.tokenize("SELECT Name FROM t");
        var name = tokens.get(1);
        assertThat(name.identifier()).isEqualTo("name");
    }

    @Test
    void skipsLineAndBlockComments() {
        var tokens = CqlTokenizer.tokenize("SELECT id -- a\n/* b */ FROM t // c\n");
        assertThat(tokens).noneMatch(t -> t.text().contains("a") || t.text().contains("b"));
        assertThat(tokens).anyMatch(t -> t.isWord("FROM"));
    }

    @Test
    void rejectsUnbalancedParensAndQuotes() {
        assertThatThrownBy(() -> CqlTokenizer.tokenize("SELECT * FROM t WHERE x IN (1, 2"))
                .isInstanceOf(CqlParseException.class)
                .hasMessage("error.cassandra.unbalanced");
        assertThatThrownBy(() -> CqlTokenizer.tokenize("SELECT 'oops FROM t"))
                .isInstanceOf(CqlParseException.class)
                .hasMessage("error.cassandra.unbalanced");
    }

    @Test
    void dollarQuotedStringIsOneTokenAndShieldsKeywordsQuotesAndCommentMarkers() {
        var tokens = CqlTokenizer.tokenize("SELECT * FROM t WHERE s = $$it's -- LIMIT ($$ LIMIT 1");
        assertThat(tokens).filteredOn(t -> t.kind() == Kind.STRING)
                .extracting(CqlTokenizer.Token::text).containsExactly("$$it's -- LIMIT ($$");
        assertThat(tokens).filteredOn(t -> t.isWord("LIMIT")).hasSize(1);
        assertThatThrownBy(() -> CqlTokenizer.tokenize("SELECT * FROM t WHERE s = $$open"))
                .isInstanceOf(CqlParseException.class)
                .hasMessage("error.cassandra.unbalanced");
    }

    /** The server ends a line comment at a lone CR; a CRLF is an ordinary line break. */
    @Test
    void rejectsACarriageReturnThatIsNotPartOfACrlf() {
        assertThat(CqlTokenizer.tokenize("SELECT *\r\nFROM t -- c\r\nLIMIT 1")).hasSize(6);
        for (var cql : new String[] {"SELECT *\rFROM t", "SELECT * FROM t -- c\rLIMIT 1",
                "SELECT * FROM t WHERE s = 'a\rb'", "SELECT * FROM t\r"}) {
            assertThatThrownBy(() -> CqlTokenizer.tokenize(cql)).as(cql)
                    .isInstanceOf(CqlParseException.class).hasMessage(CqlTokenizer.AMBIGUOUS);
        }
    }

    /** The server's grammar wants a line comment's line break. */
    @Test
    void rejectsALineCommentThatReachesTheEndOfTheInput() {
        assertThatThrownBy(() -> CqlTokenizer.tokenize("SELECT * FROM t -- c"))
                .isInstanceOf(CqlParseException.class).hasMessage(CqlTokenizer.AMBIGUOUS);
        assertThatThrownBy(() -> CqlTokenizer.tokenize("SELECT * FROM t // c"))
                .isInstanceOf(CqlParseException.class).hasMessage(CqlTokenizer.AMBIGUOUS);
    }

    @Test
    void numberHexDurationAndUuidLiteralsAreSingleTokens() {
        for (var literal : new String[] {"5", "1.5", "1e9", "1.5E-3", "0xCAFE", "5s", "1h30m",
                "200ms", "123e4567-e89b-12d3-a456-426614174000",
                "a23e4567-e89b-12d3-a456-42661417400f"}) {
            var tokens = CqlTokenizer.tokenize("SELECT * FROM t WHERE x = " + literal + " LIMIT 1");
            assertThat(tokens.get(7)).as(literal)
                    .satisfies(t -> assertThat(t.kind()).isEqualTo(Kind.NUMBER))
                    .satisfies(t -> assertThat(t.text()).isEqualTo(literal));
            assertThat(tokens).as(literal).hasSize(10);
        }
    }

    /** The server reads 5LIMIT as two tokens and 5WHERE as a duration and a name. */
    @Test
    void rejectsDigitsThatRunIntoANameOrKeyword() {
        for (var literal : new String[] {"5LIMIT", "5WHERE", "1.5x", "1e", "5_x", "0xZZ",
                "123e4567-e89b-12d3-a456-426614174000x"}) {
            assertThatThrownBy(() -> CqlTokenizer.tokenize("SELECT * FROM t WHERE x = " + literal))
                    .as(literal)
                    .isInstanceOf(CqlParseException.class).hasMessage(CqlTokenizer.AMBIGUOUS);
        }
    }
}
