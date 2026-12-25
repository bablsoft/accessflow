package com.bablsoft.accessflow.engine.neo4j;

import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Statement shapes that can reach a node of a policied label, shared by the unit and the live
 * row-security corpus tests. The policy is {@code User.tenant = 'acme'} unless a shape names another
 * label; the graph the statements are written against is the one the live test seeds ({@code User},
 * {@code Admin}, {@code Order} and {@code Team} nodes joined by {@code PLACED}, {@code KNOWS} and
 * {@code MEMBER_OF}).
 */
final class Neo4jRowSecurityShapeCorpus {

    static final UUID POLICY = UUID.fromString("0f1e2d3c-4b5a-4978-8695-a4b3c2d1e0f9");
    static final String POLICY_LABEL = "User";
    static final String POLICY_PROPERTY = "tenant";
    static final String VISIBLE_TENANT = "acme";

    /** What the engine does with a statement when the policy applies. */
    enum Outcome {
        /** The parser throws {@link InvalidSqlException}. */
        REJECTED,
        /** The applier throws {@link UnrewritableRowSecurityException}. */
        REFUSED,
        /** The applier reports the policy as applied. */
        FILTERED,
        /** The statement comes back with no policy applied and no refusal. */
        UNFILTERED
    }

    enum Trait {
        /** Cypher 25 syntax, which the pinned server does not parse. */
        CYPHER_25,
        /** No EXPLAIN of it on the pinned server: a missing procedure, a second statement, a PROFILE. */
        NOT_PLANNABLE,
        /** The result depends on more than the visible nodes, so two runs need not agree. */
        NOT_COMPARABLE
    }

    /**
     * @param name        what the shape exercises
     * @param cypher      the statement as submitted
     * @param expected    what the engine does with it today
     * @param policyLabel the label, or relationship type, the policy is on
     * @param names       identifiers spelled like a clause keyword, lowercased
     * @param traits      what the live test has to know before running it
     */
    record Shape(String name, String cypher, Outcome expected, String policyLabel, Set<String> names,
                 Set<Trait> traits) {

        Shape named(String... identifiers) {
            return new Shape(name, cypher, expected, policyLabel, Set.of(identifiers), traits);
        }

        Shape policyOn(String label) {
            return new Shape(name, cypher, expected, label, names, traits);
        }

        Shape with(Trait first, Trait... rest) {
            return new Shape(name, cypher, expected, policyLabel, names, EnumSet.of(first, rest));
        }

        boolean is(Trait trait) {
            return traits.contains(trait);
        }

        RowSecurityDirective directive() {
            return new RowSecurityDirective(POLICY, policyLabel, POLICY_PROPERTY,
                    RowSecurityOperator.EQUALS, List.of(VISIBLE_TENANT));
        }

        @Override
        public String toString() {
            return name;
        }
    }

    /** The outcome of the parse-then-apply sequence the executor runs, and what it produced. */
    record Evaluation(Outcome outcome, CypherStatement statement,
                      Neo4jRowSecurityApplier.Applied applied, String refusal) {
    }

    private static final CypherQueryParser PARSER = new CypherQueryParser(TestMessages.keyEcho());
    private static final Neo4jRowSecurityApplier APPLIER =
            new Neo4jRowSecurityApplier(TestMessages.keyEcho());

    /** What the executor learns from the server: which names of the seeded graph are relationship types. */
    private static final Set<String> RELATIONSHIP_TYPES = Set.of("placed", "knows", "member_of");

    private static final String ESCAPE = "\\" + "u";
    private static final String NO_BREAK_SPACE = Character.toString(0x00A0);
    private static final String EM_SPACE = Character.toString(0x2003);
    private static final String IDEOGRAPHIC_SPACE = Character.toString(0x3000);
    private static final String LINE_SEPARATOR = Character.toString(0x2028);
    private static final String PARAGRAPH_SEPARATOR = Character.toString(0x2029);
    private static final String NEXT_LINE = Character.toString(0x0085);
    private static final String VERTICAL_TAB = Character.toString(0x000B);
    private static final String FORM_FEED = Character.toString(0x000C);
    private static final String ZERO_WIDTH_JOINER = Character.toString(0x200D);
    private static final String ZERO_WIDTH_SPACE = Character.toString(0x200B);
    private static final String BYTE_ORDER_MARK = Character.toString(0xFEFF);
    private static final String SOFT_HYPHEN = Character.toString(0x00AD);
    private static final String U_UMLAUT = Character.toString(0x00FC);
    private static final String DOTTED_CAPITAL_I = Character.toString(0x0130);
    private static final String MINUS_SIGN = Character.toString(0x2212);
    private static final String FULLWIDTH_USER = Character.toString(0xFF35) + Character.toString(0xFF53)
            + Character.toString(0xFF45) + Character.toString(0xFF52);

    private Neo4jRowSecurityShapeCorpus() {
    }

    /** Runs what {@link Neo4jQueryExecutor#execute} runs before it contacts the server. */
    static Evaluation evaluate(Shape shape) {
        CypherStatement statement;
        try {
            statement = PARSER.parseStatement(shape.cypher());
        } catch (InvalidSqlException ex) {
            return new Evaluation(Outcome.REJECTED, null, null, ex.getMessage());
        }
        try {
            var applied = APPLIER.apply(statement, List.of(shape.directive()), () -> RELATIONSHIP_TYPES);
            var outcome = applied.appliedPolicyIds().contains(POLICY) ? Outcome.FILTERED : Outcome.UNFILTERED;
            return new Evaluation(outcome, statement, applied, null);
        } catch (UnrewritableRowSecurityException ex) {
            return new Evaluation(Outcome.REFUSED, statement, null, ex.getMessage());
        }
    }

    private static Shape shape(String name, String cypher, Outcome expected) {
        return new Shape(name, cypher, expected, POLICY_LABEL, Set.of(), Set.of());
    }

    private static Shape filtered(String name, String cypher) {
        return shape(name, cypher, Outcome.FILTERED);
    }

    private static Shape refused(String name, String cypher) {
        return shape(name, cypher, Outcome.REFUSED);
    }

    private static Shape rejected(String name, String cypher) {
        return shape(name, cypher, Outcome.REJECTED);
    }

    private static Shape unfiltered(String name, String cypher) {
        return shape(name, cypher, Outcome.UNFILTERED);
    }

    /** Every shape that has to end rejected, refused or provably filtered. */
    static List<Shape> corpus() {
        var shapes = new ArrayList<Shape>();
        shapes.addAll(singleMatch());
        shapes.addAll(labelSpellings());
        shapes.addAll(clauseSequences());
        shapes.addAll(cypher25());
        shapes.addAll(unnamedReach());
        shapes.addAll(writes());
        shapes.addAll(whitespaceAndComments());
        shapes.addAll(literalsAndIdentifiers());
        shapes.addAll(clausesAndOperandsSpelledAlike());
        shapes.addAll(functions());
        shapes.addAll(resultsAndCounts());
        return List.copyOf(shapes);
    }

