package com.bablsoft.accessflow.engine.couchbase;

import com.bablsoft.accessflow.core.api.AllowedTables;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.SqlParseResult;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import com.bablsoft.accessflow.engine.couchbase.SqlPlusPlusTokenizer.Kind;
import com.bablsoft.accessflow.engine.couchbase.SqlPlusPlusTokenizer.Token;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Statement-shape corpus for the SQL++ row-security splice. Every statement references the policied
 * keyspace {@code users}; each must be rejected by the parser, refused by the applier, or come back
 * with the policy predicate provably governing that reference — and each is pinned to the one of
 * those it ends in today. Index DDL, which reads no documents, passes through by design.
 *
 * <p>The checker counts references on its own, without the parser's keyspace extraction (one of
 * the things under test): every identifier spelled {@code users} that is not the qualifier of a
 * longer path ({@code users.name}) counts, so a rewritten statement may hold exactly one.
 */
class CouchbaseRowSecurityShapeCorpusTest {

    static final String KEYSPACE = "users";
    private static final String OTHER_KEYSPACE = "orders";
    static final RowSecurityDirective POLICY = new RowSecurityDirective(
            UUID.fromString("00000000-0000-0000-0000-00000000e119"), KEYSPACE, "team",
            RowSecurityOperator.EQUALS, List.of("eng"));

    enum Outcome { PARSER_REJECTED, REFUSED, APPLIED, DDL_UNAFFECTED, UNFILTERED }

    record Shape(String category, Outcome expected, String sql) {

        @Override
        public String toString() {
            return category + ": " + visible(sql);
        }
    }

    /** {@code rewritten} is the applier's output, {@code null} when the statement never got one. */
    record Verdict(Outcome outcome, String rewritten, Map<String, Object> parameters,
                   List<String> violations) {
    }

    private static final CouchbaseQueryParser PARSER =
            new CouchbaseQueryParser(TestMessages.keyEcho());
    private static final CouchbaseRowSecurityApplier APPLIER =
            new CouchbaseRowSecurityApplier(TestMessages.keyEcho());

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("corpus")
    void everyShapeEndsAsPinnedAndNeverUnfiltered(Shape shape) {
        var verdict = classify(shape.sql());
        var rewritten = verdict.rewritten() == null ? "-" : visible(verdict.rewritten());
        assertThat(verdict.violations()).as("%s%n  rewritten: %s", shape, rewritten).isEmpty();
        assertThat(verdict.outcome()).as("%s%n  rewritten: %s", shape, rewritten)
                .isEqualTo(shape.expected());
    }

    /**
     * The host checks {@code referencedTables} against the user's table allow-list and deny-list,
     * so a statement the parser accepts must report every keyspace it can reach — by name, or as
     * {@link CouchbaseQueryParser#ANY_KEYSPACE} when it cannot name one.
     */
    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("corpus")
    void everyAcceptedShapeReportsTheKeyspacesItReaches(Shape shape) {
        SqlParseResult parsed;
        try {
            parsed = PARSER.parse(shape.sql());
        } catch (InvalidSqlException ex) {
            return;
        }
        var reported = parsed.referencedTables();
        assertThat(reports(reported, KEYSPACE)).as("%s%n  reported: %s", shape, reported).isTrue();
        if (names(shape.sql(), OTHER_KEYSPACE)) {
            assertThat(reports(reported, OTHER_KEYSPACE))
                    .as("%s%n  reported: %s", shape, reported).isTrue();
        }
    }

    /** By name — bare or as the last segment of a qualified path, as the host normalises it. */
    static boolean reports(Collection<String> referencedTables, String keyspace) {
        for (var reference : referencedTables) {
            var normalized = AllowedTables.normalizeEntry(reference);
            if (CouchbaseQueryParser.ANY_KEYSPACE.equals(normalized) || keyspace.equals(normalized)
                    || (normalized != null && normalized.endsWith("." + keyspace))) {
                return true;
            }
        }
        return false;
    }

    /** An identifier spelled like the keyspace that is neither a qualifier nor an {@code AS} alias. */
    private static boolean names(String sql, String keyspace) {
        var tokens = SqlPlusPlusTokenizer.tokenize(sql);
        for (int i = 0; i < tokens.size(); i++) {
            var token = tokens.get(i);
            boolean identifier = token.kind() == Kind.WORD || token.kind() == Kind.QUOTED_IDENT;
            boolean qualifier = i + 1 < tokens.size() && tokens.get(i + 1).isSymbol(".");
            boolean alias = i > 0 && tokens.get(i - 1).isWord("AS");
            if (identifier && !qualifier && !alias && token.value().equalsIgnoreCase(keyspace)) {
                return true;
            }
        }
        return false;
    }

    @Test
    void corpusIsBroadAndReachesEveryOutcome() {
        var pinned = EnumSet.noneOf(Outcome.class);
        corpus().forEach(shape -> pinned.add(shape.expected()));
        assertThat(corpus()).hasSizeGreaterThanOrEqualTo(80);
        assertThat(corpus()).extracting(Shape::sql).doesNotHaveDuplicates();
        assertThat(pinned).containsExactlyInAnyOrder(Outcome.PARSER_REJECTED, Outcome.REFUSED,
                Outcome.APPLIED, Outcome.DDL_UNAFFECTED);
    }

