package com.bablsoft.accessflow.sqlreview.internal;

import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.SqlParseResult;
import com.bablsoft.accessflow.proxy.api.SqlParserService;
import com.bablsoft.accessflow.sqlreview.internal.rules.SqlRuleContext;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Turns the proxy parser's string-only {@link SqlParseResult} back into JSqlParser ASTs (#862).
 * The proxy module cannot expose JSqlParser types across the module boundary, so the rules
 * re-parse each statement slice. A single statement is the verbatim submission, so its AST line
 * numbers are real; a {@code BEGIN…COMMIT} envelope yields deparsed slices, whose lines would all
 * read 1 — those contexts are marked {@code lineNumbersKnown = false}. A slice that fails to
 * re-parse (it parsed once already, so this is defensive) is skipped and logged.
 *
 * <p>Each context also carries the tables the proxy parser found for its statement, so a rule
 * sees the set the allow-list is checked against. An envelope's result is the union over its
 * statements, so each slice is read again through the parser for its own tables; a slice the
 * parser refuses answers for the whole union.
 */
final class SqlStatementParser {

    private static final Logger log = LoggerFactory.getLogger(SqlStatementParser.class);

    private SqlStatementParser() {
    }

    static List<SqlRuleContext> parse(SqlParseResult parsed, SqlParserService parser) {
        var slices = parsed.statements();
        var contexts = new ArrayList<SqlRuleContext>(slices.size());
        for (int index = 0; index < slices.size(); index++) {
            try {
                var statement = CCJSqlParserUtil.parse(slices.get(index));
                contexts.add(new SqlRuleContext(index, statement, parsed.transactional(),
                        !parsed.transactional(), tablesOf(parsed, slices.get(index), parser)));
            } catch (JSQLParserException ex) {
                log.warn("SQL review: statement {} could not be re-parsed and is not evaluated", index);
            }
        }
        return contexts;
    }

    private static Set<String> tablesOf(SqlParseResult parsed, String slice, SqlParserService parser) {
        if (!parsed.transactional()) {
            return parsed.referencedTables();
        }
        try {
            // The dialect-less overload: the slice was admitted for its dialect with the batch.
            return parser.parse(slice).referencedTables();
        } catch (InvalidSqlException ex) {
            return parsed.referencedTables();
        }
    }
}
