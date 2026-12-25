package com.bablsoft.accessflow.engine.redis;

import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.QueryType;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RedisCommandParserTest {

    private final RedisCommandParser parser = new RedisCommandParser(TestMessages.keyEcho());

    @Test
    void classifiesReadAsSelectAndExtractsKeyPrefix() {
        var result = parser.parse("GET user:42");
        assertThat(result.type()).isEqualTo(QueryType.SELECT);
        assertThat(result.referencedTables()).containsExactly("user");
        assertThat(result.transactional()).isFalse();
    }

    @Test
    void classifiesWritesDeletesAndAdmin() {
        assertThat(parser.parse("SET user:1 ada").type()).isEqualTo(QueryType.UPDATE);
        assertThat(parser.parse("SETNX user:1 ada").type()).isEqualTo(QueryType.INSERT);
        assertThat(parser.parse("DEL user:1").type()).isEqualTo(QueryType.DELETE);
        assertThat(parser.parse("FLUSHDB").type()).isEqualTo(QueryType.DDL);
    }

    @Test
    void bareKeyAndNoColonPrefixAreThemselves() {
        assertThat(parser.parse("INCR counter").referencedTables()).containsExactly("counter");
        assertThat(parser.parse("GET Orders:7").referencedTables()).containsExactly("orders");
    }

    @Test
    void scanAndKeysPatternYieldsItsPrefix() {
        assertThat(parser.parse("SCAN 0 MATCH orders:* COUNT 100").referencedTables())
                .containsExactly("orders");
        assertThat(parser.parse("KEYS orders:*").referencedTables()).containsExactly("orders");
        assertThat(parser.parse("KEYS orders").referencedTables()).containsExactly("orders");
    }

    @Test
    void aCommandThatReachesKeysItDoesNotNameReportsTheWildcard() {
        // An empty set would pass every allow-list; "*" is covered by none and denied by any.
        assertThat(List.of(
                "KEYS *", "KEYS *:secret", "KEYS us?r:*", "KEYS [ou]rders:*", "KEYS orders*",
                "SCAN 0", "SCAN 0 COUNT 100", "SCAN 0 MATCH *", "SCAN 0 MATCH *:1", "SCAN 0 MATCH",
                "DBSIZE", "FLUSHDB",
                "GET us?r:1", "GET :1", "GET \"\"", "DEL *"))
                .allSatisfy(command -> assertThat(parser.parse(command).referencedTables())
                        .as(command).containsExactly(RedisCommandParser.ANY_KEY));
        assertThat(RedisCommandParser.ANY_KEY).isEqualTo("*");
        assertThat(parser.parse("MGET user:1 se?sion:2").referencedTables())
                .containsExactlyInAnyOrder("user", "*");
    }

    @Test
    void everyCommandReportsAtLeastOneReference() {
        assertThat(RedisCommand.values()).allSatisfy(command -> {
            var line = new StringBuilder(command.name());
            for (int i = 0; i < Math.max(command.minArgs(), 1); i++) {
                line.append(" k:").append(i);
            }
            assertThat(parser.parse(line.toString()).referencedTables()).as(line.toString())
                    .isNotEmpty();
        });
    }

    @Test
    void aCommandThatNamesItsKeysReportsNoWildcard() {
        assertThat(List.of("GET user:1", "KEYS orders:*", "SCAN 0 MATCH orders:*", "MGET a:1 b:2",
                "COPY src:1 dst:2", "HSET user:1 name ada", "DEL user:1 user:2"))
                .allSatisfy(command -> assertThat(parser.parse(command).referencedTables())
                        .as(command).doesNotContain("*"));
    }

    @Test
    void rejectsAScanOptionGivenTwice() {
        // The gate would read the first MATCH and the executor apply the last.
        assertThat(List.of(
                "SCAN 0 MATCH orders:* MATCH secret:*",
                "SCAN 0 match orders:* COUNT 10 Match secret:*",
                "SCAN 0 MATCH COUNT MATCH secret:*",
                "SCAN 0 COUNT 10 COUNT 100000"))
                .allSatisfy(command -> assertThatThrownBy(() -> parser.parse(command)).as(command)
                        .isInstanceOf(InvalidSqlException.class)
                        .hasMessageContaining("error.redis.argument_required"));
    }

    @Test
    void readsScanOptionsOnceForTheGateAndTheExecutor() {
        var options = RedisCommandParser.scanOptions(List.of("0", "COUNT", "50", "match", "orders:*"));
        assertThat(options.match()).isEqualTo("orders:*");
        assertThat(options.count()).isEqualTo("50");
        // A pattern spelled like an option is the value of the MATCH before it, not a second option.
        assertThat(RedisCommandParser.scanOptions(List.of("0", "MATCH", "match")).match())
                .isEqualTo("match");
        assertThat(parser.parse("SCAN 0 MATCH match COUNT 5").referencedTables()).containsExactly("match");
        var none = RedisCommandParser.scanOptions(List.of("0"));
        assertThat(none.match()).isNull();
        assertThat(none.count()).isNull();
    }

    @Test
    void twoKeyAndMultiKeyCommandsContributeAllPrefixes() {
        assertThat(parser.parse("COPY src:1 dst:2").referencedTables())
                .containsExactlyInAnyOrder("src", "dst");
        assertThat(parser.parse("MGET a:1 b:2 c:3").referencedTables())
                .containsExactlyInAnyOrder("a", "b", "c");
        assertThat(parser.parse("MSET a:1 v1 b:2 v2").referencedTables())
                .containsExactlyInAnyOrder("a", "b");
    }

    @Test
    void honoursQuotedArguments() {
        var parsed = parser.parseCommand("SET greeting \"hello world\"");
        assertThat(parsed.args()).containsExactly("greeting", "hello world");
    }

    @Test
    void rejectsForbiddenCommands() {
        assertThatThrownBy(() -> parser.parse("EVAL \"return 1\" 0"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("error.redis.forbidden_command");
        assertThatThrownBy(() -> parser.parse("FLUSHALL"))
                .hasMessageContaining("error.redis.forbidden_command");
        assertThatThrownBy(() -> parser.parse("CONFIG GET maxmemory"))
                .hasMessageContaining("error.redis.forbidden_command");
    }

    @Test
    void rejectsUnknownCommands() {
        assertThatThrownBy(() -> parser.parse("FROBNICATE key"))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessageContaining("error.redis.unsupported_command");
    }

    @Test
    void rejectsBlankMultiCommandUnbalancedAndMissingArgs() {
        assertThatThrownBy(() -> parser.parse("   ")).hasMessageContaining("error.redis.blank");
        assertThatThrownBy(() -> parser.parse("GET a\nGET b"))
                .hasMessageContaining("error.redis.multiple_commands");
        assertThatThrownBy(() -> parser.parse("SET k \"unterminated"))
                .hasMessageContaining("error.redis.unbalanced");
        assertThatThrownBy(() -> parser.parse("SET onlykey"))
                .hasMessageContaining("error.redis.argument_required");
    }

    @Test
    void isCaseInsensitiveOnCommandName() {
        assertThat(parser.parse("get user:1").type()).isEqualTo(QueryType.SELECT);
    }

    @Test
    void writesAddressedByExactKeyAreReportedAsFiltered() {
        assertThat(List.of("SET user:1 ada", "HSET user:1 name ada", "EXPIRE user:1 60",
                "MSET a:1 v1 b:2 v2", "RENAME a:1 b:1", "DEL user:1 user:2", "HDEL user:1 name"))
                .allSatisfy(command ->
                        assertThat(parser.parse(command).hasWhereClause()).as(command).isTrue());
    }

    @Test
    void everyUpdateAndDeleteCommandAddressesExactKeys() {
        assertThat(RedisCommand.values())
                .filteredOn(c -> c.queryType() == QueryType.UPDATE || c.queryType() == QueryType.DELETE)
                .isNotEmpty()
                .allSatisfy(c -> assertThat(c.keyArity().addressesExactKeys()).as(c.name()).isTrue());
    }

    @Test
    void readsInsertsAndAdminCommandsAreNotReportedAsFiltered() {
        assertThat(List.of("GET user:1", "SCAN 0 MATCH user:*", "KEYS user:*", "SETNX user:1 ada",
                "FLUSHDB"))
                .allSatisfy(command ->
                        assertThat(parser.parse(command).hasWhereClause()).as(command).isFalse());
    }
}