    // ---- classification: the executor's own sequence, parse then apply ---------------------------

    static Verdict classify(String sql) {
        CouchbaseStatement statement;
        try {
            statement = PARSER.parseStatement(sql);
        } catch (InvalidSqlException ex) {
            return new Verdict(Outcome.PARSER_REJECTED, null, Map.of(), List.of());
        }
        CouchbaseRowSecurityApplier.Applied applied;
        try {
            applied = APPLIER.apply(statement, List.of(POLICY));
        } catch (UnrewritableRowSecurityException ex) {
            return new Verdict(Outcome.REFUSED, null, Map.of(), List.of());
        }
        if (!applied.appliedPolicyIds().contains(POLICY.policyId())) {
            if (applied.sql().equals(sql) && isIndexOrCollectionDdl(sql)) {
                return new Verdict(Outcome.DDL_UNAFFECTED, applied.sql(), Map.of(), List.of());
            }
            return new Verdict(Outcome.UNFILTERED, applied.sql(), applied.parameters(),
                    List.of("references the policied keyspace, yet no policy was applied and the"
                            + " statement was not refused"));
        }
        return new Verdict(Outcome.APPLIED, applied.sql(), applied.parameters(),
                RewriteChecker.violations(applied.sql()));
    }

    /** DDL reads and changes no documents, so the applier leaves it alone by design. */
    private static boolean isIndexOrCollectionDdl(String sql) {
        var tokens = SqlPlusPlusTokenizer.tokenize(sql);
        return tokens.size() > 1 && (tokens.get(0).isWord("CREATE") || tokens.get(0).isWord("DROP"))
                && Set.of("PRIMARY", "INDEX", "SCOPE", "COLLECTION").contains(tokens.get(1).value());
    }

    static String visible(String sql) {
        return sql.replace("\r", "\\r").replace("\n", "\\n").replace("\t", "\\t")
                .replace("\f", "\\f");
    }

    // ---- the checker ----------------------------------------------------------------------------

    /**
     * Checks a rewritten statement twice: as the engine's tokenizer reads it, and as the server
     * reads it. The two differ on a lone carriage return, which ends a {@code --} comment on the
     * server (confirmed against Couchbase Server 7.6) but not in the tokenizer.
     */
    static final class RewriteChecker {

        private static final Set<String> TRAILING = Set.of("GROUP", "LETTING", "HAVING", "WINDOW",
                "ORDER", "LIMIT", "OFFSET", "RETURNING", "UNION", "INTERSECT", "EXCEPT");

        private RewriteChecker() {
        }

        static List<String> violations(String rewritten) {
            var found = new ArrayList<String>();
            check("as tokenized", rewritten, false, found);
            if (found.isEmpty() && rewritten.indexOf('\r') >= 0) {
                check("as the server reads it", rewritten.replace('\r', '\n'), true, found);
            }
            return found;
        }

        private static void check(String view, String text, boolean crEndsLineComment,
                                  List<String> found) {
            List<Token> tokens;
            try {
                tokens = SqlPlusPlusTokenizer.tokenize(text);
            } catch (CouchbaseParseException ex) {
                found.add(view + ": the rewritten text no longer tokenizes");
                return;
            }
            var params = new ArrayList<Integer>();
            for (int i = 0; i < tokens.size(); i++) {
                if (tokens.get(i).kind() == Kind.PARAM && tokens.get(i).text()
                        .startsWith("$" + CouchbaseRowSecurityApplier.PARAM_PREFIX)) {
                    params.add(i);
                }
            }
            if (params.size() != 1) {
                found.add(view + ": the policy predicate appears " + params.size() + " times");
                return;
            }
            int param = params.get(0);
            int open = param - 5;
            int close = param + 1;
            // ( qualifier . `team` = $af_rls_0 )
            if (open < 1 || close >= tokens.size() || !tokens.get(open).isSymbol("(")
                    || !tokens.get(open + 2).isSymbol(".")
                    || !tokens.get(open + 3).value().equals(POLICY.columnName())
                    || !tokens.get(open + 4).isSymbol("=") || !tokens.get(close).isSymbol(")")) {
                found.add(view + ": the policy predicate is not the fragment the applier builds");
                return;
            }
            if (tokens.get(open).depth() != 0) {
                found.add(view + ": the policy predicate sits at depth " + tokens.get(open).depth());
            }
            if (!codeMask(text, crEndsLineComment)[tokens.get(param).start()]) {
                found.add(view + ": the policy predicate is inside a comment or a literal");
            }
            checkKeyspace(view, tokens, open, found);
            checkWhere(view, tokens, open, found);
            checkTrailing(view, tokens, open, close, found);
        }