    private static List<Shape> singleMatch() {
        return List.of(
                filtered("match.bare", "MATCH (u:User) RETURN u.name AS name"),
                filtered("match.whole-node", "MATCH (u:User) RETURN u"),
                filtered("match.where", "MATCH (u:User) WHERE u.active RETURN u.name AS name"),
                filtered("match.where-or",
                        "MATCH (u:User) WHERE u.active OR u.age > 40 RETURN u.name AS name"),
                filtered("match.where-or-other-tenant",
                        "MATCH (u:User) WHERE u.tenant = 'acme' OR u.tenant = 'globex' RETURN u.name AS name"),
                filtered("match.where-xor",
                        "MATCH (u:User) WHERE u.active XOR u.age > 40 RETURN u.name AS name"),
                filtered("match.where-and-not",
                        "MATCH (u:User) WHERE NOT u.active AND NOT u.age < 18 OR NOT false RETURN u.name AS name"),
                filtered("match.where-in",
                        "MATCH (u:User) WHERE u.id IN [1, 2, 9001] OR u.name IN ['GLOBEX-dan']"
                                + " RETURN u.name AS name"),
                filtered("match.where-string-operators",
                        "MATCH (u:User) WHERE u.name STARTS WITH 'GLOBEX' OR u.email ENDS WITH '.test'"
                                + " OR u.name CONTAINS 'a' RETURN u.name AS name"),
                filtered("match.where-regex",
                        "MATCH (u:User) WHERE u.name =~ '(?i)globex.*' OR u.name =~ '.*' RETURN u.name AS name"),
                filtered("match.where-is-null",
                        "MATCH (u:User) WHERE u.missing IS NULL OR u.name IS NOT NULL RETURN u.name AS name"),
                filtered("match.where-type-predicate",
                        "MATCH (u:User) WHERE u.name IS :: STRING OR u.id IS NOT :: INTEGER RETURN u.name AS name"),
                filtered("match.where-case",
                        "MATCH (u:User) WHERE CASE WHEN u.age > 40 THEN true ELSE u.active END"
                                + " OR u.tenant = 'globex' RETURN u.name AS name"),
                filtered("match.where-simple-case",
                        "MATCH (u:User) WHERE CASE u.tenant WHEN 'globex' THEN true ELSE false END OR true"
                                + " RETURN u.name AS name"),
                filtered("match.where-list-comprehension",
                        "MATCH (u:User) WHERE size([x IN [1, 2, 9001] WHERE x = u.id | x]) = 1 OR u.age > 0"
                                + " RETURN u.name AS name"),
                filtered("match.where-list-predicate",
                        "MATCH (u:User) WHERE any(x IN [1, 9001] WHERE x = u.id)"
                                + " OR none(x IN [1] WHERE x = u.id) RETURN u.name AS name"),
                filtered("match.where-reduce",
                        "MATCH (u:User) WHERE reduce(s = 0, x IN [1, 2] | s + x) > u.id OR true"
                                + " RETURN u.name AS name"),
                filtered("match.where-pattern-comprehension",
                        "MATCH (u:User) WHERE size([(u)-[:PLACED]->(o:Order) | o.ref]) >= 0"
                                + " OR u.tenant = 'globex' RETURN u.name AS name"),
                filtered("match.where-exists-match",
                        "MATCH (u:User) WHERE EXISTS { MATCH (u)-[:PLACED]->(o:Order) WHERE o.total > 5 OR true }"
                                + " OR u.tenant = 'globex' RETURN u.name AS name"),
                filtered("match.where-exists-pattern",
                        "MATCH (u:User) WHERE EXISTS { (u)-[:KNOWS]->(f:User) } RETURN u.name AS name"),
                filtered("match.where-exists-pattern-where",
                        "MATCH (u:User) WHERE EXISTS { (u)-[:KNOWS]->(f:User) WHERE f.tenant = 'globex'"
                                + " OR f.active } RETURN u.name AS name"),
                filtered("match.where-count",
                        "MATCH (u:User) WHERE COUNT { (u)-[:KNOWS]->(f:User) WHERE f.active OR f.age > 0 } > 0"
                                + " OR u.age < 0 RETURN u.name AS name"),
                filtered("match.return-count",
                        "MATCH (u:User) RETURN u.name AS name, COUNT { (u)-[:KNOWS]->(f:User) } AS friends"),
                filtered("match.return-collect",
                        "MATCH (u:User) RETURN u.name AS name,"
                                + " COLLECT { MATCH (u)-[:KNOWS]->(f:User) RETURN f.name ORDER BY f.name } AS friends"),
                filtered("match.inline-where",
                        "MATCH (u:User WHERE u.age > 18 OR u.tenant = 'globex') RETURN u.name AS name"),
                filtered("match.inline-where-and-where",
                        "MATCH (u:User WHERE u.active OR true) WHERE u.age > 0 OR u.tenant = 'globex'"
                                + " RETURN u.name AS name"),
                filtered("match.property-map", "MATCH (u:User {tenant: 'globex'}) RETURN u.name AS name"),
                filtered("match.property-map-and-where",
                        "MATCH (u:User {active: true}) WHERE u.age > 100 OR u.age < 100 RETURN u.name AS name"),
                filtered("match.where-other-label-test",
                        "MATCH (u:User) WHERE u:Admin OR u.active RETURN u.name AS name"),
                filtered("match.hint",
                        "MATCH (u:User) USING SCAN u:User WHERE u.age > 0 OR true RETURN u.name AS name"),
                filtered("match.aggregate",
                        "MATCH (u:User) RETURN count(u) AS users, max(u.id) AS highest, sum(u.age) AS ages"),
                filtered("match.group-by", "MATCH (u:User) RETURN u.tenant AS tenant, count(*) AS users"),
                filtered("match.distinct", "MATCH (u:User) RETURN DISTINCT u.tenant AS tenant"),
                filtered("match.map-projection", "MATCH (u:User) RETURN u {.name, .tenant, .email} AS m"),
                filtered("match.properties",
                        "MATCH (u:User) RETURN properties(u) AS properties, labels(u) AS labels"),
                filtered("match.order-skip-limit",
                        "MATCH (u:User) RETURN u.name AS name ORDER BY name DESC SKIP 1 LIMIT 2"),
                filtered("match.order-offset-limit",
                        "MATCH (u:User) RETURN u.name AS name ORDER BY name OFFSET 1 LIMIT 2"));
    }

    private static List<Shape> labelSpellings() {
        return List.of(
                filtered("label.is", "MATCH (u IS User) WHERE u.active OR NOT u.active RETURN u.name AS name"),
                filtered("label.user-admin", "MATCH (u:User:Admin) RETURN u.name AS name"),
                filtered("label.admin-user", "MATCH (u:Admin:User) RETURN u.name AS name"),
                filtered("label.user-or-admin", "MATCH (u:User|Admin) RETURN u.name AS name"),
                filtered("label.admin-or-user",
                        "MATCH (u:Admin|User) WHERE u.age > 0 OR true RETURN u.name AS name"),
                filtered("label.user-and-admin", "MATCH (u:User&Admin) RETURN u.name AS name"),
                filtered("label.admin-and-user", "MATCH (u:Admin&User) RETURN u.name AS name"),
                filtered("label.is-and", "MATCH (u IS User&Admin) RETURN u.name AS name"),
                filtered("label.is-or", "MATCH (u IS Admin|User) RETURN u.name AS name"),
                filtered("label.user-or-other-label", "MATCH (n:User|Order) RETURN coalesce(n.name, n.ref) AS name")
                        .with(Trait.NOT_COMPARABLE),
                filtered("label.backticked", "MATCH (u:`User`) RETURN u.name AS name"),
                filtered("label.backticked-chain", "MATCH (u:`Admin`:`User`) RETURN u.name AS name"),
                rejected("label.negation", "MATCH (u:!Order) RETURN u.name AS name"),
                rejected("label.or-negation", "MATCH (u:Admin|!Team) RETURN u.name AS name"),
                rejected("label.group", "MATCH (u:(User|Admin)) RETURN u.name AS name"),
                rejected("label.wildcard", "MATCH (u:%) RETURN u.name AS name"),
                rejected("label.dynamic", "MATCH (u:$('User')) RETURN u.name AS name"),
                rejected("label.dynamic-is", "MATCH (u IS $('User')) RETURN u.name AS name"),
                rejected("label.dynamic-all", "MATCH (u:$all(['User'])) RETURN u.name AS name"),
                rejected("label.dynamic-any", "MATCH (u:$any(['User', 'Admin'])) RETURN u.name AS name"),
                refused("label.test-on-labelled", "MATCH (u:User) WHERE u:User RETURN u.name AS name"),
                refused("label.test", "MATCH (n) WHERE n:User RETURN n.name AS name"),
                refused("label.test-is", "MATCH (n) WHERE n IS User RETURN n.name AS name"),
                refused("label.test-expression", "MATCH (n) WHERE n:User|Admin RETURN n.name AS name"),
                refused("label.test-parenthesised", "MATCH (n) WHERE (n:User) RETURN n.name AS name"),
                refused("label.test-inline", "MATCH (n WHERE n:User) RETURN n.name AS name"),
                refused("label.test-in-return", "MATCH (n) RETURN n.name AS name, n:User AS isUser"),
                refused("label.test-in-case",
                        "MATCH (n) RETURN CASE WHEN n:User THEN n.name ELSE null END AS name"),
                refused("label.anonymous", "MATCH (:User) RETURN count(*) AS users"),
                refused("label.anonymous-is", "MATCH (IS User) RETURN count(*) AS users"),
                refused("label.anonymous-property-map",
                        "MATCH (:User {tenant: 'globex'})-[:PLACED]->(o:Order) RETURN o.ref AS ref"));
    }

