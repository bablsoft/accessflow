package com.bablsoft.accessflow.engine.mongodb;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class MongoPipelineSourcesTest {

    private static Set<String> sources(String pipeline) {
        return MongoPipelineSources.of(MongoJson.parseDocumentArray(pipeline));
    }

    @Test
    void aPipelineWithoutJoinsReadsNoOtherCollection() {
        assertThat(sources("[{ $match: { a: 1 } }, { $group: { _id: '$a' } }]")).isEmpty();
    }

    @Test
    void namesTheCollectionOfEveryJoinStage() {
        assertThat(sources("""
                [{ $lookup: { from: 'Orders', localField: 'a', foreignField: 'b', as: 'o' } },
                 { $graphLookup: { from: 'staff', startWith: '$boss', connectFromField: 'boss',
                                   connectToField: 'name', as: 'chain' } },
                 { $unionWith: 'archive' },
                 { $unionWith: { coll: 'audit', pipeline: [{ $match: { a: 1 } }] } }]"""))
                .containsExactlyInAnyOrder("orders", "staff", "archive", "audit");
    }

    @Test
    void findsJoinStagesInsideNestedPipelines() {
        assertThat(sources("""
                [{ $lookup: { from: 'orders', as: 'o', pipeline: [
                     { $unionWith: { coll: 'refunds', pipeline: [
                         { $lookup: { from: 'cards', localField: 'a', foreignField: 'b', as: 'c' } }] } }] } },
                 { $facet: { top: [{ $graphLookup: { from: 'staff', startWith: '$a',
                     connectFromField: 'a', connectToField: 'b', as: 's' } }] } }]"""))
                .containsExactlyInAnyOrder("orders", "refunds", "cards", "staff");
    }

    @Test
    void aSourceThatIsNotAPlainNameIsReportedAsUnknown() {
        assertThat(sources("[{ $lookup: { from: { db: 'other', coll: 'x' }, as: 'o' } }]"))
                .containsExactly(MongoPipelineSources.UNKNOWN);
        assertThat(sources("[{ $unionWith: { coll: 5 } }]"))
                .containsExactly(MongoPipelineSources.UNKNOWN);
        assertThat(sources("[{ $graphLookup: 'staff' }]"))
                .containsExactly(MongoPipelineSources.UNKNOWN);
        assertThat(sources("[{ $unionWith: ' ' }]"))
                .containsExactly(MongoPipelineSources.UNKNOWN);
    }

    @Test
    void aJoinStageThatNamesNoCollectionIsReportedAsUnknown() {
        assertThat(sources("[{ $lookup: { pipeline: [{ $documents: [{ a: 1 }] }], as: 'o' } }]"))
                .containsExactly(MongoPipelineSources.UNKNOWN);
        assertThat(sources("[{ $unionWith: { pipeline: [{ $documents: [{ a: 1 }] }] } }]"))
                .containsExactly(MongoPipelineSources.UNKNOWN);
    }

    @Test
    void stageNamesAreMatchedWhateverTheirCase() {
        assertThat(sources("[{ $LOOKUP: { from: 'orders', as: 'o' } }]")).containsExactly("orders");
    }
}
