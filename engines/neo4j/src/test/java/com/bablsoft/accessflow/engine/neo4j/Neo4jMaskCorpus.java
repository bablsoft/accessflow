package com.bablsoft.accessflow.engine.neo4j;

import com.bablsoft.accessflow.engine.neo4j.CypherMaskAnalyzer.Level;

import java.util.ArrayList;
import java.util.List;

/**
 * Statements that read the masked property {@code User.ssn}, each with what every returned column
 * must come back as. The unit test checks the statement analysis against it; the integration test
 * runs the same statements on a server and looks for the stored values in what comes back.
 */
final class Neo4jMaskCorpus {

    /** What a returned column shows of the masked property. */
    enum Outcome {
        /** Exactly what the statement returns without a mask. */
        UNTOUCHED(Level.NONE),
        /** A node, relationship, path or map, masked by its own labels and keys. */
        BY_VALUE(Level.NONE),
        /** The property itself: every scalar under the policy's strategy. */
        STRATEGY(Level.BARE),
        /** Computed from the property: every scalar is {@code ***}. */
        HIDDEN(Level.COMPUTED),
        /** The whole cell is {@code ***}. */
        WHOLE(Level.OPAQUE);

        private final Level level;

        Outcome(Level level) {
            this.level = level;
        }

        Level level() {
            return level;
        }
    }

    /**
     * @param cypher     the submitted statement
     * @param keys       the names the server gives the returned columns
     * @param outcomes   one per column
     * @param serverRuns whether the pinned server runs it (no plugin function, no Cypher 25 clause)
     */
    record Case(String cypher, List<String> keys, List<Outcome> outcomes, boolean serverRuns) {

        @Override
        public String toString() {
            return cypher;
        }
    }

    private static final Outcome U = Outcome.UNTOUCHED;
    private static final Outcome V = Outcome.BY_VALUE;
    private static final Outcome S = Outcome.STRATEGY;
    private static final Outcome H = Outcome.HIDDEN;
    private static final Outcome W = Outcome.WHOLE;

    private Neo4jMaskCorpus() {
    }

    static List<Case> cases() {
        var cases = new ArrayList<Case>();
        returnedAsItself(cases);
        underAnotherName(cases);
        computed(cases);
        wholeEntitiesAndMaps(cases);
        computedKeys(cases);
        subqueriesAndUnions(cases);
        notReturned(cases);
        notLinedUp(cases);
        spelledAwkwardly(cases);
        notRunByTheServer(cases);
        return cases;
    }

    private static void returnedAsItself(List<Case> cases) {
        one(cases, "MATCH (u:User) RETURN u.ssn", "u.ssn", S);
        one(cases, "MATCH (u:User) RETURN u.`ssn`", "u.`ssn`", S);
        one(cases, "MATCH (u:User) RETURN u['ssn']", "u['ssn']", S);
        one(cases, "MATCH (u:User) RETURN (u.ssn)", "(u.ssn)", S);
        one(cases, "MATCH (u:User) RETURN DISTINCT u.ssn", "u.ssn", S);
        add(cases, "MATCH (u:User) RETURN u.name, u.ssn", List.of("u.name", "u.ssn"), List.of(U, S));
        add(cases, "MATCH (u:User) RETURN u.name AS n, u.ssn ORDER BY n SKIP 0 LIMIT 5",
                List.of("n", "u.ssn"), List.of(U, S));
    }

    private static void underAnotherName(List<Case> cases) {
        one(cases, "MATCH (u:User) RETURN u.ssn AS x", "x", S);
        // The strategy of ssn, never a looser one configured for the new name.
        one(cases, "MATCH (u:User) RETURN u.ssn AS name", "name", S);
        one(cases, "MATCH (u:User) RETURN u.ssn AS x ORDER BY x LIMIT 5", "x", S);
        one(cases, "MATCH (u:User) RETURN u['ssn'] AS x", "x", S);
        one(cases, "MATCH (u:User) WITH u.ssn AS s RETURN s", "s", S);
        one(cases, "MATCH (u:User) WITH u.ssn AS s WITH s AS t RETURN t AS z", "z", S);
        one(cases, "MATCH (u:User) WITH u AS v RETURN v.ssn AS x", "x", S);
        one(cases, "MATCH (u:User) WITH properties(u) AS p RETURN p.ssn AS x", "x", S);
        one(cases, "MATCH (u:User) WITH u.ssn AS s RETURN *", "s", S);
        add(cases, "MATCH (u:User) WITH u, u.ssn AS s RETURN *", List.of("s", "u"), List.of(S, V));
        add(cases, "MATCH (u:User) RETURN u.ssn AS x, u.name AS n", List.of("x", "n"), List.of(S, U));
    }