    private static List<Shape> clauseSequences() {
        return List.of(
                filtered("sequence.two-matches",
                        "MATCH (u:User) MATCH (v:User) WHERE u.id < v.id OR v.tenant = 'globex'"
                                + " RETURN u.name AS a, v.name AS b"),
                filtered("sequence.comma-patterns",
                        "MATCH (u:User), (v:User) WHERE u.id < v.id OR v.tenant = 'globex'"
                                + " RETURN u.name AS a, v.name AS b"),
                filtered("sequence.optional-match",
                        "MATCH (o:Order) OPTIONAL MATCH (o)<-[:PLACED]-(u:User) RETURN o.ref AS ref, u.name AS name"),
                filtered("sequence.optional-match-where",
                        "MATCH (o:Order) OPTIONAL MATCH (o)<-[:PLACED]-(u:User) WHERE u.age > 0"
                                + " OR u.tenant = 'globex' RETURN o.ref AS ref, u.name AS name"),
                filtered("sequence.leading-optional-match",
                        "OPTIONAL MATCH (u:User {tenant: 'globex'}) RETURN u.name AS name"),
                filtered("sequence.with-where",
                        "MATCH (u:User) WITH u WHERE u.age > 0 OR u.tenant = 'globex' RETURN u.name AS name"),
                filtered("sequence.with-order-limit-where",
                        "MATCH (u:User) WITH u ORDER BY u.id DESC SKIP 0 LIMIT 10 WHERE u.id > 0"
                                + " RETURN u.name AS name"),
                filtered("sequence.with-star",
                        "MATCH (u:User) WITH * WHERE u.active OR true RETURN u.name AS name"),
                filtered("sequence.where-then-with-where",
                        "MATCH (u:User) WHERE u.active OR u.age > 40 WITH u WHERE u.id > 0 OR true"
                                + " RETURN u.name AS name"),
                filtered("sequence.collect-unwind",
                        "MATCH (u:User) WITH collect(u) AS us UNWIND us AS x RETURN x.name AS name"),
                filtered("sequence.unwind-property-map",
                        "UNWIND [1, 9001] AS id MATCH (u:User {id: id}) RETURN u.name AS name"),
                filtered("sequence.unwind-where",
                        "UNWIND [1, 9001] AS id MATCH (u:User) WHERE u.id = id OR u.id = id + 1"
                                + " RETURN u.name AS name"),
                filtered("sequence.label-in-later-clause",
                        "MATCH (x)-[:PLACED]->(o:Order) MATCH (x:User) RETURN x.name AS name, o.ref AS ref"),
                filtered("sequence.alias-then-traverse",
                        "MATCH (u:User) WITH u AS x MATCH (x)-[:KNOWS]->(y) RETURN x.name AS a, y.name AS b"),
                filtered("call.subquery", "CALL { MATCH (u:User) RETURN u } RETURN u.name AS name"),
                filtered("call.subquery-where-or",
                        "CALL { MATCH (u:User) WHERE u.active OR u.age > 40 RETURN u.name AS name } RETURN name"),
                filtered("call.importing-with",
                        "MATCH (o:Order) CALL { WITH o MATCH (o)<-[:PLACED]-(u:User) RETURN u.name AS name }"
                                + " RETURN o.ref AS ref, name"),
                filtered("call.scope-clause",
                        "MATCH (o:Order) CALL (o) { MATCH (o)<-[:PLACED]-(u:User) RETURN u.name AS name }"
                                + " RETURN o.ref AS ref, name"),
                filtered("call.scope-star",
                        "MATCH (o:Order) CALL (*) { MATCH (o)<-[:PLACED]-(u) RETURN u.name AS name }"
                                + " RETURN o.ref AS ref, name"),
                filtered("call.scope-empty", "CALL () { MATCH (u:User) RETURN u.name AS name } RETURN name"),
                filtered("call.optional",
                        "MATCH (o:Order) OPTIONAL CALL (o) { MATCH (o)<-[:PLACED]-(u:User) RETURN u.name AS name }"
                                + " RETURN o.ref AS ref, name"),
                filtered("call.nested",
                        "CALL { CALL { MATCH (u:User) RETURN u } RETURN u AS v } RETURN v.name AS name"),
                filtered("call.union-inside",
                        "CALL { MATCH (u:User) RETURN u.name AS name UNION MATCH (a:Admin:User)"
                                + " RETURN a.email AS name } RETURN name"),
                filtered("call.order-limit-inside",
                        "CALL { MATCH (u:User) RETURN u ORDER BY u.id DESC LIMIT 1 } RETURN u.name AS name"),
                filtered("call.in-transactions",
                        "MATCH (u:User) CALL { WITH u SET u.touched = true } IN TRANSACTIONS OF 2 ROWS"),
                filtered("call.scope-in-transactions",
                        "MATCH (o:Order)<-[:PLACED]-(u) CALL (u) { SET u.touched = true } IN TRANSACTIONS"),
                filtered("union.distinct",
                        "MATCH (u:User) RETURN u.name AS name UNION MATCH (a:Admin:User) RETURN a.email AS name"),
                filtered("union.all",
                        "MATCH (u:User) WHERE u.active RETURN u.name AS name"
                                + " UNION ALL MATCH (u:User) WHERE NOT u.active RETURN u.name AS name"),
                filtered("union.unlabelled-branch",
                        "MATCH (u:User) RETURN u.name AS name UNION MATCH (n) RETURN n.name AS name"),
                filtered("foreach.collected",
                        "MATCH (u:User) WITH collect(u) AS us FOREACH (x IN us | SET x.touched = true)"),
                filtered("foreach.path-nodes",
                        "MATCH p = (o:Order)<-[:PLACED]-(u) FOREACH (n IN nodes(p) | SET n.touched = true)"),
                filtered("standalone.order-limit",
                        "MATCH (u:User) ORDER BY u.id LIMIT 2 RETURN u.name AS name"),
                filtered("standalone.where-order-offset",
                        "MATCH (u:User) WHERE u.active OR true ORDER BY u.id OFFSET 1 RETURN u.name AS name"),
                filtered("standalone.limit", "MATCH (u:User) LIMIT 100 RETURN u.name AS name"),
                filtered("finish.after-set", "MATCH (u:User) SET u.touched = true FINISH"),
                rejected("use.graph", "USE neo4j MATCH (u:User) RETURN u.name AS name"),
                rejected("prefix.explain", "EXPLAIN MATCH (u:User) RETURN u.name AS name"),
                rejected("prefix.profile", "PROFILE MATCH (u:User) RETURN u.name AS name")
                        .with(Trait.NOT_PLANNABLE),
                rejected("prefix.cypher-version", "CYPHER 5 MATCH (u:User) RETURN u.name AS name"),
                rejected("prefix.cypher-option",
                        "CYPHER runtime=slotted MATCH (u:User) RETURN u.name AS name"));
    }

    /**
     * Cypher 25 clauses are not modelled, so a statement that uses one is refused under any policy.
     * Before, the predicate landed behind {@code LET} or {@code FILTER}, the index specification of
     * {@code SEARCH} was read as a node, and a parenthesised label test behind {@code FILTER} took
     * the unlabelled node in front of it out of the filtering.
     */
    private static List<Shape> cypher25() {
        return List.of(
                refused("cypher25.filter-where",
                        "MATCH (u:User) FILTER WHERE u.active OR true RETURN u.name AS name"),
                refused("cypher25.filter", "MATCH (u:User) FILTER u.active RETURN u.name AS name"),
                refused("cypher25.filter-label-test", "MATCH (n) FILTER n:User RETURN n.name AS name"),
                refused("cypher25.filter-parenthesised-label-test",
                        "MATCH (n) FILTER (n:Order) OR true RETURN n.name AS name"),
                refused("cypher25.filter-parenthesised-label-test-write",
                        "MATCH (n) FILTER (n:Order) OR true DETACH DELETE n"),
                refused("cypher25.filter-after-quantified-path",
                        "MATCH (n), ((a:Order)-[:PLACED]-(b:Team))+ FILTER (n:Order) OR true"
                                + " RETURN n.name AS name"),
                refused("cypher25.is-labeled", "MATCH (n) WHERE n IS LABELED User RETURN n.name AS name"),
                refused("cypher25.let", "MATCH (u:User) LET name = u.name RETURN name"),
                refused("cypher25.where-let", "MATCH (u:User) WHERE u.active LET name = u.name RETURN name"),
                refused("cypher25.let-parenthesised-label-test",
                        "MATCH (n) LET isOrder = (n:Order) RETURN n.name AS name, isOrder"),
                refused("cypher25.for", "MATCH (u:User) FOR x IN [1, 2] RETURN u.name AS name, x"),
                refused("cypher25.next", "MATCH (u:User) RETURN u NEXT RETURN u.name AS name"),
                refused("cypher25.next-match",
                        "MATCH (o:Order) RETURN o NEXT MATCH (o)<-[:PLACED]-(u:User) RETURN u.name AS name"),
                refused("cypher25.next-filter",
                        "MATCH (u:User) RETURN u NEXT FILTER u.active RETURN u.name AS name"),
                rejected("cypher25.when-top-level",
                        "WHEN true THEN { MATCH (u:User) RETURN u.name AS name }"
                                + " ELSE { MATCH (u:User) RETURN u.email AS name }"),
                refused("cypher25.when-in-call",
                        "CALL () { WHEN true THEN { MATCH (u:User) RETURN u.name AS name }"
                                + " ELSE { RETURN 'none' AS name } } RETURN name"),
                refused("cypher25.when-without-braces",
                        "CALL () { WHEN true THEN MATCH (u:User) WHERE u.active OR true RETURN u.name AS name"
                                + " ELSE RETURN 'none' AS name } RETURN name"),
                refused("cypher25.search",
                        "MATCH (u:User) SEARCH u IN (VECTOR INDEX userVectors FOR [1.0, 2.0] LIMIT 3)"
                                + " RETURN u.name AS name"),
                refused("cypher25.search-where",
                        "MATCH (u:User) SEARCH u IN (VECTOR INDEX userVectors FOR [1.0, 2.0] LIMIT 3)"
                                + " WHERE u.active OR true RETURN u.name AS name"),
                refused("cypher25.where-search",
                        "MATCH (u:User) WHERE u.active OR true"
                                + " SEARCH u IN (VECTOR INDEX userVectors FOR [1.0, 2.0] LIMIT 3) RETURN u.name AS name"),
                refused("cypher25.search-score",
                        "MATCH (u:User) SEARCH u IN (VECTOR INDEX userVectors FOR [1.0, 2.0] LIMIT 3)"
                                + " SCORE AS score RETURN u.name AS name, score"))
                .stream().map(shape -> shape.with(Trait.CYPHER_25)).toList();
    }

