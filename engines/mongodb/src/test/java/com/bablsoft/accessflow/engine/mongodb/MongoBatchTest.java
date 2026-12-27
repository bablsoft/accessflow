package com.bablsoft.accessflow.engine.mongodb;

import com.bablsoft.accessflow.core.api.QueryType;
import org.bson.Document;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MongoBatchTest {

    private static MongoCommand op(String collection, MongoOperation operation) {
        return MongoCommand.builder(collection, operation)
                .filter(new Document("a", 1))
                .build();
    }

    private static MongoBatch.Step step(MongoCommand... operations) {
        return new MongoBatch.Step(List.of(operations), true);
    }

    private static MongoBatch batch(boolean transactional, MongoBatch.Step... steps) {
        return new MongoBatch(List.of(steps), transactional, List.of("statement"));
    }

    @Test
    void oneOperationOutsideATransactionIsSingle() {
        var command = op("users", MongoOperation.UPDATE_ONE);
        var batch = batch(false, step(command));
        assertThat(batch.isSingle()).isTrue();
        assertThat(batch.single()).isSameAs(command);
    }

    @Test
    void oneOperationInsideATransactionIsNotSingle() {
        var batch = batch(true, step(op("users", MongoOperation.UPDATE_ONE)));
        assertThat(batch.isSingle()).isFalse();
        assertThatThrownBy(batch::single).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void severalOperationsAreNotSingleWhetherInOneStepOrMany() {
        var a = op("users", MongoOperation.UPDATE_ONE);
        var b = op("users", MongoOperation.DELETE_ONE);
        assertThat(batch(false, step(a, b)).isSingle()).isFalse();
        assertThat(batch(false, step(a), step(b)).isSingle()).isFalse();
    }

    @Test
    void operationsAreNumberedAcrossStepsInSubmissionOrder() {
        var a = op("users", MongoOperation.INSERT_ONE);
        var b = op("users", MongoOperation.UPDATE_ONE);
        var c = op("orders", MongoOperation.DELETE_ONE);
        assertThat(batch(false, step(a), step(b, c)).operations()).containsExactly(a, b, c);
    }

    @Test
    void strongestWriteKindWinsRegardlessOfPosition() {
        var insert = op("users", MongoOperation.INSERT_ONE);
        var update = op("users", MongoOperation.UPDATE_MANY);
        var delete = op("users", MongoOperation.DELETE_ONE);
        assertThat(batch(false, step(insert, insert)).queryType()).isEqualTo(QueryType.INSERT);
        assertThat(batch(false, step(insert, update)).queryType()).isEqualTo(QueryType.UPDATE);
        assertThat(batch(false, step(update, insert)).queryType()).isEqualTo(QueryType.UPDATE);
        assertThat(batch(false, step(delete, insert, update)).queryType())
                .isEqualTo(QueryType.DELETE);
        assertThat(batch(false, step(insert), step(update), step(delete)).queryType())
                .isEqualTo(QueryType.DELETE);
    }

    @Test
    void everyKindOfOperationInTheBatchIsReported() {
        var insert = op("users", MongoOperation.INSERT_ONE);
        var update = op("users", MongoOperation.UPDATE_MANY);
        var delete = op("users", MongoOperation.DELETE_ONE);
        assertThat(batch(false, step(insert, insert)).queryTypes())
                .containsExactly(QueryType.INSERT);
        assertThat(batch(false, step(update), step(delete)).queryTypes())
                .containsExactlyInAnyOrder(QueryType.UPDATE, QueryType.DELETE);
        assertThat(batch(true, step(delete, insert, update)).queryTypes())
                .containsExactlyInAnyOrder(QueryType.INSERT, QueryType.UPDATE, QueryType.DELETE);
    }

    @Test
    void anUpsertInTheBatchIsReportedAsAnInsertToo() {
        var upsert = MongoCommand.builder("users", MongoOperation.UPDATE_ONE)
                .filter(new Document("a", 1))
                .options(new Document("upsert", true))
                .build();
        var delete = op("users", MongoOperation.DELETE_ONE);
        assertThat(batch(false, step(upsert)).queryTypes())
                .containsExactlyInAnyOrder(QueryType.UPDATE, QueryType.INSERT);
        assertThat(batch(false, step(delete), step(upsert)).queryTypes())
                .containsExactlyInAnyOrder(QueryType.INSERT, QueryType.UPDATE, QueryType.DELETE);
        // The single stored type is unchanged: an upsert is still an update.
        assertThat(batch(false, step(upsert)).queryType()).isEqualTo(QueryType.UPDATE);
    }

    @Test
    void aSingleReadOrDdlKeepsItsOwnType() {
        assertThat(batch(false, step(op("users", MongoOperation.FIND))).queryType())
                .isEqualTo(QueryType.SELECT);
        assertThat(batch(false, step(op("users", MongoOperation.CREATE_INDEX))).queryType())
                .isEqualTo(QueryType.DDL);
    }

    @Test
    void collectionsAreLowerCasedAndDeduplicated() {
        var batch = batch(false, step(op("Users", MongoOperation.UPDATE_ONE),
                op("users", MongoOperation.DELETE_ONE), op("Orders", MongoOperation.INSERT_ONE)));
        assertThat(batch.collections()).containsExactly("users", "orders");
    }

    @Test
    void everyWriteIsFilteredOnlyWhenEachUpdateAndDeleteHasAFilter() {
        var filtered = op("users", MongoOperation.UPDATE_ONE);
        var emptyFilter = MongoCommand.builder("users", MongoOperation.DELETE_MANY)
                .filter(new Document()).build();
        var noFilter = MongoCommand.builder("users", MongoOperation.DELETE_MANY).build();
        var insert = MongoCommand.builder("users", MongoOperation.INSERT_ONE)
                .documents(List.of(new Document("a", 1))).build();

        assertThat(batch(false, step(filtered, filtered)).everyWriteIsFiltered()).isTrue();
        assertThat(batch(false, step(filtered, insert)).everyWriteIsFiltered()).isTrue();
        assertThat(batch(false, step(filtered, emptyFilter)).everyWriteIsFiltered()).isFalse();
        assertThat(batch(false, step(filtered, noFilter)).everyWriteIsFiltered()).isFalse();
        assertThat(batch(false, step(insert, insert)).everyWriteIsFiltered()).isFalse();
    }

    @Test
    void mapRewritesEveryOperationAndKeepsStepsOrderingAndEnvelope() {
        var a = op("users", MongoOperation.UPDATE_ONE);
        var b = op("users", MongoOperation.DELETE_ONE);
        var original = new MongoBatch(
                List.of(new MongoBatch.Step(List.of(a), true),
                        new MongoBatch.Step(List.of(b), false)),
                true, List.of("one", "two"));

        var mapped = original.map(command -> command.withFilter(new Document("tenant", 7)));

        assertThat(mapped.operations()).extracting(MongoCommand::filter)
                .containsOnly(new Document("tenant", 7));
        assertThat(mapped.steps()).extracting(MongoBatch.Step::ordered)
                .containsExactly(true, false);
        assertThat(mapped.transactional()).isTrue();
        assertThat(mapped.statements()).containsExactly("one", "two");
        assertThat(original.operations()).containsExactly(a, b);
    }
}
