package com.bablsoft.accessflow.engine.couchbase;

import com.bablsoft.accessflow.core.api.InvalidSqlException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class CouchbaseFunctionsTest {

    private static final CouchbaseQueryParser PARSER =
            new CouchbaseQueryParser(TestMessages.keyEcho());

    private static boolean callsUserDefined(String sql) {
        var statement = PARSER.parseStatement(sql);
        return CouchbaseFunctions.callsUserDefined(statement.kind(), statement.tokens());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT lookup_ssn(o.uid) FROM orders o",
            "SELECT o.item FROM orders o WHERE lookup_ssn(o.uid) = 'x'",
            "SELECT o.item FROM orders o ORDER BY rank_of(o.uid)",
            "SELECT o.item FROM orders o LIMIT page_size()",
            "SELECT app.lookup(o.uid) FROM orders o",
            "SELECT itest.app.lookup(o.uid) FROM orders o",
            "SELECT app.upper(o.item) FROM orders o",
            "SELECT `lookup-ssn`(o.uid) FROM orders o",
            "SELECT `users`(1) FROM orders o",
            "SELECT UPPER(lookup_ssn(o.uid)) FROM orders o",
            "SELECT {\"v\": lookup_ssn(o.uid)} FROM orders o",
            "SELECT o.item FROM orders o WHERE o.uid IN (SELECT RAW pick(1))",
            "SELECT t.* FROM all_users() AS t",
            "UPDATE orders SET note = lookup_ssn(uid) WHERE item = 'a'",
            "UPDATE orders o SET o.note = 'x' WHERE allowed(o.uid)",
            "DELETE FROM orders WHERE stale(uid)",
            "INSERT INTO orders (KEY, VALUE) VALUES (new_key(), {\"a\": 1})",
            "INSERT INTO orders (KEY k, VALUE v) SELECT META(u).id AS k, copy_of(u) AS v FROM users u",
            "UPSERT INTO orders (KEY, VALUE) VALUES ('k', build_doc(1))",
            "MERGE INTO orders o USING users u ON KEY u.id WHEN MATCHED THEN UPDATE "
                    + "SET o.note = lookup_ssn(u.id)",
    })
    void aCallToANameTheLanguageDoesNotDefineIsUserDefined(String sql) {
        assertThat(callsUserDefined(sql)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT UPPER(o.item), LENGTH(o.item), TOSTRING(o.uid) FROM orders o",
            "SELECT upper(o.item), Object_Names(o), `LOWER`(o.item) FROM orders o",
            "SELECT COUNT(*) FILTER (WHERE o.total > 1) AS n FROM orders o",
            "SELECT o.item, ROW_NUMBER() OVER (PARTITION BY o.uid ORDER BY o.total) AS n "
                    + "FROM orders o",
            "SELECT NTH_VALUE(o.total, 2) FROM FIRST OVER (ORDER BY o.total) FROM orders o",
            "SELECT o.item FROM orders o WHERE o.uid IN (1, 2) AND NOT (o.total > 1)",
            "SELECT o.item FROM orders o WHERE o.uid IN (SELECT RAW u.id FROM users u)",
            "SELECT o.item FROM orders o USE INDEX (idx_orders USING GSI) WHERE o.total > 1",
            "SELECT o.item FROM orders o USE KEYS ('a', 'b')",
            "SELECT o.item FROM orders o JOIN users u USE HASH (BUILD) ON u.id = o.uid",
            "SELECT o.item FROM orders o JOIN users u ON KEYS (o.uid)",
            "SELECT CASE WHEN (o.total > 1) THEN (1) ELSE (0) END FROM orders o",
            "SELECT ARRAY (v.x) FOR v IN (o.lines) END, FIRST (v) FOR v IN o.lines END "
                    + "FROM orders o",
            "SELECT ANY v IN (o.lines) SATISFIES (v.x > 1) END FROM orders o",
            "WITH c AS (SELECT o.* FROM orders o) SELECT c.item FROM c",
            "SELECT d.item FROM (SELECT o.item FROM orders o) AS d",
            "SELECT REPLACE(o.item, 'a', 'b'), SELF(), FLATTEN_KEYS(o.lines) FROM orders o",
            "SELECT MOD(o.total, 2), POS(o.item, 'a'), IF_NAN(o.total, 0), INF() FROM orders o",
            "SELECT ANN_DISTANCE(o.vec, [1, 2], 'L2'), OBJECT_FILTER(o, 'a') FROM orders o",
            "SELECT o.item FROM orders o WHERE SEARCH(o, 'x') LIMIT (10) OFFSET (5)",
            "SELECT {\"a\": UPPER(o.item)} FROM orders o",
            "INSERT INTO orders (KEY, VALUE) VALUES ('k', {\"a\": 1})",
            "INSERT INTO orders o (KEY, VALUE) VALUES ('k', {\"a\": UUID()})",
            "INSERT INTO itest.app.orders (KEY k, VALUE v) SELECT META(u).id AS k, u AS v "
                    + "FROM users u",
            "UPSERT INTO orders (PRIMARY KEY, VALUE) VALUES ('k', {\"a\": 1})",
            "UPDATE orders SET note = (SELECT RAW u.name FROM users u)[0] WHERE item = 'a'",
            "DELETE FROM orders WHERE uid IN (1, 2) RETURNING (uid)",
            "MERGE INTO orders o USING users u ON KEY u.id WHEN NOT MATCHED THEN "
                    + "INSERT (KEY u.id, VALUE {\"a\": 1})",
            "CREATE INDEX idx ON orders(total, uid)",
            "CREATE INDEX idx ON itest.app.orders(my_fn(total))",
            "UPDATE STATISTICS FOR orders(total, uid)",
            "UPDATE STATISTICS FOR itest.app.orders(total)",
    })
    void aFunctionOfTheLanguageAndPlainSyntaxAreNotUserDefined(String sql) {
        assertThat(callsUserDefined(sql)).isFalse();
    }

    @Test
    void aBuiltInIsKnownWhateverItsCase() {
        assertThat(CouchbaseFunctions.builtIn("upper")).isTrue();
        assertThat(CouchbaseFunctions.builtIn("Object_Names")).isTrue();
        assertThat(CouchbaseFunctions.builtIn("ANN_DISTANCE")).isTrue();
        assertThat(CouchbaseFunctions.builtIn("is_array")).isTrue();
        assertThat(CouchbaseFunctions.builtIn("lookup_ssn")).isFalse();
        assertThat(CouchbaseFunctions.builtIn("")).isFalse();
    }

    /**
     * Every statement the two shape corpora hold is ordinary SQL++: reading one of them as a call
     * to a user-defined function would refuse it for every user with a scoped grant or a policy.
     */
    @Test
    void noStatementOfTheShapeCorporaIsTakenForACallToAUserDefinedFunction() {
        var flagged = new ArrayList<String>();
        Stream.concat(
                CouchbaseRowSecurityShapeCorpusTest.corpus().stream()
                        .map(CouchbaseRowSecurityShapeCorpusTest.Shape::sql),
                CouchbaseMaskShapeCorpusTest.corpus().stream()
                        .map(CouchbaseMaskShapeCorpusTest.Shape::sql))
                .distinct()
                .forEach(sql -> {
                    try {
                        if (callsUserDefined(sql)) {
                            flagged.add(sql);
                        }
                    } catch (InvalidSqlException ex) {
                        // a shape the parser refuses is never read for functions
                    }
                });

        assertThat(flagged).isEmpty();
    }
}