    private static void computed(List<Case> cases) {
        one(cases, "MATCH (u:User) RETURN toUpper(u.ssn)", "toUpper(u.ssn)", H);
        one(cases, "MATCH (u:User) RETURN toUpper(u.ssn) AS x", "x", H);
        one(cases, "MATCH (u:User) RETURN u.ssn + '' AS x", "x", H);
        one(cases, "MATCH (u:User) RETURN reverse(u.ssn) AS x", "x", H);
        one(cases, "MATCH (u:User) RETURN substring(u.ssn, 0, 6) AS x", "x", H);
        one(cases, "MATCH (u:User) RETURN left(u.ssn, 6) AS x", "x", H);
        one(cases, "MATCH (u:User) RETURN toString(u.ssn) AS x", "x", H);
        one(cases, "MATCH (u:User) RETURN toInteger(replace(u.ssn, '-', '')) AS x", "x", H);
        one(cases, "MATCH (u:User) RETURN split(u.ssn, '-') AS x", "x", H);
        one(cases, "MATCH (u:User) RETURN size(u.ssn) AS x", "x", H);
        one(cases, "MATCH (u:User) RETURN collect(u.ssn)", "collect(u.ssn)", H);
        one(cases, "MATCH (u:User) RETURN collect(u.ssn) AS x", "x", H);
        one(cases, "MATCH (u:User) RETURN count(u.ssn) AS x", "x", H);
        one(cases, "MATCH (u:User) RETURN min(u.ssn) AS x", "x", H);
        one(cases, "MATCH (u:User) RETURN max(u.ssn) AS x", "x", H);
        one(cases, "MATCH (u:User) RETURN [u.ssn] AS x", "x", H);
        one(cases, "MATCH (u:User) RETURN {x: u.ssn} AS m", "m", H);
        one(cases, "MATCH (u:User) RETURN {a: u.name, b: [u.ssn]} AS m", "m", H);
        one(cases, "MATCH (u:User) RETURN u{x: u.ssn} AS m", "m", H);
        one(cases, "MATCH (u:User) RETURN u{.name, x: u.ssn}", "u", H);
        one(cases, "MATCH (u:User) RETURN properties(u).ssn AS x", "x", H);
        one(cases, "MATCH (u:User) RETURN properties(u)['ssn'] AS x", "x", H);
        one(cases, "MATCH (u:User) RETURN u{.*}.ssn AS x", "x", H);
        one(cases, "MATCH (u:User) WITH u.ssn AS s RETURN toUpper(s)", "toUpper(s)", H);
        one(cases, "MATCH (u:User) WITH u.ssn AS s RETURN toUpper(s) AS x", "x", H);
        one(cases, "MATCH (u:User) UNWIND [u.ssn] AS v RETURN v", "v", H);
        one(cases, "MATCH (u:User) WITH collect(u.ssn) AS xs UNWIND xs AS v RETURN v", "v", H);
        one(cases, "MATCH (u:User) WITH collect(u.ssn) AS xs RETURN xs[0] AS x", "x", H);
        one(cases, "MATCH (u:User) WITH collect(u) AS us RETURN us[0].ssn AS x", "x", H);
        one(cases, "MATCH (u:User) RETURN reduce(acc = '', x IN collect(u.ssn) | acc + x) AS x", "x", H);
        one(cases, "MATCH (o:Order) RETURN [(o)<-[:PLACED]-(m:User) | m.ssn] AS x", "x", H);
        one(cases, "MATCH (u:User) RETURN CASE WHEN u.id = 1 THEN u.ssn ELSE 'none' END AS x", "x", H);
        // A test of the value says something about it, like every other expression over it.
        one(cases, "MATCH (u:User) RETURN CASE WHEN u.ssn STARTS WITH '123' THEN 'a' ELSE 'b' END AS x",
                "x", H);
        one(cases, "MATCH (u:User) RETURN u.ssn IS NOT NULL AS x", "x", H);
        one(cases, "MATCH (u:User) RETURN u.ssn = '123-45-6789' AS x", "x", H);
        add(cases, "MATCH (u:User) RETURN u.name STARTS WITH 'A' AS a, u.ssn STARTS WITH '1' AS b",
                List.of("a", "b"), List.of(U, H));
        one(cases, "MATCH (u:User) RETURN COLLECT { MATCH (m:User) RETURN m.ssn } AS x", "x", H);
        one(cases, "MATCH (u:User) RETURN COUNT { MATCH (m:User) WHERE m.ssn = u.ssn } AS x", "x", H);
        one(cases, "MATCH (u:User) RETURN EXISTS { MATCH (m:User) WHERE m.ssn STARTS WITH '9' } AS x",
                "x", H);
    }

