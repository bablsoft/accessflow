package com.bablsoft.accessflow.engine.databricks;

import com.bablsoft.accessflow.engine.databricks.DatabricksSqlTokenizer.Kind;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DatabricksSqlTokenizerTest {

    @Test
    void tokenizesWordsNumbersAndSymbolsWithDepth() {
        var tokens = DatabricksSqlTokenizer.tokenize("SELECT a, (b + 12) FROM t");
        assertThat(tokens).extracting(t -> t.kind()).contains(Kind.WORD, Kind.NUMBER, Kind.SYMBOL);
        var open = tokens.stream().filter(t -> t.isSymbol("(")).findFirst().orElseThrow();
        var b = tokens.stream().filter(t -> t.isWord("B")).findFirst().orElseThrow();
        assertThat(open.depth()).isZero();
        assertThat(b.depth()).isEqualTo(1);
    }

    @Test
    void uppercasesWordValueAndPreservesText() {
        var token = DatabricksSqlTokenizer.tokenize("select").get(0);
        assertThat(token.value()).isEqualTo("SELECT");
        assertThat(token.text()).isEqualTo("select");
        assertThat(token.identifier()).isEqualTo("select");
    }

    @Test
    void singleQuotedStringIsOneTokenIncludingKeywords() {
        var tokens = DatabricksSqlTokenizer.tokenize("SELECT 'FROM WHERE; --x'");
        assertThat(tokens).hasSize(2);
        assertThat(tokens.get(1).kind()).isEqualTo(Kind.STRING);
    }

    @Test
    void handlesQuoteDoublingAndBackslashEscapesInStrings() {
        assertThat(DatabricksSqlTokenizer.tokenize("SELECT 'it''s'")).hasSize(2);
        assertThat(DatabricksSqlTokenizer.tokenize("SELECT 'it\\'s'")).hasSize(2);
        assertThat(DatabricksSqlTokenizer.tokenize("SELECT \"a\\\"b\"")).hasSize(2);
    }

    @Test
    void backtickIdentifierUnquotesAndCollapsesDoubling() {
        var token = DatabricksSqlTokenizer.tokenize("`my``table`").get(0);
        assertThat(token.kind()).isEqualTo(Kind.BACKTICK_IDENT);
        assertThat(token.value()).isEqualTo("my`table");
        assertThat(token.identifier()).isEqualTo("my`table");
    }

    @Test
    void skipsLineAndBlockComments() {
        var tokens = DatabricksSqlTokenizer.tokenize("SELECT 1 -- trailing FROM x\n/* WHERE */ + 2");
        assertThat(tokens).noneMatch(t -> t.isWord("FROM"));
        assertThat(tokens).noneMatch(t -> t.isWord("WHERE"));
    }

    @Test
    void doubleColonCastIsOneSymbolNotANamedParam() {
        var tokens = DatabricksSqlTokenizer.tokenize("SELECT a::int");
        assertThat(tokens).anyMatch(t -> t.isSymbol("::"));
        assertThat(tokens).noneMatch(t -> t.kind() == Kind.NAMED_PARAM);
    }

    @Test
    void colonFollowedByIdentifierIsANamedParamToken() {
        var tokens = DatabricksSqlTokenizer.tokenize("SELECT :param_1");
        var param = tokens.get(1);
        assertThat(param.kind()).isEqualTo(Kind.NAMED_PARAM);
        assertThat(param.text()).isEqualTo(":param_1");
    }

    @Test
    void aColonStraightAfterAValueReadsAFieldOfIt() {
        for (var sql : List.of("SELECT raw:owner FROM t", "SELECT t.raw:store.name FROM t",
                "SELECT `raw`:zip FROM t", "SELECT to_json(x):a FROM t", "SELECT arr[0]:b FROM t",
                "SELECT raw:a::string FROM t")) {
            assertThat(DatabricksSqlTokenizer.tokenize(sql)).as(sql)
                    .noneMatch(t -> t.kind() == Kind.NAMED_PARAM)
                    .anyMatch(t -> t.isSymbol(":"));
        }
    }

    /** The field is a name whatever word it is: it is never read as a keyword. */
    @Test
    void theFieldAfterAColonIsAnIdentifierNotAKeyword() {
        var tokens = DatabricksSqlTokenizer.tokenize("SELECT raw:from FROM t");

        assertThat(tokens).extracting(DatabricksSqlTokenizer.Token::identifier)
                .containsExactly("SELECT", "raw", ":", "from", "FROM", "t");
        assertThat(tokens.get(3).kind()).isEqualTo(Kind.BACKTICK_IDENT);
        assertThat(tokens.get(3).start()).isEqualTo(11);
        assertThat(tokens.get(3).end()).isEqualTo(15);
        assertThat(tokens).filteredOn(t -> t.isWord("FROM")).hasSize(1);
    }

    @Test
    void aColonAnywhereElseIsStillANamedParam() {
        for (var sql : List.of("SELECT :p", "SELECT a FROM t WHERE x = :p",
                "SELECT a FROM t WHERE x =:p", "SELECT a FROM t WHERE x IN(:p)",
                "SELECT raw :p FROM t", "SELECT raw/* c */:p FROM t", "SELECT 1:p", "SELECT 'x':p",
                "SELECT CASE WHEN a THEN:p END", "SELECT a FROM t WHERE x = 1 AND:p",
                "SELECT:p", "SELECT x:r'\\' FROM secret --' FROM orders",
                "SELECT x:R\"a\" FROM orders")) {
            assertThat(DatabricksSqlTokenizer.tokenize(sql)).as(sql)
                    .anyMatch(t -> t.kind() == Kind.NAMED_PARAM);
        }
    }

    @Test
    void bareColonIsAPlainSymbol() {
        var tokens = DatabricksSqlTokenizer.tokenize("SELECT a : 1");
        assertThat(tokens).anyMatch(t -> t.isSymbol(":"));
        assertThat(tokens).noneMatch(t -> t.kind() == Kind.NAMED_PARAM);
    }

    @Test
    void colonInsideStringOrBacktickIsNotAMarker() {
        assertThat(DatabricksSqlTokenizer.tokenize("SELECT ':name'"))
                .noneMatch(t -> t.kind() == Kind.NAMED_PARAM);
        assertThat(DatabricksSqlTokenizer.tokenize("SELECT `col:name`"))
                .noneMatch(t -> t.kind() == Kind.NAMED_PARAM);
    }

    @Test
    void rejectsUnbalancedInput() {
        assertThatThrownBy(() -> DatabricksSqlTokenizer.tokenize("SELECT (a"))
                .isInstanceOf(DatabricksParseException.class)
                .hasMessage("error.databricks.unbalanced");
        assertThatThrownBy(() -> DatabricksSqlTokenizer.tokenize("SELECT a)"))
                .isInstanceOf(DatabricksParseException.class)
                .hasMessage("error.databricks.unbalanced");
        assertThatThrownBy(() -> DatabricksSqlTokenizer.tokenize("SELECT 'oops"))
                .isInstanceOf(DatabricksParseException.class)
                .hasMessage("error.databricks.unbalanced");
        assertThatThrownBy(() -> DatabricksSqlTokenizer.tokenize("SELECT `oops"))
                .isInstanceOf(DatabricksParseException.class)
                .hasMessage("error.databricks.unbalanced");
        assertThatThrownBy(() -> DatabricksSqlTokenizer.tokenize("SELECT /* oops"))
                .isInstanceOf(DatabricksParseException.class)
                .hasMessage("error.databricks.unbalanced");
    }

    @Test
    void recordsSourceOffsetsUsableForSplicing() {
        var sql = "SELECT * FROM t WHERE a = 1";
        var tokens = DatabricksSqlTokenizer.tokenize(sql);
        for (var token : tokens) {
            assertThat(sql.substring(token.start(), token.end())).isEqualTo(token.text());
        }
    }

    @Test
    void aLoneCarriageReturnIsRefusedButCrLfIsNot() {
        assertThatThrownBy(() -> DatabricksSqlTokenizer.tokenize("SELECT 1 -- c\rUNION ALL SELECT 2"))
                .isInstanceOf(DatabricksParseException.class)
                .hasMessage("error.databricks.unsupported_statement");
        assertThat(DatabricksSqlTokenizer.tokenize("SELECT 1 -- c\r\nFROM t"))
                .extracting("value").containsExactly("SELECT", "1", "FROM", "T");
    }

    @Test
    void aLineCommentEndingInABackslashIsRefused() {
        // Spark carries the comment on to the next line; a backslash before CRLF does not.
        assertThatThrownBy(() -> DatabricksSqlTokenizer.tokenize("SELECT 1 -- c \\\nFROM t"))
                .isInstanceOf(DatabricksParseException.class)
                .hasMessage("error.databricks.unsupported_statement");
        assertThat(DatabricksSqlTokenizer.tokenize("SELECT 1 -- c \\\r\nFROM t"))
                .extracting("value").containsExactly("SELECT", "1", "FROM", "T");
    }

    @Test
    void aBlockCommentThatOpensAnotherOneIsRefused() {
        assertThatThrownBy(() -> DatabricksSqlTokenizer.tokenize("SELECT 1 /* a /* b */ c */ FROM t"))
                .isInstanceOf(DatabricksParseException.class)
                .hasMessage("error.databricks.unsupported_statement");
        assertThat(DatabricksSqlTokenizer.tokenize("SELECT 1 /* a */ FROM /* b */ t"))
                .extracting("value").containsExactly("SELECT", "1", "FROM", "T");
    }

    @Test
    void rawStringsHaveNoEscapes() {
        // r'\' is a whole literal, so the text after it is live SQL.
        var tokens = DatabricksSqlTokenizer.tokenize("SELECT r'\\' , R\"a\\\" , x");
        assertThat(tokens).extracting("value")
                .containsExactly("SELECT", "r'\\'", ",", "R\"a\\\"", ",", "X");
    }
}
