package com.bablsoft.accessflow.apigov.internal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class GraphQlDocumentInspectorTest {

    @Test
    void readsAShorthandQuery() {
        var read = GraphQlDocumentInspector.inspect("{ users(first: 10) { id name } }");

        assertThat(read).isPresent();
        assertThat(read.get().operationType()).isEqualTo("query");
        assertThat(read.get().rootFields()).containsExactly("users");
    }

    @Test
    void readsANamedOperationWithVariablesAndDirectives() {
        var read = GraphQlDocumentInspector.inspect("""
                # a comment naming mutation { deleteUser }
                query Q($id: ID = "x", $f: Filter = {a: [1, 2]}) @cached(ttl: 5) {
                  users(id: $id, note: "mutation { deleteUser }") @include(if: true) { id }
                }
                """);

        assertThat(read.orElseThrow().operationType()).isEqualTo("query");
        assertThat(read.orElseThrow().rootFields()).containsExactly("users");
    }

    @Test
    void anAliasDoesNotHideTheFieldItRenames() {
        var read = GraphQlDocumentInspector.inspect("{ users: deleteUser(id: 1) { id } }");

        assertThat(read.orElseThrow().rootFields()).containsExactly("deleteUser");
    }

    @Test
    void reportsEveryRootField() {
        var read = GraphQlDocumentInspector.inspect("query { users { id } a: orders { id } users { name } }");

        assertThat(read.orElseThrow().rootFields()).isEqualTo(Set.of("users", "orders"));
    }

    @Test
    void readsAMutation() {
        var read = GraphQlDocumentInspector.inspect("mutation M { deleteUser(id: 1) { id } }");

        assertThat(read.orElseThrow().operationType()).isEqualTo("mutation");
        assertThat(read.orElseThrow().rootFields()).containsExactly("deleteUser");
    }

    @Test
    void aFragmentDefinitionBesideTheOperationIsAllowed() {
        var read = GraphQlDocumentInspector.inspect(
                "fragment F on User { id } query { users { ...F } }");

        assertThat(read.orElseThrow().rootFields()).containsExactly("users");
    }

    @Test
    void aBlockStringMayHoldBracesAndQuotes() {
        var read = GraphQlDocumentInspector.inspect(
                "{ users(note: \"\"\" } mutation { x } \\\"\"\" \" \"\"\") { id } }");

        assertThat(read.orElseThrow().rootFields()).containsExactly("users");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        "   ",
        "query A { users { id } } mutation B { deleteUser(id: 1) { id } }",
        "{ users { id } } { orders { id } }",
        "{ ...F } fragment F on Query { deleteUser(id: 1) { id } }",
        "{ ... on Query { users { id } } }",
        "{ users { id }",
        "{ users(id: \"unterminated) { id } }",
        "{ users(id: 1)) { id } }",
        "{ }",
        "{ users { id } } garbage",
        "{ us\u00e9rs { id } }",
        "{ users(a: 1.) { id } . }",
        "fragment F on User { id }",
        "{{q}}",
        "query { a: 1 }"
    })
    void givesNoAnswerForADocumentItCannotReadWithCertainty(String document) {
        assertThat(GraphQlDocumentInspector.inspect(document)).isEmpty();
    }

    // ── Aliases ───────────────────────────────────────────────────────────────

    @Test
    void listsTheFieldsThatCarryAnAliasAtAnyDepthAndInFragments() {
        var aliased = GraphQlDocumentInspector.aliasedFields(
                "query Q($id: ID = 1) { u: user(id: $id, filter: {name: \"a: b\", tags: [\"x\"]}) @include(if: true)"
                        + " { name s: ssn ...F ... on Admin { level: rank } } }"
                        + " fragment F on User { mail: email }");

        assertThat(aliased.orElseThrow()).containsExactlyInAnyOrder("user", "ssn", "rank", "email");
    }

    @Test
    void aDocumentWithoutAliasesListsNone() {
        assertThat(GraphQlDocumentInspector.aliasedFields(
                "mutation M($in: UserInput!) { createUser(input: $in, opts: {a: 1}) { id ssn } }").orElseThrow())
                .isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{ user { ssn }",
        "{ user(id: 1)) { ssn } }",
        "{ user { s: \"x\" } }",
        "{ user { : ssn } }",
        "{ user { s: } }",
        "{ us\u00e9r { ssn } }",
        "{ user(id: \"unterminated) { ssn } }"
    })
    void listsNoAliasesForADocumentItCannotRead(String document) {
        assertThat(GraphQlDocumentInspector.aliasedFields(document)).isEmpty();
    }

    @Test
    void listsNoAliasesForNull() {
        assertThat(GraphQlDocumentInspector.aliasedFields(null)).isEmpty();
    }

    @Test
    void givesNoAnswerForNull() {
        assertThat(GraphQlDocumentInspector.inspect(null)).isEmpty();
    }
}