    private static void wholeEntitiesAndMaps(List<Case> cases) {
        one(cases, "MATCH (u:User) RETURN u", "u", V);
        one(cases, "MATCH (u:User) RETURN properties(u)", "properties(u)", V);
        one(cases, "MATCH (u:User) RETURN properties(u) AS p", "p", V);
        one(cases, "MATCH (u:User) RETURN u{.*} AS m", "m", V);
        one(cases, "MATCH (u:User) RETURN u{.ssn}", "u", V);
        one(cases, "MATCH (u:User) RETURN u{.ssn, .name} AS m", "m", V);
        one(cases, "MATCH (u:User) RETURN collect(properties(u)) AS ps", "ps", V);
        one(cases, "MATCH (u:User) RETURN collect(u{.ssn}) AS xs", "xs", V);
        one(cases, "MATCH (o:Order) RETURN [(o)<-[:PLACED]-(m:User) | m] AS ms", "ms", V);
        one(cases, "MATCH (o:Order) RETURN [(o)<-[:PLACED]-(m:User) | m{.*}] AS ms", "ms", V);
        one(cases, "MATCH (u:User) WITH collect(u) AS us RETURN us[0] AS n", "n", V);
        add(cases, "MATCH (u:User) RETURN collect(u) AS us, head(collect(u)) AS first",
                List.of("us", "first"), List.of(V, V));
        add(cases, "MATCH p = (a:User)-[r:KNOWS]->(b:User) "
                        + "RETURN p, r, a, nodes(p) AS ns, relationships(p) AS rs",
                List.of("p", "r", "a", "ns", "rs"), List.of(V, V, V, V, V));
        add(cases, "MATCH (a:User)-[r:KNOWS]->(b:User) RETURN startNode(r) AS s, endNode(r) AS e",
                List.of("s", "e"), List.of(V, V));
        // The name alone is masked, as it was before the statement was read.
        one(cases, "MATCH (u:User) RETURN u.name AS ssn", "ssn", V);
    }

    private static void computedKeys(List<Case> cases) {
        one(cases, "MATCH (u:User) WITH u, 'ssn' AS k RETURN u[k] AS x", "x", H);
        one(cases, "MATCH (u:User) RETURN u['ss' + 'n'] AS x", "x", H);
        one(cases, "MATCH (u:User) RETURN u[toLower('SSN')] AS x", "x", H);
        one(cases, "MATCH (u:User) RETURN [k IN keys(u) | u[k]] AS x", "x", H);
        one(cases, "MATCH (u:User) WITH properties(u) AS p RETURN [k IN keys(p) | p[k]] AS x", "x", H);
        add(cases, "MATCH (u:User) UNWIND keys(u) AS k RETURN k, u[k] AS v", List.of("k", "v"),
                List.of(U, H));
        one(cases, "MATCH (u:User) RETURN u['name'] AS x", "x", U);
    }

    private static void subqueriesAndUnions(List<Case> cases) {
        one(cases, "MATCH (u:User) CALL { WITH u RETURN u.ssn AS s } RETURN s", "s", S);
        one(cases, "CALL { MATCH (u:User) RETURN u.ssn AS s } RETURN s AS x", "x", S);
        one(cases, "CALL { MATCH (u:User) RETURN collect(u.ssn) AS xs } RETURN xs", "xs", H);
        one(cases, "MATCH (u:User) CALL { WITH u RETURN toUpper(u.ssn) AS s } RETURN s", "s", H);
        // One name for both branches: the branch that reads the property decides for the column.
        one(cases, "MATCH (u:User) RETURN u.name AS v UNION MATCH (u:User) RETURN u.ssn AS v", "v", S);
        one(cases, "MATCH (u:User) RETURN u.name AS v UNION ALL MATCH (u:User) RETURN toUpper(u.ssn) AS v",
                "v", H);
        one(cases, "MATCH (u:User) RETURN u.ssn UNION MATCH (u:User) RETURN u.ssn", "u.ssn", S);
    }