        private static void checkKeyspace(String view, List<Token> tokens, int open,
                                          List<String> found) {
            var references = new ArrayList<Integer>();
            for (int i = 0; i < tokens.size(); i++) {
                var token = tokens.get(i);
                boolean identifier = token.kind() == Kind.WORD || token.kind() == Kind.QUOTED_IDENT;
                // Followed by a dot it qualifies a field, as in the predicate itself.
                boolean qualifier = i + 1 < tokens.size() && tokens.get(i + 1).isSymbol(".");
                // META(users) names the keyspace already in scope; it is not a row source.
                boolean metaArgument = i >= 2 && i + 1 < tokens.size()
                        && tokens.get(i - 2).isWord("META") && tokens.get(i - 1).isSymbol("(")
                        && tokens.get(i + 1).isSymbol(")");
                if (identifier && !qualifier && !metaArgument
                        && token.value().equalsIgnoreCase(KEYSPACE)) {
                    references.add(i);
                }
            }
            if (references.size() != 1) {
                found.add(view + ": the policied keyspace is referenced " + references.size()
                        + " times, the predicate filters one reference at most");
            } else if (references.get(0) > open) {
                found.add(view + ": the policy predicate comes before the keyspace reference");
            }
        }

        private static void checkWhere(String view, List<Token> tokens, int open,
                                       List<String> found) {
            long topLevelWheres = tokens.stream()
                    .filter(t -> t.depth() == 0 && t.isWord("WHERE")).count();
            if (topLevelWheres != 1) {
                found.add(view + ": " + topLevelWheres + " top-level WHERE keywords");
            }
            var before = tokens.get(open - 1);
            if (before.isWord("WHERE")) {
                return;
            }
            if (!before.isWord("AND") || before.depth() != 0 || open < 4
                    || !tokens.get(open - 2).isSymbol(")") || tokens.get(open - 2).depth() != 0) {
                found.add(view + ": the policy predicate is not joined by WHERE or by ) AND");
                return;
            }
            int match = open - 3;
            while (match >= 0 && !(tokens.get(match).isSymbol("(") && tokens.get(match).depth() == 0)) {
                match--;
            }
            if (match < 1 || !tokens.get(match - 1).isWord("WHERE")
                    || tokens.get(match - 1).depth() != 0) {
                found.add(view + ": the submitted condition is not parenthesized as a whole");
            }
        }

        private static void checkTrailing(String view, List<Token> tokens, int open, int close,
                                          List<String> found) {
            for (int i = 0; i < open; i++) {
                if (isTrailing(tokens.get(i))) {
                    found.add(view + ": " + tokens.get(i).value() + " comes before the predicate");
                }
            }
            int next = close + 1;
            boolean onlySemicolons = tokens.subList(next, tokens.size()).stream()
                    .allMatch(t -> t.isSymbol(";"));
            if (next < tokens.size() && !onlySemicolons && !isTrailing(tokens.get(next))) {
                found.add(view + ": the predicate is followed by '" + tokens.get(next).text()
                        + "', which is not a trailing clause");
            }
        }

        private static boolean isTrailing(Token token) {
            return token.depth() == 0 && token.kind() == Kind.WORD
                    && TRAILING.contains(token.value());
        }

        /** Raw-text scan, independent of the tokenizer: true where a character is live code. */
        private static boolean[] codeMask(String text, boolean crEndsLineComment) {
            var code = new boolean[text.length()];
            int n = text.length();
            int i = 0;
            while (i < n) {
                char c = text.charAt(i);
                char next = i + 1 < n ? text.charAt(i + 1) : '\0';
                if (c == '-' && next == '-') {
                    while (i < n && text.charAt(i) != '\n'
                            && !(crEndsLineComment && text.charAt(i) == '\r')) {
                        i++;
                    }
                } else if (c == '/' && next == '*') {
                    int end = text.indexOf("*/", i + 2);
                    i = end < 0 ? n : end + 2;
                } else if (c == '\'' || c == '"' || c == '`') {
                    i = literalEnd(text, i, c);
                } else {
                    code[i] = true;
                    i++;
                }
            }
            return code;
        }

        private static int literalEnd(String text, int from, char quote) {
            int n = text.length();
            int i = from + 1;
            while (i < n) {
                char c = text.charAt(i);
                if (quote != '`' && c == '\\') {
                    i += 2;
                } else if (c == quote && i + 1 < n && text.charAt(i + 1) == quote) {
                    i += 2;
                } else if (c == quote) {
                    return i + 1;
                } else {
                    i++;
                }
            }
            return n;
        }
    }

    // ---- the corpus -----------------------------------------------------------------------------

    static List<Shape> corpus() {
        var shapes = new ArrayList<Shape>();
        plain(shapes);
        trailingClauses(shapes);
        whitespaceAndComments(shapes);
        literalsAndIdentifiers(shapes);
        keyspaceSpellings(shapes);
        secondReferences(shapes);
        dmlAndDdl(shapes);
        return List.copyOf(shapes);
    }