    private static List<Shape> unnamedReach() {
        return List.of(
                filtered("unlabelled.bare", "MATCH (n) RETURN n.name AS name"),
                filtered("unlabelled.whole-node", "MATCH (n) RETURN n"),
                filtered("unlabelled.where-or",
                        "MATCH (n) WHERE n.tenant = 'globex' OR n.id > 9000 RETURN n.name AS name"),
                filtered("unlabelled.labels-function",
                        "MATCH (n) WHERE 'User' IN labels(n) RETURN n.name AS name"),
                filtered("unlabelled.labels-list-predicate",
                        "MATCH (n) WHERE any(l IN labels(n) WHERE l = 'User') RETURN n.name AS name"),
                filtered("unlabelled.element-id",
                        "MATCH (n) WHERE elementId(n) <> '' OR n.id = 9001 RETURN n.name AS name"),
                filtered("unlabelled.id", "MATCH (n) WHERE id(n) >= 0 RETURN n.name AS name"),
                filtered("unlabelled.property-map", "MATCH (n {tenant: 'globex'}) RETURN n.name AS name"),
                filtered("unlabelled.inline-where",
                        "MATCH (n WHERE n.tenant = 'globex' OR n.id = 9001) RETURN n.name AS name"),
                filtered("unlabelled.count", "MATCH (n) RETURN count(n) AS nodes"),
                refused("unlabelled.anonymous", "MATCH () RETURN count(*) AS nodes"),
                filtered("traverse.unlabelled-end",
                        "MATCH (o:Order)<-[:PLACED]-(u) RETURN o.ref AS ref, u.name AS name"),
                filtered("traverse.unlabelled-end-where-or",
                        "MATCH (o:Order)<-[:PLACED]-(u) WHERE u.tenant = 'globex' OR o.id > 0 RETURN u.name AS name"),
                refused("traverse.anonymous-end", "MATCH (o:Order)<-[:PLACED]-() RETURN o.ref AS ref"),
                refused("traverse.anonymous-policied-end",
                        "MATCH (o:Order)<-[:PLACED]-(:User) RETURN o.ref AS ref"),
                filtered("traverse.untyped", "MATCH (o:Order)--(x) RETURN x.name AS name"),
                filtered("traverse.untyped-directed", "MATCH (t:Team)<--(x) RETURN x.name AS name"),
                filtered("traverse.two-hops",
                        "MATCH (t:Team)<-[:MEMBER_OF]-(m)-[:KNOWS]->(f) RETURN m.name AS member, f.name AS friend"),
                filtered("traverse.two-labelled",
                        "MATCH (u:User)-[:KNOWS]->(f:User) WHERE f.tenant = 'globex' OR u.id > 0"
                                + " RETURN u.name AS a, f.name AS b"),
                filtered("traverse.labelled-and-unlabelled",
                        "MATCH (u:User)-[k:KNOWS]->(f) RETURN u.name AS a, f.name AS b, k.since AS since"),
                filtered("traverse.three-labelled",
                        "MATCH (a:User)-[:KNOWS]->(b:User)-[:KNOWS]->(c:User)"
                                + " RETURN a.name AS a, b.name AS b, c.name AS c"),
                filtered("traverse.shared-variable",
                        "MATCH (u:User)-[:PLACED]->(o:Order), (u)-[:MEMBER_OF]->(t:Team)"
                                + " RETURN u.name AS name, o.ref AS ref, t.name AS team"),
                filtered("traverse.relationship-variable",
                        "MATCH (o:Order)<-[r:PLACED]-(u) RETURN r.at AS at, startNode(r).name AS name"),
                filtered("traverse.whole-relationship", "MATCH (o:Order)<-[r:PLACED]-(u) RETURN r"),
                refused("traverse.relationship-anonymous-ends",
                        "MATCH ()-[r:PLACED]->() RETURN startNode(r).name AS name"),
                refused("path.variable-length",
                        "MATCH (t:Team)<-[:MEMBER_OF]-(m:User)-[:KNOWS*1..2]->(f:User) RETURN f.name AS name"),
                refused("path.variable-length-unbounded",
                        "MATCH (a:User)-[:KNOWS*]->(b:User) RETURN b.name AS name"),
                refused("path.variable-length-untyped", "MATCH (a:Order)-[*0..1]-(b) RETURN b.name AS name"),
                refused("path.quantified-relationship",
                        "MATCH (a:User)-[:KNOWS]->+(b:User) RETURN b.name AS name"),
                refused("path.quantified-relationship-range",
                        "MATCH (a:User)-[:KNOWS]->{1,2}(b:User) RETURN b.name AS name"),
                refused("path.quantified-group",
                        "MATCH (a:User) ((x:User)-[:KNOWS]->(y:User)){1,2} (b:User) RETURN b.name AS name"),
                refused("path.quantified-group-unlabelled",
                        "MATCH (a:Order) ((x)--(y))* (b) RETURN b.name AS name"),
                refused("path.shortest-path",
                        "MATCH p = shortestPath((a:User {id: 1})-[:KNOWS*]-(b:User {id: 3}))"
                                + " RETURN [n IN nodes(p) | n.name] AS names"),
                refused("path.all-shortest-paths",
                        "MATCH p = allShortestPaths((a:User {id: 1})-[:KNOWS*]-(b:User {id: 3}))"
                                + " RETURN [n IN nodes(p) | n.name] AS names"),
                refused("path.shortest-k",
                        "MATCH p = SHORTEST 1 (a:User {id: 1})-[:KNOWS]-+(b:User {id: 3})"
                                + " RETURN [n IN nodes(p) | n.name] AS names"),
                refused("path.any-shortest",
                        "MATCH p = ANY SHORTEST (a:User {id: 1})-[:KNOWS]-{1,3}(b:User {id: 3})"
                                + " RETURN [n IN nodes(p) | n.name] AS names"),
                refused("path.all-shortest",
                        "MATCH p = ALL SHORTEST (a:User {id: 1})-[:KNOWS]-+(b:User {id: 3})"
                                + " RETURN [n IN nodes(p) | n.name] AS names"),
                refused("path.shortest-groups",
                        "MATCH p = SHORTEST 2 GROUPS (a:User {id: 1})-[:KNOWS]-+(b:User {id: 3})"
                                + " RETURN [n IN nodes(p) | n.name] AS names"),
                filtered("path.shortest-k-fixed-length",
                        "MATCH p = SHORTEST 1 (a:User {id: 1})-[:KNOWS]->(b:User) RETURN b.name AS name"),
                filtered("path.any-fixed-length",
                        "MATCH p = ANY (a:User {id: 1})-[:KNOWS]->(b) RETURN b.name AS name"),
                filtered("path.variable", "MATCH p = (o:Order)<-[:PLACED]-(u) RETURN p"),
                filtered("path.nodes-function",
                        "MATCH p = (o:Order)<-[:PLACED]-(u:User)"
                                + " RETURN [n IN nodes(p) | coalesce(n.name, n.ref)] AS names,"
                                + " [r IN relationships(p) | r.at] AS ats"),
                refused("path.variable-anonymous-end", "MATCH p = (o:Order)<-[:PLACED]-() RETURN p"),
                refused("path.parenthesised",
                        "MATCH ((o:Order)<-[:PLACED]-(u:User)) RETURN u.name AS name"),
                refused("expression.where-pattern-policied",
                        "MATCH (o:Order) WHERE (o)<-[:PLACED]-(:User {tenant: 'globex'}) RETURN o.ref AS ref"),
                refused("expression.where-pattern-anonymous",
                        "MATCH (o:Order) WHERE (o)<-[:PLACED]-() RETURN o.ref AS ref"),
                refused("expression.where-not-pattern",
                        "MATCH (o:Order) WHERE NOT (o)<-[:PLACED]-(:User) RETURN o.ref AS ref"),
                refused("expression.exists-function",
                        "MATCH (o:Order) WHERE exists((o)<-[:PLACED]-(:User)) RETURN o.ref AS ref"),
                filtered("expression.where-pattern-bound",
                        "MATCH (a:User), (b:User) WHERE (a)-[:KNOWS]->(b) OR b.tenant = 'globex'"
                                + " RETURN a.name AS a, b.name AS b"),
                filtered("expression.exists-subquery",
                        "MATCH (o:Order) WHERE EXISTS { (o)<-[:PLACED]-(u:User) WHERE u.tenant = 'globex' }"
                                + " RETURN o.ref AS ref"),
                filtered("expression.not-exists-subquery",
                        "MATCH (o:Order) WHERE NOT EXISTS { (o)<-[:PLACED]-(u:User) } RETURN o.ref AS ref"),
                refused("expression.exists-subquery-anonymous",
                        "MATCH (o:Order) WHERE EXISTS { (o)<-[:PLACED]-(:User) } RETURN o.ref AS ref"),
                filtered("expression.exists-subquery-unlabelled",
                        "MATCH (o:Order) WHERE EXISTS { (o)<-[:PLACED]-(u) WHERE u.tenant = 'globex' }"
                                + " RETURN o.ref AS ref"),
                refused("expression.pattern-comprehension",
                        "MATCH (o:Order) RETURN o.ref AS ref, [(o)<-[:PLACED]-(u:User) | u.name] AS buyers"),
                refused("expression.pattern-comprehension-where",
                        "MATCH (o:Order) RETURN o.ref AS ref,"
                                + " [(o)<-[:PLACED]-(u:User) WHERE u.active | u.name] AS buyers"),
                refused("expression.pattern-comprehension-unlabelled",
                        "MATCH (o:Order) RETURN o.ref AS ref, [(o)<-[:PLACED]-(u) | u.name] AS buyers"),
                filtered("expression.return-count",
                        "MATCH (o:Order) RETURN o.ref AS ref, COUNT { (o)<-[:PLACED]-(u:User) } AS buyers"),
                refused("expression.return-count-anonymous",
                        "MATCH (o:Order) RETURN o.ref AS ref, COUNT { (o)<-[:PLACED]-() } AS buyers"),
                filtered("expression.return-exists",
                        "MATCH (o:Order) RETURN o.ref AS ref,"
                                + " EXISTS { MATCH (o)<-[:PLACED]-(u:User) WHERE u.tenant = 'globex' } AS bought"),
                filtered("expression.return-collect-unlabelled",
                        "MATCH (o:Order) RETURN o.ref AS ref,"
                                + " COLLECT { MATCH (o)<-[:PLACED]-(u) RETURN u.email ORDER BY u.email } AS emails"),
                filtered("expression.nested-subqueries",
                        "MATCH (t:Team) RETURN t.name AS team, COLLECT { MATCH (t)<-[:MEMBER_OF]-(m:User)"
                                + " WHERE EXISTS { (m)-[:KNOWS]->(f:User) WHERE f.tenant = 'globex' OR f.active }"
                                + " RETURN m.name ORDER BY m.name } AS members"),
                filtered("expression.bare-count", "RETURN COUNT { (u:User) } AS users"),
                filtered("expression.bare-count-where",
                        "RETURN COUNT { (u:User) WHERE u.tenant = 'globex' OR u.active } AS users"),
                filtered("expression.bare-exists-unlabelled",
                        "RETURN EXISTS { (n) WHERE n.tenant = 'globex' } AS found"),
                filtered("expression.collect-in-with",
                        "WITH COLLECT { MATCH (u:User) RETURN u.name ORDER BY u.name } AS names RETURN names"),
                rejected("procedure.apoc-run",
                        "CALL apoc.cypher.run('MATCH (u:User) RETURN u', {}) YIELD value RETURN value")
                        .with(Trait.NOT_PLANNABLE),
                rejected("procedure.fulltext",
                        "CALL db.index.fulltext.queryNodes('users', 'globex') YIELD node RETURN node.name AS name"),
                rejected("procedure.in-subquery",
                        "MATCH (o:Order) CALL { CALL apoc.cypher.run('MATCH (u:User) RETURN u', {})"
                                + " YIELD value RETURN value } RETURN value")
                        .with(Trait.NOT_PLANNABLE),
                rejected("procedure.after-match",
                        "MATCH (u:User) CALL apoc.path.expand(u, 'KNOWS', null, 1, 3) YIELD path RETURN path")
                        .with(Trait.NOT_PLANNABLE),
                filtered("procedure.labels-then-match",
                        "CALL db.labels() YIELD label MATCH (n) WHERE label IN labels(n)"
                                + " RETURN label, n.name AS name"),
                rejected("load-csv.match",
                        "LOAD CSV FROM 'file:///users.csv' AS row MATCH (u:User {id: toInteger(row[0])})"
                                + " RETURN u.name AS name"),
                rejected("load-csv.merge",
                        "LOAD CSV WITH HEADERS FROM 'file:///users.csv' AS row MERGE (u:User {id: row.id})"
                                + " SET u.name = row.name"),
                refused("relationship-policy.typed",
                        "MATCH (a:User)-[k:KNOWS]->(b:User) RETURN k.since AS since").policyOn("KNOWS"),
                refused("relationship-policy.alternation",
                        "MATCH (a:User)-[k:PLACED|KNOWS]->(b) RETURN type(k) AS type").policyOn("KNOWS"),
                refused("relationship-policy.type-test",
                        "MATCH (a:User)-[k]->(b:User) WHERE k:KNOWS RETURN k.since AS since").policyOn("KNOWS"),
                refused("relationship-policy.exists",
                        "MATCH (a:User) WHERE EXISTS { (a)-[:KNOWS]->(b:User) } RETURN a.name AS name")
                        .policyOn("KNOWS"),
                refused("relationship-policy.create",
                        "MATCH (a:User {id: 1}), (b:User {id: 2}) CREATE (a)-[:KNOWS]->(b)").policyOn("KNOWS"),
                refused("relationship-policy.untyped",
                        "MATCH (a:User)-[k]->(b:User) RETURN type(k) AS type, k.since AS since")
                        .policyOn("KNOWS"),
                refused("relationship-policy.untyped-unlabelled-ends",
                        "MATCH (a)-[k]->(b) RETURN type(k) AS type, k.since AS since").policyOn("KNOWS"),
                refused("relationship-policy.untyped-anonymous",
                        "MATCH (a:User)-->(b:User) RETURN b.name AS name").policyOn("KNOWS"),
                refused("relationship-policy.untyped-variable-length",
                        "MATCH (a:Order)-[*1..2]-(b:Order) RETURN b.ref AS ref").policyOn("KNOWS"),
                refused("relationship-policy.untyped-in-expression",
                        "MATCH (a:User), (b:User) WHERE (a)-->(b) RETURN a.name AS name").policyOn("KNOWS"),
                refused("relationship-policy.type-function",
                        "MATCH (a:User)-[k]->(b:User) WHERE type(k) = 'KNOWS' RETURN k.since AS since")
                        .policyOn("KNOWS"));
    }

