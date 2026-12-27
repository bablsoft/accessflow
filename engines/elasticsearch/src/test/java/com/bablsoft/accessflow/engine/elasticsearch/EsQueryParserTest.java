package com.bablsoft.accessflow.engine.elasticsearch;

import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.QueryType;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EsQueryParserTest {

    private final EsQueryParser parser = new EsQueryParser(TestMessages.keyEcho());

    @Test
    void classifiesSearchAsSelectWithReferencedIndexAndHints() {
        var result = parser.parse("{\"search\":\"logs-2026\",\"query\":{\"term\":{\"a\":1}},\"size\":50}");
        assertThat(result.type()).isEqualTo(QueryType.SELECT);
        assertThat(result.transactional()).isFalse();
        assertThat(result.referencedTables()).containsExactly("logs-2026");
        assertThat(result.hasWhereClause()).isTrue();
        assertThat(result.hasLimitClause()).isTrue();
    }

    @Test
    void searchWithoutQueryHasNoWhereClause() {
        var result = parser.parse("{\"search\":\"logs\"}");
        assertThat(result.hasWhereClause()).isFalse();
        assertThat(result.hasLimitClause()).isFalse();
    }

    @Test
    void classifiesCountAsSelect() {
        assertThat(parser.parse("{\"count\":\"logs\"}").type()).isEqualTo(QueryType.SELECT);
    }

    @Test
    void lowersGetToSearchOverIdsWithSelectType() {
        var command = parser.parseCommand("{\"get\":\"logs\",\"id\":\"abc\"}");
        assertThat(command.operation()).isEqualTo(EsOperation.SEARCH);
        assertThat(EsJson.write(command.query())).isEqualTo("{\"ids\":{\"values\":[\"abc\"]}}");
        assertThat(parser.parse("{\"get\":\"logs\",\"id\":\"abc\"}").type()).isEqualTo(QueryType.SELECT);
    }

    @Test
    void lowersMgetToSearchOverIds() {
        var command = parser.parseCommand("{\"mget\":\"logs\",\"ids\":[\"a\",\"b\"]}");
        assertThat(command.operation()).isEqualTo(EsOperation.SEARCH);
        assertThat(command.size()).isEqualTo(2);
        assertThat(EsJson.write(command.query())).isEqualTo("{\"ids\":{\"values\":[\"a\",\"b\"]}}");
    }

    @Test
    void classifiesIndexAndBulkAsInsert() {
        var index = parser.parseCommand("{\"index\":\"logs\",\"id\":\"1\",\"document\":{\"a\":1}}");
        assertThat(index.operation()).isEqualTo(EsOperation.INDEX);
        assertThat(index.docId()).isEqualTo("1");
        assertThat(parser.parse("{\"index\":\"logs\",\"document\":{\"a\":1}}").type())
                .isEqualTo(QueryType.INSERT);

        var bulk = parser.parseCommand(
                "{\"bulk\":\"logs\",\"operations\":[{\"id\":\"1\",\"document\":{\"a\":1}},{\"document\":{\"b\":2}}]}");
        assertThat(bulk.operation()).isEqualTo(EsOperation.BULK);
        assertThat(bulk.bulkItems()).hasSize(2);
        assertThat(parser.parse("{\"bulk\":\"logs\",\"operations\":[{\"document\":{\"a\":1}}]}").type())
                .isEqualTo(QueryType.INSERT);
    }

    @Test
    void anIndexWriteWithAnIdIsAlsoAnUpdateOfThatOneDocument() {
        var byId = parser.parse("{\"index\":\"logs\",\"id\":\"1\",\"document\":{\"a\":1}}");

        assertThat(byId.type()).isEqualTo(QueryType.INSERT);
        assertThat(byId.statementTypes())
                .containsExactlyInAnyOrder(QueryType.INSERT, QueryType.UPDATE);
        assertThat(byId.hasWhereClause()).isFalse();
        assertThat(byId.filteredWriteTypes()).containsExactly(QueryType.UPDATE);
    }

    @Test
    void anIndexWriteWithoutAnIdOnlyAddsADocument() {
        var added = parser.parse("{\"index\":\"logs\",\"document\":{\"a\":1}}");

        assertThat(added.statementTypes()).containsExactly(QueryType.INSERT);
        assertThat(added.filteredWriteTypes()).isEmpty();
    }

    @Test
    void aBulkWriteIsAnUpdateAsSoonAsOneItemNamesAnId() {
        var mixed = parser.parse(
                "{\"bulk\":\"logs\",\"operations\":[{\"document\":{\"a\":1}},{\"id\":\"7\",\"document\":{\"b\":2}}]}");
        var added = parser.parse("{\"bulk\":\"logs\",\"operations\":[{\"document\":{\"a\":1}}]}");

        assertThat(mixed.statementTypes())
                .containsExactlyInAnyOrder(QueryType.INSERT, QueryType.UPDATE);
        assertThat(mixed.filteredWriteTypes()).containsExactly(QueryType.UPDATE);
        assertThat(added.statementTypes()).containsExactly(QueryType.INSERT);
        assertThat(added.filteredWriteTypes()).isEmpty();
    }

    @Test
    void aReadOrAByQueryWriteReportsOnlyItsOwnKind() {
        var search = parser.parse("{\"search\":\"logs\",\"query\":{\"term\":{\"a\":1}}}");
        var update = parser.parse("{\"update_by_query\":\"logs\",\"query\":{\"match_all\":{}}}");

        assertThat(search.statementTypes()).containsExactly(QueryType.SELECT);
        assertThat(update.statementTypes()).containsExactly(QueryType.UPDATE);
        assertThat(update.filteredWriteTypes()).isEmpty();
        assertThat(update.hasWhereClause()).isFalse();
    }

    @Test
    void classifiesByQueryAndDdl() {
        assertThat(parser.parse("{\"update_by_query\":\"logs\",\"query\":{\"match_all\":{}}}").type())
                .isEqualTo(QueryType.UPDATE);
        assertThat(parser.parse("{\"delete_by_query\":\"logs\",\"query\":{\"match_all\":{}}}").type())
                .isEqualTo(QueryType.DELETE);
        assertThat(parser.parse("{\"create_index\":\"logs\",\"mappings\":{}}").type())
                .isEqualTo(QueryType.DDL);
        assertThat(parser.parse("{\"put_mapping\":\"logs\",\"properties\":{}}").type())
                .isEqualTo(QueryType.DDL);
        assertThat(parser.parse("{\"delete_index\":\"logs\"}").type()).isEqualTo(QueryType.DDL);
    }

    @Test
    void rejectsBlankAndMalformedAndUnknownAndScripted() {
        assertThatThrownBy(() -> parser.parse("  ")).isInstanceOf(InvalidSqlException.class);
        assertThatThrownBy(() -> parser.parse("{not json")).isInstanceOf(InvalidSqlException.class);
        assertThatThrownBy(() -> parser.parse("[]")).isInstanceOf(InvalidSqlException.class);
        assertThatThrownBy(() -> parser.parse("{\"frobnicate\":\"logs\"}"))
                .isInstanceOf(InvalidSqlException.class);
        assertThatThrownBy(() -> parser.parse(
                "{\"search\":\"logs\",\"query\":{\"script\":{\"source\":\"1\"}}}"))
                .isInstanceOf(InvalidSqlException.class);
    }

    @Test
    void rejectsSystemIndexAndInvalidIndexCharacters() {
        assertThatThrownBy(() -> parser.parse("{\"search\":\"_cluster\"}"))
                .isInstanceOf(InvalidSqlException.class);
        assertThatThrownBy(() -> parser.parse("{\"search\":\".kibana\"}"))
                .isInstanceOf(InvalidSqlException.class);
        assertThatThrownBy(() -> parser.parse("{\"search\":\"a,b\"}"))
                .isInstanceOf(InvalidSqlException.class);
        assertThatThrownBy(() -> parser.parse("{\"search\":\"a b\"}"))
                .isInstanceOf(InvalidSqlException.class);
        // The server percent-decodes the path: this would reach "orders" under another spelling.
        assertThatThrownBy(() -> parser.parse("{\"search\":\"ord%65rs\"}"))
                .isInstanceOf(InvalidSqlException.class);
    }

    @Test
    void rejectsBulkOperationWithoutADocument() {
        assertThatThrownBy(() -> parser.parse(
                "{\"bulk\":\"logs\",\"operations\":[{\"delete\":{\"_id\":\"1\"}}]}"))
                .isInstanceOf(InvalidSqlException.class);
    }

    @Test
    void rejectsIndexWithoutADocument() {
        assertThatThrownBy(() -> parser.parse("{\"index\":\"logs\"}"))
                .isInstanceOf(InvalidSqlException.class);
    }

    @Test
    void acceptsOnlyThePositiveIndexNameGrammar() {
        for (var name : List.of("logs", "logs-2026.12.25", "a_b+c", "7days")) {
            assertThat(parser.parse("{\"search\":\"" + name + "\"}").referencedTables())
                    .containsExactly(name);
        }
        // A percent-encoded name is decoded by the server, so it would name another index than
        // the one the allow-list and row security were checked against.
        for (var name : List.of("%73alaries", "sal%61ries", "Logs", "a:b", "<logs-{now}>", "a#b",
                "a?b", "a|b", "a>b", "caf\u00e9", "-logs", "+logs", "a;b", "a'b")) {
            assertThatThrownBy(() -> parser.parse("{\"search\":\"" + name + "\"}"))
                    .as(name)
                    .isInstanceOf(InvalidSqlException.class)
                    .hasMessageContaining("error.elasticsearch.invalid_index");
        }
        assertThatThrownBy(() -> parser.parse("{\"search\":\"" + "a".repeat(256) + "\"}"))
                .isInstanceOf(InvalidSqlException.class);
    }

    @Test
    void allowsAPatternOnlyWhereTheOperationTakesOne() {
        for (var key : List.of("search", "count", "update_by_query", "delete_by_query",
                "delete_index")) {
            assertThat(parser.parse("{\"" + key + "\":\"logs-*\"}").referencedTables())
                    .as(key).containsExactly("logs-*");
        }
        assertThat(parser.parse("{\"put_mapping\":\"logs-*\",\"properties\":{}}")
                .referencedTables()).containsExactly("logs-*");
        for (var sql : List.of(
                "{\"index\":\"logs-*\",\"document\":{\"a\":1}}",
                "{\"bulk\":\"logs-*\",\"operations\":[{\"document\":{\"a\":1}}]}",
                "{\"create_index\":\"logs-*\"}")) {
            assertThatThrownBy(() -> parser.parse(sql)).as(sql)
                    .isInstanceOf(InvalidSqlException.class)
                    .hasMessageContaining("error.elasticsearch.invalid_index");
        }
    }

    @Test
    void rejectsADocumentIdThatWouldChangeTheRequestPath() {
        for (var id : List.of("1?pipeline=p", "a/b", "../_mapping", "a#b", "a%2Fb", "a b", "a\tb",
                "..", ".", "")) {
            assertThatThrownBy(() -> parser.parse(
                    "{\"index\":\"logs\",\"id\":\"" + id.replace("\t", "\\t")
                            + "\",\"document\":{\"a\":1}}"))
                    .as(id)
                    .isInstanceOf(InvalidSqlException.class)
                    .hasMessageContaining("error.elasticsearch.argument_required")
                    .hasMessageContaining("id");
        }
        assertThat(parser.parseCommand(
                "{\"index\":\"logs\",\"id\":\"order-1_a.b:c\",\"document\":{\"a\":1}}").docId())
                .isEqualTo("order-1_a.b:c");
    }
}