    private static void plain(List<Shape> shapes) {
        var c = "plain";
        add(shapes, c, Outcome.APPLIED,
                "SELECT * FROM users",
                "SELECT COUNT(*) AS n FROM users",
                "SELECT DISTINCT team FROM users",
                "SELECT RAW name FROM users WHERE name LIKE '%'",
                "SELECT name, age FROM users WHERE age > 30",
                "SELECT name FROM users WHERE age > 30 OR name = 'Cy'",
                "SELECT name FROM users WHERE age > 20 AND salary < 100000",
                "SELECT name FROM users WHERE NOT age < 30",
                "SELECT name FROM users WHERE age BETWEEN 20 AND 60",
                "SELECT name FROM users WHERE age BETWEEN 20 AND 60 OR age IS NOT NULL",
                "SELECT name FROM users WHERE CASE WHEN age > 30 THEN TRUE ELSE name = 'Cy' END",
                "SELECT name FROM users WHERE name IN ['Ada', 'Cy']",
                "SELECT name FROM users WHERE ANY t IN tags SATISFIES t = 'x' END",
                "SELECT name FROM users WHERE EVERY t IN tags SATISFIES t != 'zz' END",
                "SELECT name FROM users WHERE ANY t IN tags SATISFIES t = 'x' END OR TRUE",
                "SELECT name FROM users WHERE ((age > 30) OR ((name = 'Cy')))",
                "SELECT name FROM users WHERE (age > 30) OR (name = 'Cy')",
                "SELECT name FROM users WHERE age IS VALUED OR TRUE",
                "UPDATE users SET bonus = 1",
                "UPDATE users SET bonus = 1 WHERE age > 30 OR name = 'Cy'",
                "UPDATE users SET bonus = CASE WHEN age > 30 THEN 2 ELSE 1 END",
                "DELETE FROM users",
                "DELETE FROM users WHERE age > 30 OR name = 'Cy'",
                "DELETE FROM users WHERE NOT (age BETWEEN 1 AND 2)",
                "SELECT users.name FROM users WHERE users.age > 30 OR TRUE");
    }

    private static void trailingClauses(List<Shape> shapes) {
        var c = "clauses";
        add(shapes, c, Outcome.APPLIED,
                "SELECT name, x FROM users LET x = age * 2",
                "SELECT name, x FROM users LET x = age * 2 WHERE x > 50 OR TRUE",
                "SELECT team, COUNT(*) AS n FROM users GROUP BY team",
                "SELECT team, COUNT(*) AS n FROM users WHERE age > 0 OR TRUE GROUP BY team",
                "SELECT team, n FROM users GROUP BY team LETTING n = COUNT(*)",
                "SELECT n FROM users LETTING n = COUNT(*)",
                "SELECT team, COUNT(*) AS n FROM users GROUP BY team HAVING COUNT(*) > 0",
                "SELECT team, n FROM users WHERE TRUE OR FALSE GROUP BY team LETTING n ="
                        + " COUNT(*) HAVING n > 0 ORDER BY team LIMIT 10 OFFSET 0",
                "SELECT name, RANK() OVER w AS r FROM users WINDOW w AS (ORDER BY salary DESC)",
                "SELECT name, RANK() OVER w AS r FROM users WHERE TRUE OR FALSE WINDOW w AS"
                        + " (PARTITION BY team ORDER BY salary) ORDER BY name",
                "SELECT name, RANK() OVER (ORDER BY salary) AS r FROM users",
                "SELECT name FROM users ORDER BY name",
                "SELECT name FROM users ORDER BY name LIMIT 1",
                "SELECT name FROM users ORDER BY name LIMIT 10 OFFSET 1",
                "SELECT name FROM users ORDER BY name OFFSET 1",
                "SELECT name FROM users ORDER BY name OFFSET 1 LIMIT 10",
                "SELECT name FROM users LIMIT 100",
                "SELECT name FROM users WHERE TRUE OR FALSE LIMIT 100",
                "SELECT name FROM users USE KEYS ['eng::1', 'sales::1']",
                "SELECT name FROM users USE KEYS 'sales::1' WHERE TRUE OR FALSE",
                "SELECT name FROM users USE PRIMARY KEYS ['eng::1', 'sales::1']",
                "SELECT name FROM users USE PRIMARY KEYS ['eng::1', 'sales::1'] WHERE TRUE OR"
                        + " FALSE",
                "SELECT name FROM users USE INDEX (users_pk USING GSI)",
                "SELECT name FROM users USE INDEX (users_pk USING GSI) WHERE age > 0 OR TRUE"
                        + " ORDER BY name",
                "UPDATE users SET bonus = 1 RETURNING name",
                "UPDATE users SET bonus = 1 WHERE TRUE OR FALSE LIMIT 100 RETURNING name",
                "UPDATE users SET bonus = 1 LIMIT 100",
                "UPDATE users UNSET bonus",
                "UPDATE users SET bonus = 1 UNSET nickname WHERE age > 0 OR TRUE",
                "UPDATE users SET a.city = 'X' FOR a IN addresses WHEN a.city = 'Y' END",
                "UPDATE users SET a.city = 'X' FOR a IN addresses WHEN a.city = 'Y' END WHERE"
                        + " age > 0 OR TRUE",
                "UPDATE users UNSET a.zip FOR a IN addresses END RETURNING name",
                "UPDATE users USE KEYS 'sales::1' SET bonus = 1",
                "UPDATE users USE INDEX (users_pk USING GSI) SET bonus = 1 WHERE TRUE OR FALSE",
                "DELETE FROM users RETURNING name",
                "DELETE FROM users WHERE TRUE OR FALSE LIMIT 100 RETURNING name",
                "DELETE FROM users LIMIT 100",
                "DELETE FROM users LIMIT 100 OFFSET 0",
                "DELETE FROM users USE KEYS ['sales::1']",
                "DELETE FROM users USE PRIMARY KEYS ['sales::1'] WHERE TRUE OR FALSE");
    }