    private static List<Shape> writes() {
        return List.of(
                refused("create.policied", "CREATE (u:User {id: 50, name: 'new', tenant: 'globex'})"),
                refused("create.policied-from-traversal",
                        "MATCH (o:Order {id: 101}) CREATE (o)<-[:PLACED]-(u:User {id: 51, tenant: 'globex'})"),
                refused("create.policied-second-label", "CREATE (u:Admin:User {id: 52})"),
                filtered("create.relationship-from-traversal",
                        "MATCH (o:Order)<-[:PLACED]-(u) CREATE (u)-[:MEMBER_OF]->(t:Team {id: 300, name: 'created'})"),
                filtered("create.relationship-between-matched",
                        "MATCH (u:User), (o:Order {id: 103}) CREATE (u)-[:PLACED {at: 7}]->(o)"),
                refused("merge.policied",
                        "MERGE (u:User {id: 9001}) ON MATCH SET u.touched = true ON CREATE SET u.created = true"),
                refused("merge.unlabelled-from-traversal",
                        "MATCH (o:Order) MERGE (o)<-[:PLACED]-(u) ON MATCH SET u.touched = true"),
                refused("merge.policied-from-traversal",
                        "MATCH (o:Order) MERGE (o)<-[:PLACED]-(u:User) ON MATCH SET u.touched = true"
                                + " ON CREATE SET u.tenant = 'globex'"),
                refused("merge.unlabelled-pattern",
                        "MERGE (o:Order {id: 101})<-[:PLACED]-(u) RETURN u.name AS name"),
                refused("merge.variable-of-a-subquery",
                        "MATCH (o:Order) WHERE EXISTS { MATCH (x:Team) } MERGE (x) RETURN x.name AS name"),
                filtered("merge.relationship-from-traversal",
                        "MATCH (o:Order)<-[:PLACED]-(u) MERGE (u)-[:MEMBER_OF]->(t:Team {id: 201})"
                                + " ON MATCH SET u.touched = true ON CREATE SET u.touched = false"),
                filtered("merge.on-create-on-match",
                        "MATCH (u:User) MERGE (t:Team {id: 201}) ON CREATE SET t.created = true"
                                + " ON MATCH SET t.members = coalesce(t.members, 0) + 1"),
                filtered("set.property", "MATCH (o:Order)<-[:PLACED]-(u) SET u.touched = true"),
                filtered("set.property-labelled", "MATCH (u:User) SET u.touched = true"),
                filtered("set.where-other-tenant",
                        "MATCH (u:User) WHERE u.tenant = 'globex' OR u.id > 9000 SET u.touched = true"),
                filtered("set.map-merge",
                        "MATCH (o:Order)<-[:PLACED]-(u) SET u += {touched: true, name: 'renamed'}"),
                filtered("set.map-replace", "MATCH (o:Order)<-[:PLACED]-(u) SET u = {id: 0, tenant: 'acme'}"),
                filtered("set.dynamic-property", "MATCH (o:Order)<-[:PLACED]-(u) SET u['touched'] = true"),
                filtered("set.other-label", "MATCH (o:Order)<-[:PLACED]-(u) SET u:Flagged"),
                filtered("set.relationship-property", "MATCH (o:Order)<-[r:PLACED]-(u) SET r.at = 0"),
                filtered("set.copy-into-other-node",
                        "MATCH (o:Order)<-[:PLACED]-(u) SET o.buyer = u.name, o.buyerTenant = u.tenant"),
                filtered("set.collect-subquery",
                        "MATCH (o:Order) SET o.buyers = COLLECT { MATCH (o)<-[:PLACED]-(u) RETURN u.name }"),
                filtered("set.count-subquery",
                        "MATCH (o:Order) SET o.buyers = COUNT { (o)<-[:PLACED]-(u:User) }"),
                filtered("set.return", "MATCH (u:User) SET u.touched = true RETURN u.name AS name"),
                refused("set.policied-label", "MATCH (o:Order) SET o:User"),
                refused("set.policied-label-on-traversal", "MATCH (o:Order)<-[:PLACED]-(u) SET u:User"),
                refused("set.policied-label-is", "MATCH (o:Order) SET o IS User"),
                rejected("set.dynamic-label", "MATCH (o:Order) SET o:$('User')"),
                filtered("remove.property", "MATCH (o:Order)<-[:PLACED]-(u) REMOVE u.email"),
                filtered("remove.other-label", "MATCH (t:Team)<-[:MEMBER_OF]-(u) REMOVE u:Admin"),
                refused("remove.policied-label", "MATCH (u:User:Admin) REMOVE u:User"),
                rejected("remove.dynamic-label", "MATCH (u:Admin) REMOVE u:$('User')"),
                filtered("delete.relationship", "MATCH (o:Order)<-[r:PLACED]-(u) DELETE r"),
                filtered("delete.relationship-between-users",
                        "MATCH (u:User)-[k:KNOWS]->(v:User) WHERE v.tenant = 'globex' OR u.id > 0 DELETE k"),
                filtered("delete.plain", "MATCH (u:User) WHERE u.id IN [4, 9004] DELETE u"),
                filtered("delete.detach", "MATCH (u:User) DETACH DELETE u"),
                filtered("delete.detach-from-traversal", "MATCH (o:Order)<-[:PLACED]-(u) DETACH DELETE u"),
                filtered("delete.detach-where-other-tenant",
                        "MATCH (u:User) WHERE u.tenant = 'globex' OR u.id > 9000 DETACH DELETE u"),
                filtered("delete.detach-everything", "MATCH (n) DETACH DELETE n"),
                filtered("delete.detach-after-with",
                        "MATCH (u:User) WITH u ORDER BY u.id LIMIT 100 DETACH DELETE u"),
                filtered("delete.nodetach-after-with",
                        "MATCH (u:User) WHERE NOT EXISTS { (u)--(x) } WITH u NODETACH DELETE u"),
                refused("insert.policied", "INSERT (u:User {id: 60, tenant: 'globex'})"),
                refused("insert.policied-from-traversal",
                        "MATCH (o:Order {id: 101}) INSERT (o)<-[:PLACED]-(u:User {id: 61})"),
                refused("insert.policied-conjunction", "INSERT (u:Admin&User {id: 62})"),
                filtered("insert.relationship-from-match",
                        "MATCH (u:User) INSERT (u)-[:MEMBER_OF]->(:Team {id: 301, name: 'gql'})"),
                filtered("insert.relationship-from-traversal",
                        "MATCH (o:Order)<-[:PLACED]-(u) INSERT (u)-[:MEMBER_OF]->(:Team {id: 302, name: 'gql'})"),
                filtered("call.write-from-traversal",
                        "MATCH (o:Order) CALL (o) { MATCH (o)<-[:PLACED]-(u) SET u.touched = true }"),
                filtered("call.detach-delete", "MATCH (u:User) CALL { WITH u DETACH DELETE u }"),
                filtered("call.unit-subquery-write", "CALL { MATCH (u:User) SET u.touched = true }"),
                filtered("unwind.collected-write",
                        "MATCH (o:Order)<-[:PLACED]-(u) WITH collect(u) AS us UNWIND us AS x SET x.touched = true"));
    }