    private static void notReturned(List<Case> cases) {
        one(cases, "MATCH (u:User) WHERE u.ssn STARTS WITH '123' RETURN u.name", "u.name", U);
        one(cases, "MATCH (u:User) RETURN u.name ORDER BY u.ssn", "u.name", U);
        one(cases, "MATCH (u:User) WITH u ORDER BY u.ssn RETURN u.name AS n", "n", U);
        one(cases, "MATCH (u:User) WITH u.ssn AS s, u.name AS n WHERE s STARTS WITH '1' RETURN n", "n", U);
        one(cases, "MATCH (u:User) WITH u.ssn AS s, count(*) AS c RETURN c", "c", U);
        one(cases, "MATCH (u:User) RETURN count(*) AS c", "c", U);
        one(cases, "MATCH (u:User) RETURN count(u) AS c", "c", U);
        one(cases, "MATCH (u:User) RETURN keys(u) AS ks", "ks", U);
        one(cases, "MATCH (u:User) WITH u.name AS s RETURN s", "s", U);
        add(cases, "MATCH (u:User) RETURN labels(u) AS ls, size(keys(u)) AS n", List.of("ls", "n"),
                List.of(U, U));
        add(cases, "MATCH (u:User) RETURN u.name AS name, [u.name, u.id] AS pair, {n: u.name} AS m, "
                        + "u.tags[0] AS t",
                List.of("name", "pair", "m", "t"), List.of(U, U, U, U));
        one(cases, "MATCH (u:User) RETURN [x IN [u.name] | toUpper(x)] AS up", "up", U);
        one(cases, "MATCH (u:User) RETURN DISTINCT [u.name] AS names", "names", U);
        one(cases, "MATCH (u:User) RETURN collect(u.name)[0..1] AS firsts", "firsts", U);
        one(cases, "UNWIND [1, 2] AS i RETURN i", "i", U);
        add(cases, "MATCH (o:Order) RETURN o.ref, o", List.of("o.ref", "o"), List.of(U, U));
        one(cases, "CALL db.labels()", "label", U);
    }

    private static void notLinedUp(List<Case> cases) {
        // An expression without an alias next to a star: its place in the result is not known.
        add(cases, "MATCH (u:User) RETURN *, toUpper(u.ssn)", List.of("u", "toUpper(u.ssn)"),
                List.of(W, W));
    }