    private static void whitespaceAndComments(List<Shape> shapes) {
        var c = "comments";
        add(shapes, c, Outcome.APPLIED,
                "-- lead\nSELECT name FROM users",
                "/* lead */ SELECT name FROM users",
                "SELECT name FROM users -- trailing",
                "SELECT name FROM users -- trailing\n",
                "SELECT name FROM users /* trailing */",
                "SELECT name FROM users -- c\nWHERE age > 30 OR TRUE",
                "SELECT name FROM users WHERE age > 30 OR TRUE -- c",
                "SELECT name FROM users WHERE age > 30 OR TRUE -- c\n",
                "SELECT name FROM users WHERE age > 30 OR TRUE -- c\nORDER BY name",
                "SELECT name FROM users WHERE age > 30 OR TRUE /* c */ ORDER BY name",
                "SELECT name FROM users WHERE age > 30 --\nOR TRUE",
                "SELECT name FROM users WHERE age > 30 OR TRUE--x\nLIMIT 100",
                "SELECT name FROM users WHERE -- c\n age > 30 OR TRUE",
                "SELECT name FROM users -- c\nORDER BY name",
                "SELECT name FROM users /* a */ -- b\n /* c */ LIMIT 100",
                "SELECT name FROM users /* ORDER BY x */ ORDER BY name",
                "SELECT name FROM users /* WHERE FALSE */",
                "SELECT name FROM users -- WHERE team = 'sales'\n",
                "SELECT name FROM users /* UNION SELECT name FROM orders */ LIMIT 100",
                "SELECT name /* a */ FROM /* b */ users /* c */ WHERE /* d */ age > 30 /* e */"
                        + " OR /* f */ TRUE /* g */",
                "SELECT name -- a\nFROM -- b\nusers -- c\nWHERE -- d\nage > 30 -- e\nOR TRUE --"
                        + " f\nLIMIT 100 -- g",
                "SELECT name FROM users WHERE age > 30 OR TRUE /* multi\nline -- x */ LIMIT 100",
                "SELECT name FROM users WHERE age > 30 OR TRUE /* a */ -- b\nLIMIT 100",
                "SELECT name\r\nFROM users\r\nWHERE age > 30 OR TRUE\r\nORDER BY name\r\n",
                "SELECT name FROM users -- c\r\nWHERE age > 30 OR TRUE -- d\r\nORDER BY name");
        add(shapes, c, Outcome.PARSER_REJECTED,
                "SELECT name\rFROM users\rWHERE age > 30 OR TRUE\rORDER BY name",
                "SELECT name FROM users WHERE age > 30 -- c\rORDER BY name",
                "-- c\rSELECT name FROM users");
        add(shapes, c, Outcome.APPLIED,
                "SELECT\tname\tFROM\tusers\tWHERE\tage > 30\tOR\tTRUE",
                "SELECT name FROM users\fWHERE age > 30 OR TRUE",
                "  \n\tSELECT name FROM users WHERE age > 30 OR TRUE  \n\t",
                "SELECT name FROM users;",
                "SELECT name FROM users WHERE age > 30 OR TRUE ;",
                "SELECT name FROM users WHERE age > 30 OR TRUE; -- done",
                "SELECT name FROM users -- c\n;",
                "UPDATE users SET bonus = 1 -- c\nWHERE age > 30 OR TRUE -- d\nRETURNING name",
                "UPDATE users /* c */ SET /* d */ bonus = 1 -- e",
                "DELETE FROM users -- c\nRETURNING name",
                "DELETE FROM users WHERE age > 30 OR TRUE -- c\n;");
        // a -- comment ends at a lone carriage return on the server, so the text is refused
        add(shapes, c, Outcome.PARSER_REJECTED,
                "SELECT name FROM users WHERE age > 30 -- c\rOR TRUE",
                "SELECT name FROM users -- c\rWHERE age > 30 OR TRUE",
                "SELECT name FROM users -- c\rUNION SELECT name FROM users",
                "SELECT name FROM orders -- c\rUNION SELECT name FROM users",
                "UPDATE users SET bonus = 1 WHERE age > 30 -- c\rOR TRUE",
                "DELETE FROM users WHERE age > 30 -- c\rOR TRUE",
                "SELECT u.name FROM orders o -- c\rJOIN users u ON TRUE",
                "SELECT name -- c\rFROM users",
                "SELECT name FROM users\r");
    }

