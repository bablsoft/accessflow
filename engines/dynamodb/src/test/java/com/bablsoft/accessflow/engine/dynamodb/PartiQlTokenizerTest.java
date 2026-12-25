package com.bablsoft.accessflow.engine.dynamodb;

import com.bablsoft.accessflow.engine.dynamodb.PartiQlTokenizer.Kind;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PartiQlTokenizerTest {

    @Test
    void tokenizesWordsQuotedIdentsStringsNumbersAndSymbols() {
        var tokens = PartiQlTokenizer.tokenize("SELECT * FROM \"Music\" WHERE \"id\" = 'x' AND n = 5");
        assertThat(tokens.get(0).kind()).isEqualTo(Kind.WORD);
        assertThat(tokens.get(0).value()).isEqualTo("SELECT");
        assertThat(tokens).anyMatch(t -> t.kind() == Kind.QUOTED_IDENT && t.value().equals("Music"));
        assertThat(tokens).anyMatch(t -> t.kind() == Kind.STRING && t.text().equals("'x'"));
        assertThat(tokens).anyMatch(t -> t.kind() == Kind.NUMBER && t.text().equals("5"));
    }

    @Test
    void preservesIdentifierCaseForDynamoDb() {
        var tokens = PartiQlTokenizer.tokenize("SELECT * FROM \"MixedCase\"");
        assertThat(tokens).anyMatch(t -> t.kind() == Kind.QUOTED_IDENT && t.identifier().equals("MixedCase"));
        // Unquoted WORD keeps its source case via identifier()/text().
        var unquoted = PartiQlTokenizer.tokenize("SELECT * FROM Orders");
        assertThat(unquoted).anyMatch(t -> t.kind() == Kind.WORD && t.identifier().equals("Orders"));
    }

    @Test
    void tracksBracketAndBraceDepthForInsertValueLiterals() {
        var tokens = PartiQlTokenizer.tokenize("INSERT INTO \"t\" VALUE {'a': [1, 2], 'b': 3}");
        // The map/list literal contents sit at depth > 0.
        assertThat(tokens).anyMatch(t -> t.depth() > 0 && t.text().equals("1"));
        assertThat(tokens).anyMatch(t -> t.depth() == 0 && t.isWord("VALUE"));
    }

    @Test
    void skipsLineAndBlockComments() {
        var tokens = PartiQlTokenizer.tokenize("SELECT * -- comment\nFROM \"t\" /* block */ WHERE id = 1");
        assertThat(tokens).noneMatch(t -> t.text().contains("comment"));
        assertThat(tokens).anyMatch(t -> t.isWord("WHERE"));
    }

    @Test
    void doublesQuotesInsideLiteralsAreOneToken() {
        var tokens = PartiQlTokenizer.tokenize("SELECT * FROM \"a\"\"b\" WHERE x = 'O''Brien'");
        assertThat(tokens).anyMatch(t -> t.kind() == Kind.QUOTED_IDENT && t.value().equals("a\"b"));
        assertThat(tokens).anyMatch(t -> t.kind() == Kind.STRING && t.text().equals("'O''Brien'"));
    }

    @Test
    void rejectsUnterminatedStringAndUnbalancedBrackets() {
        assertThatThrownBy(() -> PartiQlTokenizer.tokenize("SELECT * FROM \"t\" WHERE x = 'open"))
                .isInstanceOf(PartiQlParseException.class)
                .hasMessage("error.dynamodb.unbalanced");
        assertThatThrownBy(() -> PartiQlTokenizer.tokenize("SELECT * FROM \"t\" WHERE x IN [1, 2"))
                .isInstanceOf(PartiQlParseException.class)
                .hasMessage("error.dynamodb.unbalanced");
    }

    /** The server ends a line comment at a lone CR; a CRLF is an ordinary line break. */
    @Test
    void rejectsACarriageReturnThatIsNotPartOfACrlf() {
        assertThat(PartiQlTokenizer.tokenize("SELECT *\r\nFROM \"t\" -- c\r\nORDER BY id"))
                .hasSize(7);
        for (var sql : new String[] {"SELECT *\rFROM \"t\"", "SELECT * FROM \"t\" -- c\rORDER BY id",
                "SELECT * FROM \"t\" WHERE s = 'a\rb'", "SELECT * FROM \"t\"\r"}) {
            assertThatThrownBy(() -> PartiQlTokenizer.tokenize(sql)).as(sql)
                    .isInstanceOf(PartiQlParseException.class)
                    .hasMessage(PartiQlTokenizer.AMBIGUOUS);
        }
    }

    /** No comment to DynamoDB — but harmless inside a literal, a quoted name or a comment. */
    @Test
    void rejectsADoubleSlashInLiveText() {
        assertThatThrownBy(() -> PartiQlTokenizer.tokenize("SELECT * FROM \"t\" // all\nWHERE x = 1"))
                .isInstanceOf(PartiQlParseException.class).hasMessage(PartiQlTokenizer.AMBIGUOUS);
        assertThat(PartiQlTokenizer.tokenize(
                "SELECT * FROM \"a//b\" WHERE u = 'http://x' -- see http://y\n/* // */"))
                .hasSize(8);
    }

    /** The server reads 5WHERE as two tokens. */
    @Test
    void rejectsDigitsThatRunIntoANameOrKeyword() {
        for (var literal : new String[] {"5", "1.5", "1e9", "1.5E-3"}) {
            var tokens = PartiQlTokenizer.tokenize("SELECT * FROM \"t\" WHERE x = " + literal);
            assertThat(tokens.get(tokens.size() - 1).text()).isEqualTo(literal);
        }
        for (var literal : new String[] {"5WHERE", "5ORDER", "1.5x", "1e", "5_x"}) {
            assertThatThrownBy(() -> PartiQlTokenizer.tokenize(
                    "UPDATE \"t\" SET n = " + literal + " id = 'a'")).as(literal)
                    .isInstanceOf(PartiQlParseException.class)
                    .hasMessage(PartiQlTokenizer.AMBIGUOUS);
        }
    }
}