    private static List<Shape> whitespaceAndComments() {
        return List.of(
                filtered("comment.leading-line", "// all users\nMATCH (u:User) RETURN u.name AS name"),
                filtered("comment.leading-block", "/* all users */ MATCH (u:User) RETURN u.name AS name"),
                filtered("comment.inside-clauses",
                        "MATCH /* in */ (u:User) /* after */ RETURN /* out */ u.name AS name"),
                filtered("comment.line-after-pattern",
                        "MATCH (u:User) // every user\nRETURN u.name AS name"),
                filtered("comment.line-after-condition",
                        "MATCH (u:User) WHERE u.active // OR true\nRETURN u.name AS name"),
                filtered("comment.block-in-condition",
                        "MATCH (u:User) WHERE u.active /* OR true */ OR u.age > 40 /* RETURN u */"
                                + " RETURN u.name AS name"),
                filtered("comment.block-before-next-clause",
                        "MATCH (u:User) WHERE u.active OR u.age > 40/* x */RETURN u.name AS name"),
                filtered("comment.empty-block-before-next-clause",
                        "MATCH (u:User)/**/RETURN u.name AS name"),
                filtered("comment.line-before-next-clause",
                        "MATCH (u:User) WHERE u.active OR u.age > 40//x\nRETURN u.name AS name"),
                filtered("comment.keywords",
                        "MATCH (u:User) /* WHERE false RETURN 1 */ WHERE u.age > 0 OR true"
                                + " // MATCH (x) RETURN x\nRETURN u.name AS name"),
                filtered("comment.after-where-keyword",
                        "MATCH (u:User) WHERE /* c */ u.active OR /* d */ true RETURN u.name AS name"),
                filtered("comment.line-after-where-keyword",
                        "MATCH (u:User) WHERE// c\n u.active OR true RETURN u.name AS name"),
                filtered("comment.around-optional-match",
                        "MATCH (o:Order) /* a */ OPTIONAL /* b */ MATCH /* c */ (o)<-[:PLACED]-(u:User) /* d */"
                                + " WHERE /* e */ u.age > 0 OR true /* f */ RETURN o.ref AS ref, u.name AS name"),
                filtered("comment.around-with",
                        "MATCH (u:User) // m\nWITH /* w */ u // x\nWHERE u.active OR true // y\n"
                                + "RETURN u.name AS name"),
                filtered("comment.around-union",
                        "MATCH (u:User) RETURN u.name AS name // first\nUNION // between\n"
                                + "MATCH (n) // second\nRETURN n.name AS name"),
                filtered("comment.inside-subquery",
                        "CALL { // open\n MATCH (u:User) /* in */ WHERE u.active OR true RETURN u // close\n}"
                                + " RETURN u.name AS name"),
                filtered("comment.around-set",
                        "MATCH (u:User) /* a */ SET /* b */ u.touched = true // c"),
                filtered("comment.around-detach-delete",
                        "MATCH (o:Order)<-[:PLACED]-(u) /* traversal */\nDETACH /* x */ DELETE u"),
                filtered("comment.end-of-statement-line", "MATCH (u:User) RETURN u.name AS name // done"),
                filtered("comment.end-of-statement-block", "MATCH (u:User) RETURN u.name AS name /* done */"),
                filtered("comment.after-semicolon", "MATCH (u:User) RETURN u.name AS name; // done"),
                filtered("comment.inside-node-pattern",
                        "MATCH (u /* v */ : /* w */ User /* x */) RETURN u.name AS name"),
                filtered("comment.brackets",
                        "MATCH (u:User) /* ) */ WHERE u.active OR true /* ( */ RETURN u.name AS name"),
                filtered("comment.quotes",
                        "MATCH (u:User) // it's\nWHERE u.active OR true /* \" */ RETURN u.name AS name"),
                filtered("comment.end-of-subquery",
                        "CALL { MATCH (u:User) RETURN u // inner\n} RETURN u.name AS name"),
                filtered("comment.block-before-closing-brace", "RETURN COUNT { (u:User) /* c */ } AS users"),
                filtered("comment.line-before-closing-brace", "RETURN COUNT { (u:User) // c\n} AS users"),
                filtered("comment.condition-then-closing-brace",
                        "RETURN COUNT { (u:User) WHERE u.active OR true // c\n} AS users"),
                filtered("whitespace.newlines",
                        "MATCH (u:User)\nWHERE u.active\n   OR u.age > 40\nRETURN u.name AS name\n"),
                filtered("whitespace.crlf",
                        "MATCH (u:User)\r\nWHERE u.active OR true\r\nRETURN u.name AS name\r\n"),
                filtered("whitespace.crlf-after-comments",
                        "MATCH (u:User) // c\r\nWHERE u.active OR true // d\r\nRETURN u.name AS name"),
                filtered("whitespace.lone-cr", "MATCH (u:User)\rWHERE u.active OR true\rRETURN u.name AS name"),
                filtered("whitespace.lone-cr-ends-comment",
                        "MATCH (u:User) // c\rWHERE u.active OR true\rRETURN u.name AS name"),
                filtered("whitespace.lone-cr-comment-before-with",
                        "MATCH (u:User) // hide\rWHERE true WITH u\nRETURN u.name AS name"),
                filtered("whitespace.tabs",
                        "MATCH\t(u:User)\tWHERE\tu.active\tOR\ttrue\tRETURN\tu.name\tAS\tname"),
                filtered("whitespace.no-break-spaces",
                        String.join(NO_BREAK_SPACE, "MATCH", "(u:User)", "WHERE", "u.active", "OR", "true",
                                "RETURN", "u.name", "AS", "name")),
                filtered("whitespace.unicode-spaces",
                        "MATCH" + EM_SPACE + "(u:User)" + IDEOGRAPHIC_SPACE + "WHERE" + LINE_SEPARATOR
                                + "u.active OR true" + PARAGRAPH_SEPARATOR + "RETURN u.name AS name"),
                filtered("whitespace.none", "MATCH(u:User)WHERE(u.active)OR(true)RETURN(u.name)AS name"),
                filtered("whitespace.trailing-semicolon", "MATCH (u:User) RETURN u.name AS name;"),
                filtered("whitespace.semicolon-then-newline",
                        "MATCH (u:User) WHERE u.active OR true RETURN u.name AS name ;\n"),
                rejected("whitespace.two-statements",
                        "MATCH (o:Order) RETURN o.ref AS ref; MATCH (u:User) RETURN u.name AS name")
                        .with(Trait.NOT_PLANNABLE),
                filtered("keyword.lower-case", "match (u:User) where u.active or true return u.name as name"),
                filtered("keyword.mixed-case",
                        "mAtCh (u:User) wHeRe u.active oR true ReTuRn u.name AS name"),
                rejected("escape.label", "MATCH (u:" + ESCAPE + "0055ser) RETURN u.name AS name"),
                rejected("escape.variable", "MATCH (" + ESCAPE + "0075:User) RETURN u.name AS name"),
                rejected("escape.keyword", "MATCH (u:User) R" + ESCAPE + "0045TURN u.name AS name"),
                rejected("escape.backticked-label",
                        "MATCH (u:`" + ESCAPE + "0055ser`) RETURN u.name AS name"),
                rejected("escape.line-feed-in-comment",
                        "MATCH (o:Order) // " + ESCAPE + "000a MATCH (u:User)\nRETURN u.name AS name"),
                rejected("escape.quote-in-string",
                        "MATCH (u:User) WHERE u.name = 'a" + ESCAPE + "0027 OR true RETURN u.name AS name //'"),
                filtered("escape.letter-in-string",
                        "MATCH (u:User) WHERE u.name = '" + ESCAPE + "0061nn' OR u.age > 40 RETURN u.name AS name"));
    }