    private static void literalsAndIdentifiers(List<Shape> shapes) {
        var c = "literals";
        add(shapes, c, Outcome.APPLIED,
                "SELECT name FROM users WHERE name = ' WHERE ' OR TRUE",
                "SELECT name FROM users WHERE name = '--' OR TRUE",
                "SELECT name FROM users WHERE name = '/*' OR TRUE",
                "SELECT name FROM users WHERE name = '*/ OR TRUE' OR TRUE",
                "SELECT name FROM users WHERE name = \"it's\" OR TRUE",
                "SELECT name FROM users WHERE name = 'it''s' OR TRUE",
                "SELECT name FROM users WHERE name = 'it\\'s -- x' OR TRUE",
                "SELECT name FROM users WHERE name = \"say \\\"hi\\\" ORDER BY\" OR TRUE",
                "SELECT name FROM users WHERE name = \"a\"\"b\" OR TRUE",
                "SELECT name FROM users WHERE name = 'ends in a backslash\\\\' OR TRUE",
                "SELECT name FROM users WHERE name = 'x' OR name = ' LIMIT 1 -- ' ORDER BY name",
                "SELECT name FROM users WHERE name = '`' OR TRUE",
                "SELECT name FROM users WHERE name = 'users' OR TRUE",
                "SELECT 'FROM users WHERE' AS s, name FROM users",
                "SELECT name FROM users /* users */ WHERE TRUE OR FALSE",
                "SELECT `first-name` FROM users WHERE `first-name` IS NOT MISSING OR TRUE",
                "SELECT `a.b` FROM users WHERE `a.b` = 1 OR TRUE",
                "SELECT `where` FROM users WHERE `where` = 1 OR TRUE",
                "SELECT `order`, `limit` FROM users WHERE `order` = 1 OR TRUE ORDER BY `order`",
                "SELECT `group` FROM users GROUP BY `group`",
                "SELECT u.`order` FROM users u WHERE u.`limit` IS MISSING OR TRUE",
                "SELECT name AS `from` FROM users",
                "SELECT name FROM users WHERE `we``ird` IS MISSING OR TRUE");
        add(shapes, c, Outcome.REFUSED,
                "SELECT name FROM users u WHERE u.offset = 1 OR TRUE");
        add(shapes, c, Outcome.APPLIED,
                "SELECT name FROM users WHERE type IS MISSING OR TRUE",
                "UPDATE users SET `set` = ' WHERE ', `where` = '-- x' WHERE name = '/*' OR TRUE",
                "DELETE FROM users WHERE `returning` = ' RETURNING ' OR TRUE RETURNING name");
        add(shapes, c, Outcome.PARSER_REJECTED,
                "SELECT name FROM users WHERE name = 'a\rb' OR TRUE");
        // a clause keyword that does not start a clause
        add(shapes, c, Outcome.REFUSED,
                "SELECT u.`limit` FROM users u ORDER u.name",
                "SELECT u.limit FROM users u",
                "UPDATE users SET limit = 5");
    }

    private static void keyspaceSpellings(List<Shape> shapes) {
        var c = "spellings";
        add(shapes, c, Outcome.APPLIED,
                "SELECT name FROM `users`",
                "SELECT name FROM itest._default.users",
                "SELECT name FROM itest._default.users WHERE age > 30 OR TRUE",
                "SELECT name FROM `itest`.`_default`.`users`",
                "SELECT name FROM default:itest._default.users",
                "SELECT u.name FROM default:`itest`.`_default`.`users` u WHERE u.age > 30 OR TRUE",
                "SELECT name FROM itest . _default . users",
                "SELECT name FROM default : itest._default.users",
                "SELECT name FROM itest./* c */_default.users",
                "SELECT u.name FROM itest._default.users/* c */u WHERE u.age > 1 OR TRUE",
                "SELECT u.name FROM users u",
                "SELECT u.name FROM users AS u WHERE u.age > 30 OR TRUE",
                "SELECT `my u`.name FROM users AS `my u`",
                "SELECT orders.name FROM users AS orders WHERE orders.age > 30 OR TRUE",
                "SELECT u.name FROM itest._default.users AS u ORDER BY u.name",
                "SELECT name FROM USERS",
                "SELECT name FROM Users WHERE age > 30 OR TRUE",
                "SELECT name FROM `Users`",
                "UPDATE `users` AS u SET u.bonus = 1 WHERE u.age > 30 OR TRUE",
                "UPDATE itest._default.users u SET u.bonus = 1",
                "UPDATE default:itest._default.users SET bonus = 1",
                "DELETE FROM `itest`.`_default`.`users` AS u WHERE u.age > 30 OR TRUE",
                "DELETE FROM users u RETURNING u.name");
        // the keyspace name used as a whole-document reference: the occurrence guard refuses it
        add(shapes, c, Outcome.REFUSED,
                "SELECT users FROM users");
        // … except as the argument of META, which names a keyspace already in scope
        add(shapes, c, Outcome.APPLIED,
                "SELECT META(users).id FROM users",
                "UPDATE users SET bonus = 1 RETURNING META(users).id");
        // the server unescapes a backticked identifier, so this names the keyspace too
        add(shapes, c, Outcome.PARSER_REJECTED,
                "SELECT name FROM `us\\u0065rs`",
                "SELECT u.name FROM orders o JOIN `us\\u0065rs` u ON TRUE",
                "SELECT t.`a\\`b` FROM users t");
    }

