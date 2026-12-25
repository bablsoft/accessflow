package com.bablsoft.accessflow.engine.redis;

import com.bablsoft.accessflow.core.api.EngineMessages;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SqlParseResult;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Parses and validates a submitted redis-cli command into an engine-neutral {@link SqlParseResult}
 * and an executable {@link ParsedRedisCommand}. The command is tokenized respecting single/double
 * quotes; only a single command is accepted (multi-line / multi-command input is rejected, the
 * key-value analogue of the SQL engine's multi-statement ban). The command name is matched against
 * the {@link RedisCommand} allow-list — server-side scripting and blast-radius commands are
 * rejected with a distinct {@code forbidden} message, anything else unknown with an
 * {@code unsupported} message, all HTTP 422.
 *
 * <p>{@code referencedTables} carries the key <em>prefix</em> (text before the first {@code :}) of
 * every key argument — {@code orders:*}→{@code orders}, {@code user:42}→{@code user}, bare
 * {@code foo}→{@code foo} — so schema allow-lists, permissions, and row-security policies target a
 * meaningful key namespace. A command that reaches keys it does not name by prefix reports
 * {@link #ANY_KEY} instead, so the set is never empty: the host lets an empty set through.
 */
class RedisCommandParser {

    private static final char[] GLOB_CHARS = {'*', '?', '['};

    /**
     * Reported for keys a command reaches without naming their prefix: a pattern that globs before
     * its first {@code :}, a {@code SCAN} with no {@code MATCH}, a command over the whole keyspace
     * ({@code DBSIZE}, {@code FLUSHDB}). No allow-list covers it and every deny-list refuses it.
     */
    static final String ANY_KEY = "*";

    private final EngineMessages messages;

    RedisCommandParser(EngineMessages messages) {
        this.messages = messages;
    }

    /** Engine-neutral parse result for the workflow layer (query type, key prefixes). */
    SqlParseResult parse(String query) {
        var parsed = parseCommand(query);
        return new SqlParseResult(parsed.command().queryType(), false, List.of(query),
                parsed.keyPrefixes(), isKeyAddressedWrite(parsed.command()), false);
    }

    /**
     * Redis has no {@code WHERE}: a write is scoped by the exact keys it names. Reporting those as
     * filtered keeps a "reject UPDATE / DELETE without WHERE" routing policy from refusing every
     * Redis write.
     */
    private static boolean isKeyAddressedWrite(RedisCommand command) {
        return (command.queryType() == QueryType.UPDATE || command.queryType() == QueryType.DELETE)
                && command.keyArity().addressesExactKeys();
    }

    /** Full parse to the executable {@link ParsedRedisCommand}; reused by the executor. */
    ParsedRedisCommand parseCommand(String query) {
        if (query == null || query.isBlank()) {
            throw invalid("error.redis.blank");
        }
        try {
            var line = singleLine(query.strip());
            var tokens = tokenize(line);
            if (tokens.isEmpty()) {
                throw new RedisParseException("error.redis.empty_command");
            }
            var name = tokens.get(0);
            if (RedisCommand.isForbidden(name)) {
                throw new RedisParseException("error.redis.forbidden_command",
                        name.toUpperCase(Locale.ROOT));
            }
            var command = RedisCommand.find(name);
            if (command == null) {
                throw new RedisParseException("error.redis.unsupported_command",
                        name.toUpperCase(Locale.ROOT));
            }
            var args = tokens.subList(1, tokens.size());
            if (args.size() < command.minArgs()) {
                throw new RedisParseException("error.redis.argument_required",
                        command.name());
            }
            return new ParsedRedisCommand(command, args, keyPrefixes(command, args));
        } catch (RedisParseException ex) {
            throw invalid(ex.messageKey(), ex.args());
        }
    }

    /** Collapse trailing/leading blank lines; reject input carrying more than one command line. */
    private static String singleLine(String query) {
        var lines = new ArrayList<String>();
        for (var line : query.split("\\R")) {
            if (!line.isBlank()) {
                lines.add(line.strip());
            }
        }
        if (lines.size() > 1) {
            throw new RedisParseException("error.redis.multiple_commands");
        }
        return lines.isEmpty() ? "" : lines.get(0);
    }

    /** Split a command line into tokens, honouring single/double quotes (quotes stripped). */
    private static List<String> tokenize(String line) {
        var tokens = new ArrayList<String>();
        var current = new StringBuilder();
        boolean inToken = false;
        char quote = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else {
                    current.append(c);
                }
                continue;
            }
            switch (c) {
                case '\'', '"' -> {
                    quote = c;
                    inToken = true;
                }
                case ' ', '\t' -> {
                    if (inToken) {
                        tokens.add(current.toString());
                        current.setLength(0);
                        inToken = false;
                    }
                }
                default -> {
                    current.append(c);
                    inToken = true;
                }
            }
        }
        if (quote != 0) {
            throw new RedisParseException("error.redis.unbalanced");
        }
        if (inToken) {
            tokens.add(current.toString());
        }
        return tokens;
    }

    private static Set<String> keyPrefixes(RedisCommand command, List<String> args) {
        var prefixes = new LinkedHashSet<String>();
        switch (command.keyArity()) {
            case NONE -> prefixes.add(ANY_KEY);
            case FIRST -> addPrefix(prefixes, args.get(0));
            case FIRST_TWO -> {
                addPrefix(prefixes, args.get(0));
                addPrefix(prefixes, args.get(1));
            }
            case ALL -> args.forEach(arg -> addPrefix(prefixes, arg));
            case ALTERNATING -> {
                for (int i = 0; i < args.size(); i += 2) {
                    addPrefix(prefixes, args.get(i));
                }
            }
            case PATTERN_FIRST -> addPrefix(prefixes, args.get(0));
            case SCAN_MATCH -> addPrefix(prefixes, scanOptions(args).match());
        }
        return prefixes;
    }

    /** The options of {@code SCAN cursor [MATCH pattern] [COUNT n]}; {@code null} for one not given. */
    record ScanOptions(String match, String count) {
    }

    /**
     * Reads the {@code SCAN} options once, for the gate and the executor alike. An option given twice
     * is refused: one of the two would be checked and the other applied.
     */
    static ScanOptions scanOptions(List<String> args) {
        String match = null;
        String count = null;
        for (int i = 1; i < args.size() - 1; i++) {
            var option = args.get(i).toUpperCase(Locale.ROOT);
            if (option.equals("MATCH")) {
                if (match != null) {
                    throw new RedisParseException("error.redis.argument_required", "SCAN MATCH");
                }
                match = args.get(++i);
            } else if (option.equals("COUNT")) {
                if (count != null) {
                    throw new RedisParseException("error.redis.argument_required", "SCAN COUNT");
                }
                count = args.get(++i);
            }
        }
        return new ScanOptions(match, count);
    }

    /**
     * Lowercased text before the first {@code :}, or {@link #ANY_KEY} when there is none to name: no
     * key or pattern at all, an empty prefix, or one that carries a glob metacharacter.
     */
    private static void addPrefix(Set<String> prefixes, String key) {
        if (key == null || key.isBlank()) {
            prefixes.add(ANY_KEY);
            return;
        }
        int colon = key.indexOf(':');
        var prefix = (colon >= 0 ? key.substring(0, colon) : key).toLowerCase(Locale.ROOT);
        prefixes.add(prefix.isBlank() || containsGlob(prefix) ? ANY_KEY : prefix);
    }

    private static boolean containsGlob(String s) {
        for (char g : GLOB_CHARS) {
            if (s.indexOf(g) >= 0) {
                return true;
            }
        }
        return false;
    }

    private InvalidSqlException invalid(String key, Object... args) {
        return new InvalidSqlException(messages.get(key, args));
    }
}
