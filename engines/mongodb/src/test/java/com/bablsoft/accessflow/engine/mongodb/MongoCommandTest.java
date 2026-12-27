package com.bablsoft.accessflow.engine.mongodb;

import com.bablsoft.accessflow.core.api.QueryType;
import org.bson.Document;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MongoCommandTest {

    private static MongoCommand.Builder update() {
        return MongoCommand.builder("users", MongoOperation.UPDATE_ONE)
                .filter(new Document("id", 1))
                .update(new Document("$set", new Document("a", 1)));
    }

    @Test
    void upsertIsOnOnlyWhenTheOptionIsTrue() {
        assertThat(update().build().isUpsert()).isFalse();
        assertThat(update().options(new Document("upsert", false)).build().isUpsert()).isFalse();
        assertThat(update().options(new Document("upsert", true)).build().isUpsert()).isTrue();
        // An index name is an option too; it must not read as an upsert.
        assertThat(update().options(new Document("name", "idx")).build().isUpsert()).isFalse();
    }

    @Test
    void anUpsertIsAlsoAnInsert() {
        assertThat(update().build().queryTypes()).containsExactly(QueryType.UPDATE);
        assertThat(update().options(new Document("upsert", false)).build().queryTypes())
                .containsExactly(QueryType.UPDATE);
        assertThat(update().options(new Document("upsert", true)).build().queryTypes())
                .containsExactlyInAnyOrder(QueryType.UPDATE, QueryType.INSERT);
        assertThat(MongoCommand.builder("users", MongoOperation.FIND).build().queryTypes())
                .containsExactly(QueryType.SELECT);
    }

    @Test
    void orderedIsOffOnlyWhenTheOptionIsFalse() {
        assertThat(update().build().isOrdered()).isTrue();
        assertThat(update().options(new Document("ordered", true)).build().isOrdered()).isTrue();
        assertThat(update().options(new Document("ordered", false)).build().isOrdered()).isFalse();
    }

    @Test
    void rewritingTheFilterOrPipelineKeepsTheOptions() {
        var command = update().options(new Document("upsert", true)).build();
        var refiltered = command.withFilter(new Document("tenant", 7));
        assertThat(refiltered.filter()).isEqualTo(new Document("tenant", 7));
        assertThat(refiltered.isUpsert()).isTrue();
        assertThat(refiltered.update()).isEqualTo(command.update());

        var repiped = command.withPipeline(List.of(new Document("$match", new Document())));
        assertThat(repiped.pipeline()).hasSize(1);
        assertThat(repiped.isUpsert()).isTrue();
    }

    @Test
    void missingListsBecomeEmptyAndAreCopied() {
        var command = MongoCommand.builder("users", MongoOperation.FIND).build();
        assertThat(command.documents()).isEmpty();
        assertThat(command.pipeline()).isEmpty();
    }
}