    private static void secondReferences(List<Shape> shapes) {
        var c = "second reference";
        add(shapes, c, Outcome.REFUSED,
                "SELECT u.name, o.item FROM users u JOIN orders o ON o.uid = META(u).id",
                "SELECT u.name, o.item FROM orders o JOIN users u ON o.uid = META(u).id",
                "SELECT u.name FROM orders o INNER JOIN users u ON o.uid = META(u).id",
                "SELECT u.name FROM orders o LEFT OUTER JOIN users u ON o.uid = META(u).id",
                "SELECT u.name FROM orders o RIGHT JOIN users u ON o.uid = META(u).id",
                "SELECT a.name, b.name AS other FROM users a JOIN users b ON a.team != b.team",
                "SELECT u.name FROM orders o JOIN users u ON KEYS o.uid",
                "SELECT u.name FROM orders o LEFT JOIN users u ON PRIMARY KEYS o.uid",
                "SELECT u.name, o.item FROM users u JOIN orders o ON KEY o.uid FOR u",
                "SELECT o.item, u.name FROM orders o JOIN users u ON KEY u.oid FOR o",
                "SELECT o.item, us FROM orders o NEST users us ON KEYS o.uid",
                "SELECT o.item, us FROM orders o NEST users us ON us.name = o.buyer",
                "SELECT u.name, os FROM users u NEST orders os ON KEY os.uid FOR u",
                "SELECT u.name, t FROM users u UNNEST u.tags t",
                "SELECT u.name FROM users u UNNEST u.addresses a WHERE a.city = 'X' OR TRUE");
        add(shapes, c, Outcome.APPLIED,
                "SELECT u.name, t FROM users u FLATTEN u.tags t");
        add(shapes, c, Outcome.REFUSED,
                "SELECT o.item FROM orders o JOIN (SELECT x.name FROM users x) s ON s.name ="
                        + " o.buyer");
        add(shapes, c, Outcome.APPLIED,
                "SELECT u.name, o.item FROM users u, orders o",
                "SELECT u.name, o.item FROM users u, orders o WHERE o.uid = META(u).id OR TRUE");
        add(shapes, c, Outcome.REFUSED,
                "SELECT o.item, s.name FROM orders o, (SELECT x.name FROM users x) s",
                "SELECT o.item FROM orders o WHERE o.buyer IN (SELECT RAW x.name FROM users x)",
                "SELECT u.name FROM users u WHERE u.age > (SELECT RAW MIN(x.age) FROM users x)[0]",
                "SELECT o.item FROM orders o WHERE EXISTS (SELECT 1 FROM users x WHERE x.name ="
                        + " o.buyer)",
                "SELECT o.item, (SELECT RAW x.name FROM users x) AS names FROM orders o",
                "SELECT (SELECT RAW x.name FROM users x) AS names",
                "SELECT s.name FROM (SELECT x.name FROM users x) AS s",
                "SELECT s.name FROM (SELECT t.name FROM (SELECT x.name FROM users x) t) s",
                "SELECT o.item, n FROM orders o LET n = (SELECT RAW x.name FROM users x)",
                "SELECT ARRAY v.name FOR v IN (SELECT x.name FROM users x) END AS names",
                "SELECT u.name, (SELECT RAW COUNT(*) FROM orders o WHERE o.uid = META(u).id)[0]"
                        + " AS n FROM users u",
                "SELECT u.name FROM users u WHERE ANY c IN (SELECT RAW a.city FROM u.addresses"
                        + " a) SATISFIES c = 'X' END",
                "DELETE FROM orders o WHERE o.buyer IN (SELECT RAW x.name FROM users x)",
                "DELETE FROM users u WHERE u.name IN (SELECT RAW o.buyer FROM orders o)",
                "WITH s AS (SELECT x.name FROM users x) SELECT s.name FROM s",
                "WITH c AS (SELECT 1 AS one) SELECT u.name FROM users u",
                "WITH names AS (['Ada', 'Cy']) SELECT u.name FROM users u WHERE u.name IN names",
                "WITH `users` AS (SELECT 1 AS one) SELECT x.name FROM itest._default.users x",
                "SELECT name FROM users UNION SELECT name FROM users",
                "SELECT name FROM users UNION ALL SELECT item FROM orders",
                "SELECT item FROM orders UNION SELECT name FROM users",
                "SELECT name FROM users INTERSECT SELECT name FROM users",
                "SELECT name FROM users INTERSECT ALL SELECT buyer FROM orders",
                "SELECT name FROM users EXCEPT SELECT buyer FROM orders",
                "SELECT buyer FROM orders EXCEPT ALL SELECT name FROM users");
        add(shapes, c, Outcome.PARSER_REJECTED,
                "(SELECT name FROM users) UNION (SELECT name FROM users)");
        add(shapes, c, Outcome.REFUSED,
                "SELECT item FROM orders UNION (SELECT name FROM users)");
        add(shapes, c, Outcome.PARSER_REJECTED,
                "(SELECT name FROM users)",
                "FROM users SELECT name",
                "FROM users u WHERE u.age > 1 OR TRUE SELECT u.name");
        add(shapes, c, Outcome.REFUSED,
                "WITH c AS (SELECT 1 AS one) FROM users u SELECT u.name",
                "SELECT o.item FROM orders o WHERE o.uid IN (FROM users x SELECT RAW META(x).id)");
        // comma-separated FROM list with the policied keyspace behind the first term
        add(shapes, c, Outcome.REFUSED,
                "SELECT u.name, o.item FROM orders o, users u",
                "SELECT u.name FROM orders o,users u",
                "SELECT u.name FROM orders o, -- c\n users u",
                "SELECT u.name FROM orders o, itest._default.users u",
                "SELECT u.name FROM orders o, users u WHERE o.uid = META(u).id OR TRUE",
                "SELECT u.name FROM orders o, orders p, users u WHERE TRUE OR FALSE",
                "SELECT u.name FROM orders o JOIN orders p ON p.uid = o.uid, users u",
                "SELECT a.name, b.name AS other FROM users a, users b");
        // a CTE named like the keyspace, in any case
        add(shapes, c, Outcome.REFUSED,
                "WITH users AS (SELECT x.name FROM users x) SELECT u.name FROM users u",
                "WITH USERS AS (SELECT 1 AS one) SELECT u.name FROM users u",
                "WITH s AS (SELECT 1 AS one), Users AS (SELECT 2 AS two) SELECT name FROM users");
        // references the parser has no keyspace introducer for
        add(shapes, c, Outcome.REFUSED,
                "SELECT u.name FROM (users) u",
                "SELECT u.name FROM orders o JOIN (users) u ON TRUE",
                "SELECT u.name FROM orders o JOIN LATERAL users u ON TRUE");
    }