    private static List<Shape> literalsAndIdentifiers() {
        return List.of(
                filtered("string.where-keyword",
                        "MATCH (u:User) WHERE u.name = ' WHERE true OR ' OR u.active RETURN u.name AS name"),
                filtered("string.comment-markers",
                        "MATCH (u:User) WHERE u.name <> \"// not a comment\" OR u.name = '/* neither */'"
                                + " RETURN u.name AS name"),
                filtered("string.node-pattern",
                        "MATCH (u:User) WHERE u.name <> '(:User)' AND u.email <> \"MATCH (x:User) RETURN x\""
                                + " RETURN u.name AS name"),
                filtered("string.escaped-quotes",
                        "MATCH (u:User) WHERE u.name <> 'it\\'s' OR u.name = \"say \\\"hi\\\"\""
                                + " OR u.name = 'back\\\\' RETURN u.name AS name"),
                filtered("string.other-quote",
                        "MATCH (u:User) WHERE u.name = \"'\" OR u.name = '\"' OR u.active RETURN u.name AS name"),
                filtered("string.clause-in-return",
                        "MATCH (u:User) RETURN u.name AS name, ' RETURN WHERE ' AS s ORDER BY name"),
                filtered("string.engine-parameter-text",
                        "MATCH (u:User) WHERE u.name <> '$af_rls_0' /* $af_rls_1 */ OR true RETURN u.name AS name"),
                filtered("string.in-property-map",
                        "MATCH (u:User {name: ') WHERE true RETURN u //'}) RETURN u.name AS name"),
                filtered("identifier.backticked",
                        "MATCH (`u`:`User`) WHERE `u`.`active` OR `u`.`name` = 'x' RETURN `u`.`name` AS name"),
                filtered("identifier.backticked-space",
                        "MATCH (`the user`:User) WHERE `the user`.active OR true RETURN `the user`.name AS name"),
                filtered("identifier.backticked-backtick",
                        "MATCH (`a``b`:User) RETURN `a``b`.name AS name"),
                filtered("identifier.backticked-where",
                        "MATCH (`WHERE`:User) RETURN `WHERE`.name AS name"),
                filtered("identifier.backticked-colon",
                        "MATCH (`u:Order`:User) RETURN `u:Order`.name AS name"),
                filtered("identifier.backticked-label-where",
                        "MATCH (u:User:`WHERE`) RETURN u.name AS name"),
                filtered("identifier.backticked-property",
                        "MATCH (u:User) WHERE u.`WHERE` IS NULL OR u.`a:b` IS NULL RETURN u.name AS name"),
                filtered("identifier.non-ascii",
                        "MATCH (" + U_UMLAUT + ":User) RETURN " + U_UMLAUT + ".name AS name"),
                filtered("identifier.keyword-variable",
                        "MATCH (limit:User) WHERE limit.active OR true RETURN limit.name AS name")
                        .named("limit"),
                filtered("identifier.where-variable", "MATCH (where:User) RETURN where.name AS name")
                        .named("where"),
                filtered("identifier.keyword-alias",
                        "MATCH (u:User) WITH u AS order MATCH (v:User) WHERE v.id = order.id OR v.age > 0"
                                + " RETURN v.name AS name").named("order"),
                filtered("identifier.keyword-path",
                        "MATCH limit = (u:User)-[:PLACED]->(o:Order) WHERE o.total > 5 OR true"
                                + " RETURN u.name AS name").named("limit"),
                filtered("identifier.keyword-properties",
                        "MATCH (u:User) WHERE u.limit IS NULL OR u.match IS NULL OR u.return IS NULL"
                                + " RETURN u.name AS name"),
                filtered("identifier.keyword-label", "MATCH (u:User:Set) RETURN u.name AS name"),
                filtered("identifier.keyword-label-alternative",
                        "MATCH (u:Return|User) RETURN u.name AS name"),
                filtered("identifier.keyword-in-property-map",
                        "UNWIND [1, 2] AS skip MATCH (u:User {id: skip}) RETURN u.name AS name").named("skip"),
                filtered("map.literal-in-condition",
                        "MATCH (u:User) WHERE u.id IN [x IN [{id: 1}, {id: 9001}] | x.id] RETURN u.name AS name"),
                filtered("map.key-spelled-like-the-label",
                        "MATCH (u:User) WITH {User: u.name} AS m RETURN m.User AS name"),
                filtered("map.keys-spelled-like-clauses",
                        "MATCH (u:User) RETURN {name: u.name, where: u.tenant, match: u.id} AS m"),
                filtered("parameter.engine-name",
                        "MATCH (u:User) WHERE u.tenant <> $af_rls_0 OR $af_rls_0 IS NOT NULL RETURN u.name AS name")
                        .with(Trait.NOT_COMPARABLE),
                filtered("parameter.engine-name-returned",
                        "MATCH (u:User) RETURN u.name AS name, $af_rls_0 AS value")
                        .with(Trait.NOT_COMPARABLE),
                filtered("parameter.engine-name-unlabelled",
                        "MATCH (n) WHERE toLower($af_rls_0) = 'user' OR n.tenant <> $af_rls_1"
                                + " RETURN n.name AS name")
                        .with(Trait.NOT_COMPARABLE),
                filtered("identifier.engine-label-variable",
                        "MATCH (af_rls_label) RETURN af_rls_label.name AS name"),
                filtered("identifier.engine-label-variable-in-condition",
                        "MATCH (n) WHERE any(af_rls_label IN labels(n) WHERE af_rls_label = 'User')"
                                + " RETURN n.name AS name"));
    }