    /** Comments, quoted names, keywords used as names and nesting must not lose the value. */
    private static void spelledAwkwardly(List<Case> cases) {
        one(cases, "MATCH (u:User) RETURN u./* c */ssn AS x", "x", S);
        one(cases, "MATCH (u:User) RETURN u . ssn /* c */ AS x // tail", "x", S);
        one(cases, "MATCH (u:User) WITH u.ssn AS `my s` RETURN `my s` AS x", "x", S);
        one(cases, "MATCH (u:User) WITH u.ssn AS `my s` RETURN `my s`", "my s", S);
        one(cases, "MATCH (u:User) WITH u AS `in` RETURN `in`['ssn'] AS x", "x", S);
        one(cases, "MATCH (u:User) WITH u AS `with` RETURN `with`.ssn AS x", "x", S);
        one(cases, "MATCH (u:User) WITH u.ssn AS `return` RETURN `return` AS x", "x", S);
        add(cases, "MATCH (u:User) RETURN u.ssn AS x, u.ssn AS y", List.of("x", "y"), List.of(S, S));
        add(cases, "MATCH (u:User) RETURN elementId(u) AS id, u.ssn", List.of("id", "u.ssn"),
                List.of(U, S));
        one(cases, "MATCH (u:User) RETURN u.ssn STARTS WITH '1'", "u.ssn STARTS WITH '1'", H);
        one(cases, "MATCH (u:User) RETURN [x IN [u] | x.ssn] AS x", "x", H);
        one(cases, "MATCH (u:User) RETURN any(x IN [u.ssn] WHERE x STARTS WITH '1') AS x", "x", H);
        one(cases, "MATCH (u:User) RETURN split(u.ssn, '-')[0] AS x", "x", H);
        one(cases, "MATCH (u:User) RETURN split(u.ssn, '-')[0..2] AS x", "x", H);
        one(cases, "MATCH (u:User) RETURN [u.ssn][0] AS x", "x", H);
        one(cases, "MATCH (u:User) WITH {a: u} AS m RETURN m.a.ssn AS x", "x", H);
        one(cases, "MATCH (u:User) WITH collect(u) AS us UNWIND us AS x RETURN x.ssn AS s", "s", S);
        one(cases, "MATCH (u:User) WITH u ORDER BY u.id RETURN collect(u.ssn)[0] AS x", "x", H);
        one(cases, "MATCH (u:User) RETURN reduce(s = '', k IN keys(u) | "
                + "s + coalesce(toStringOrNull(u[k]), '')) AS x", "x", H);
        one(cases, "MATCH (u:User) WITH u, 'ssn' AS k RETURN u[k]", "u[k]", H);
        one(cases, "MATCH (u:User) CALL (u) { RETURN u.ssn AS s } RETURN s", "s", S);
        one(cases, "MATCH (u:User) CALL (u) { RETURN [u.ssn] AS s } RETURN s[0] AS x", "x", H);
        one(cases, "OPTIONAL MATCH (u:User) WHERE u.id = 1 RETURN coalesce(u.ssn, 'none') AS x", "x", H);
        one(cases, "MATCH (u:User) RETURN u{.name, friends: [(u)-[:KNOWS]->(f:User) | f{.ssn}]} AS m",
                "m", V);
        one(cases, "MATCH (u:User) RETURN u{.name, friends: [(u)-[:KNOWS]->(f:User) | f.ssn]} AS m",
                "m", H);
        one(cases, "MATCH (u:User) RETURN {user: u, list: [u, u]} AS m", "m", V);
        one(cases, "MATCH (u:User) WITH u.ssn AS s RETURN {v: s} AS m", "m", H);
        one(cases, "MATCH (u:User) WITH u.ssn AS s WITH [s] AS l UNWIND l AS e RETURN e", "e", H);
        one(cases, "MATCH (u:User) RETURN u.name AS n ORDER BY u.ssn DESC LIMIT 1", "n", U);
    }

    private static void notRunByTheServer(List<Case> cases) {
        offline(cases, "MATCH (u:User) RETURN exists(u.ssn) AS x", List.of("x"), List.of(H));
        // A function that does not ship with the server may read anything it is handed.
        offline(cases, "MATCH (u:User) RETURN apoc.convert.toJson(u) AS j", List.of("j"), List.of(W));
        offline(cases, "MATCH (u:User) RETURN apoc.convert.toJson(u)", List.of("apoc.convert.toJson(u)"),
                List.of(W));
        offline(cases, "MATCH (u:User) RETURN u.name AS n, apoc.map.values(properties(u), ['ssn']) AS v",
                List.of("n", "v"), List.of(U, W));
        offline(cases, "MATCH (u:User) WITH apoc.convert.toJson(u) AS j RETURN size(j) AS n",
                List.of("n"), List.of(W));
        // A variable spelled like a keyword is still subscripted.
        offline(cases, "MATCH (in:User) UNWIND keys(in) AS k RETURN in[k] AS x", List.of("x"),
                List.of(H));
        // A Cypher 25 clause binds a name without AS, so nothing in the result can be told apart.
        offline(cases, "MATCH (u:User) LET s = u.ssn RETURN s, u.name AS n", List.of("s", "n"),
                List.of(W, W));
        offline(cases, "MATCH (u:User) LET n = u.name RETURN n", List.of("n"), List.of(U));
        // RETURN after a word that may be a variable: the returned items cannot be placed.
        offline(cases, "MATCH (u:User) WITH u, true AS limit WHERE limit RETURN u.name AS n, u.ssn",
                List.of("n", "u.ssn"), List.of(W, W));
        offline(cases, "MATCH (u:User) WITH u, true AS limit WHERE limit RETURN u.name AS n",
                List.of("n"), List.of(U));
    }

    private static void one(List<Case> cases, String cypher, String key, Outcome outcome) {
        add(cases, cypher, List.of(key), List.of(outcome));
    }

    private static void add(List<Case> cases, String cypher, List<String> keys, List<Outcome> outcomes) {
        cases.add(new Case(cypher, keys, outcomes, true));
    }

    private static void offline(List<Case> cases, String cypher, List<String> keys,
                                List<Outcome> outcomes) {
        cases.add(new Case(cypher, keys, outcomes, false));
    }
}