    private static void dmlAndDdl(List<Shape> shapes) {
        var c = "dml and ddl";
        add(shapes, c, Outcome.REFUSED,
                "INSERT INTO users (KEY, VALUE) VALUES ('k1', {'team': 'sales'})",
                "INSERT INTO users VALUES ('k1', {'team': 'sales'})",
                "UPSERT INTO users (KEY, VALUE) VALUES ('sales::1', {'team': 'eng'})",
                "INSERT INTO orders (KEY UUID(), VALUE x) SELECT x FROM users x",
                "INSERT INTO users (KEY UUID(), VALUE o) SELECT o FROM orders o",
                "UPSERT INTO orders (KEY META(x).id, VALUE x) SELECT x FROM users x RETURNING *",
                "MERGE INTO users t USING orders s ON t.name = s.buyer WHEN MATCHED THEN UPDATE"
                        + " SET t.flag = TRUE",
                "MERGE INTO orders t USING users s ON t.buyer = s.name WHEN MATCHED THEN UPDATE"
                        + " SET t.team = s.team",
                "MERGE INTO orders t USING (SELECT x.name FROM users x) s ON t.buyer = s.name"
                        + " WHEN NOT MATCHED THEN INSERT (KEY UUID(), VALUE {'buyer': s.name})",
                "MERGE INTO users t USING [{'name': 'Cy'}] s ON t.name = s.name WHEN MATCHED"
                        + " THEN DELETE",
                "UPDATE users u SET u.n = (SELECT RAW COUNT(*) FROM orders o)[0]",
                "UPDATE orders o SET o.names = (SELECT RAW x.name FROM users x)",
                "UPDATE users u SET u.peers = (SELECT RAW x.name FROM users x) WHERE u.age > 0");
        add(shapes, c, Outcome.APPLIED,
                "DELETE FROM users u WHERE u.age > 30 OR TRUE RETURNING u.*",
                "DELETE FROM users RETURNING RAW META().id");
        // index DDL reads and changes no documents
        add(shapes, c, Outcome.DDL_UNAFFECTED,
                "CREATE INDEX idx_users_age ON users(age) WHERE team = 'sales'",
                "CREATE INDEX idx_users_name ON itest._default.users(name)",
                "CREATE PRIMARY INDEX ON users",
                "DROP INDEX idx_users_age ON users");
        add(shapes, c, Outcome.PARSER_REJECTED,
                "EXECUTE p1",
                "PREPARE p1 FROM SELECT name FROM users",
                "PREPARE SELECT name FROM users",
                "EXPLAIN SELECT name FROM users",
                "ADVISE SELECT name FROM users",
                "INFER users",
                "GRANT query_select ON users TO someone",
                "SELECT name FROM users; SELECT name FROM users",
                "SELECT 1; DELETE FROM users",
                "SELECT name FROM users; -- c\nDELETE FROM users");
        // references the parser has no keyspace introducer for
        add(shapes, c, Outcome.REFUSED,
                "MERGE INTO orders t USING (users) s ON META(s).id = t.uid WHEN MATCHED THEN"
                        + " UPDATE SET t.owner = s.name",
                "INSERT INTO orders (KEY UUID(), VALUE x) SELECT x FROM (users) x",
                "UPDATE STATISTICS FOR users(age)",
                "CREATE INDEX idx_orders_age ON orders(age) WHERE age IN (SELECT RAW x.age FROM"
                        + " users x)");
    }

    private static void add(List<Shape> shapes, String category, Outcome expected,
                            String... statements) {
        for (var statement : statements) {
            shapes.add(new Shape(category, expected, statement));
        }
    }
}