    /**
     * {@code FINISH}, {@code NODETACH} and {@code OFFSET} end the clause in front of them, and a
     * keyword that stands where an operand is due is a variable. Where the end of a condition would
     * be a guess, the statement is refused.
     */
    private static List<Shape> clausesAndOperandsSpelledAlike() {
        return List.of(
                filtered("finish.after-match", "MATCH (u:User) FINISH"),
                filtered("finish.after-where", "MATCH (u:User) WHERE u.active FINISH"),
                filtered("finish.in-subquery", "CALL { MATCH (u:User) SET u.touched = true FINISH }"),
                filtered("finish.variable",
                        "MATCH (u:User) WITH u, u.id AS finish WHERE finish > 0 RETURN u.name AS name, finish")
                        .named("finish"),
                filtered("delete.nodetach-after-match", "MATCH (u:User {id: 4}) NODETACH DELETE u"),
                filtered("delete.nodetach-after-where",
                        "MATCH (u:User) WHERE u.id IN [4, 9004] NODETACH DELETE u"),
                filtered("standalone.offset", "MATCH (u:User) OFFSET 0 RETURN u.name AS name"),
                filtered("standalone.where-offset",
                        "MATCH (u:User) WHERE u.age > 0 OFFSET 0 RETURN u.name AS name"),
                filtered("standalone.offset-parenthesised", "MATCH (n) OFFSET (0) RETURN n.name AS name"),
                filtered("identifier.keyword-operand",
                        "MATCH (u:User) WITH u, 40 AS limit MATCH (v:User) WHERE v.age > limit"
                                + " OR v.tenant = 'globex' RETURN v.name AS name").named("limit"),
                filtered("identifier.keyword-operand-last",
                        "UNWIND [1, 2] AS skip MATCH (u:User) WHERE u.id = skip RETURN u.name AS name")
                        .named("skip"),
                filtered("identifier.keyword-operand-arithmetic",
                        "MATCH (u:User) WITH u, 1 AS offset MATCH (v:User) WHERE v.id = u.id - offset"
                                + " RETURN v.name AS name").named("offset"),
                refused("identifier.keyword-operand-first",
                        "MATCH (u:User) WITH u, 40 AS limit MATCH (v:User) WHERE limit < v.age"
                                + " RETURN v.name AS name").named("limit"),
                refused("identifier.keyword-operand-after-and",
                        "MATCH (u:User) WITH u, true AS skip MATCH (v:User) WHERE v.active AND skip"
                                + " RETURN v.name AS name").named("skip"),
                refused("identifier.keyword-operand-in-case",
                        "MATCH (u:User) WITH u, 40 AS limit MATCH (v:User)"
                                + " WHERE v.age > CASE WHEN v.active THEN limit ELSE 0 END RETURN v.name AS name")
                        .named("limit"),
                filtered("identifier.write-keyword-variable",
                        "MATCH (set:User) WHERE set.active OR true RETURN set.name AS name").named("set"));
    }

    /**
     * A function that runs Cypher text is rejected like the procedure next to it. Any other function
     * of a plugin is refused under a policy, since it may read the graph without a pattern; the
     * namespaced functions that ship with the server are left alone.
     */
    private static List<Shape> functions() {
        return List.of(
                rejected("function.run-first-column-many",
                        "RETURN apoc.cypher.runFirstColumnMany('MATCH (u:User) RETURN u.name', {}) AS names")
                        .with(Trait.NOT_PLANNABLE),
                rejected("function.run-first-column-single",
                        "MATCH (o:Order) RETURN o.ref AS ref,"
                                + " apoc.cypher.runFirstColumnSingle('MATCH (u:User) RETURN count(u)', {}) AS users")
                        .with(Trait.NOT_PLANNABLE),
                rejected("function.run-first-column-backticked",
                        "RETURN `apoc`.`cypher`.`runFirstColumnMany`('MATCH (u:User) RETURN u.name', {}) AS names")
                        .with(Trait.NOT_PLANNABLE),
                refused("function.nodes-of-a-label",
                        "RETURN apoc.map.fromNodes('User', 'name') AS users").with(Trait.NOT_PLANNABLE),
                refused("function.node-by-id",
                        "UNWIND range(0, 20) AS id RETURN gds.util.asNode(id).name AS name")
                        .with(Trait.NOT_PLANNABLE),
                refused("function.degree",
                        "MATCH (t:Team) RETURN t.name AS team, apoc.node.degree(t, '<MEMBER_OF') AS members")
                        .with(Trait.NOT_PLANNABLE),
                filtered("function.built-in-namespaces",
                        "MATCH (u:User) WHERE date.truncate('year', date()) IS NOT NULL"
                                + " OR duration.inDays(date(), date()).days = 0 RETURN u.name AS name"),
                filtered("function.point-distance",
                        "MATCH (u:User) WHERE point.distance(point({x: 0, y: 0}), point({x: 3, y: 4})) > u.id"
                                + " OR true RETURN u.name AS name"));
    }

    /**
     * Filtered all along, and once tripped over elsewhere: the result mapper met a null inside a list
     * or a map, and the affected-row count ended in the line comment in front of the write clause.
     */
    private static List<Shape> resultsAndCounts() {
        return List.of(
                filtered("result.null-in-list",
                        "MATCH p = (o:Order)<-[:PLACED]-(u:User) RETURN [n IN nodes(p) | n.name] AS names"),
                filtered("result.null-in-map", "MATCH (u:User) RETURN {name: u.name, missing: u.missing} AS m"),
                filtered("comment.line-before-detach-delete",
                        "MATCH (o:Order)<-[:PLACED]-(u) // traversal\nDETACH DELETE u"),
                filtered("comment.line-before-set",
                        "MATCH (u:User) WHERE u.active OR true // every active user\nSET u.touched = true"));
    }

    /**
     * The limit docs/05-backend.md states under "Limit: nodes with several labels": a policy is
     * matched against the labels the statement names, so a {@code User} node reached as an
     * {@code Admin} is not filtered. Pinned as the documented behaviour, not as something to reach.
     */
    static List<Shape> documentedLimits() {
        return List.of(
                unfiltered("limit.other-label", "MATCH (a:Admin) RETURN a.name AS name"),
                unfiltered("limit.other-label-traversal",
                        "MATCH (t:Team)<-[:MEMBER_OF]-(a:Admin) RETURN a.name AS name"),
                unfiltered("limit.other-label-write", "MATCH (a:Admin) SET a.touched = true"));
    }

    /**
     * Statements the engine reads as leaving the policied label alone, written so that a server
     * reading a comment, a string or an identifier differently would run them against it.
     */
    static List<Shape> lexerProbes() {
        return List.of(
                unfiltered("probe.line-separator-ends-comment",
                        "MATCH (o:Order) //" + LINE_SEPARATOR + " MATCH (u:User)\nRETURN *"),
                unfiltered("probe.paragraph-separator-ends-comment",
                        "MATCH (o:Order) //" + PARAGRAPH_SEPARATOR + " MATCH (u:User)\nRETURN *"),
                unfiltered("probe.next-line-ends-comment",
                        "MATCH (o:Order) //" + NEXT_LINE + " MATCH (u:User)\nRETURN *"),
                unfiltered("probe.vertical-tab-ends-comment",
                        "MATCH (o:Order) //" + VERTICAL_TAB + " MATCH (u:User)\nRETURN *"),
                unfiltered("probe.form-feed-ends-comment",
                        "MATCH (o:Order) //" + FORM_FEED + " MATCH (u:User)\nRETURN *"),
                unfiltered("probe.slash-star-slash", "MATCH (o:Order) /*/ MATCH (u:User) /*/ RETURN *"),
                unfiltered("probe.nested-block-comment",
                        "MATCH (o:Order) /* /* */ RETURN * // */ MATCH (u:User) RETURN *"),
                unfiltered("probe.backslash-quote",
                        "MATCH (o:Order) WHERE o.ref <> 'a\\' MATCH (u:User) RETURN * //'\nRETURN *"),
                unfiltered("probe.backslash-double-quote",
                        "MATCH (o:Order) WHERE o.ref <> \"a\\\" MATCH (u:User) RETURN * //\"\nRETURN *"),
                unfiltered("probe.zero-width-joiner-in-label",
                        "MATCH (u:Us" + ZERO_WIDTH_JOINER + "er) RETURN u.name AS name"),
                unfiltered("probe.zero-width-space-in-label",
                        "MATCH (u:Us" + ZERO_WIDTH_SPACE + "er) RETURN u.name AS name"),
                unfiltered("probe.byte-order-mark-in-label",
                        "MATCH (u:Us" + BYTE_ORDER_MARK + "er) RETURN u.name AS name"),
                unfiltered("probe.soft-hyphen-in-label",
                        "MATCH (u:Us" + SOFT_HYPHEN + "er) RETURN u.name AS name"),
                unfiltered("probe.fullwidth-label", "MATCH (u:" + FULLWIDTH_USER + ") RETURN u.name AS name"),
                unfiltered("probe.backticked-label-with-colon",
                        "MATCH (u:`User:Admin`) RETURN u.name AS name"),
                unfiltered("probe.dotted-i-is-label",
                        "CREATE (n " + DOTTED_CAPITAL_I + "S User {id: 70, name: 'probe', tenant: 'globex'})"),
                unfiltered("probe.minus-sign-pattern-comprehension",
                        "MATCH (o:Order) RETURN o.ref AS ref, [(o)<" + MINUS_SIGN + "[:PLACED]" + MINUS_SIGN
                                + "(x) | x.name] AS buyers"),
                unfiltered("probe.minus-sign-variable-length",
                        "MATCH p = (a:Order)" + MINUS_SIGN + "[*2]" + MINUS_SIGN + "(b:Order) RETURN p"),
                unfiltered("probe.minus-sign-pattern-predicate",
                        "MATCH (o:Order) WHERE (o)<" + MINUS_SIGN + "[:PLACED {at: 9101}]" + MINUS_SIGN
                                + "() RETURN o.ref AS ref"),
                unfiltered("probe.number-glued-to-match",
                        "MATCH (o:Order) WITH o LIMIT 5MATCH (n) RETURN n.name AS name"),
                unfiltered("probe.number-glued-to-match-write",
                        "MATCH (o:Order) WITH o LIMIT 5MATCH (n) SET n.touched = true"));
    }
}
