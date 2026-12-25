package com.bablsoft.accessflow.engine.mongodb;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.InvalidSqlException;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MongoMaskGuardTest {

    private static final String REFUSED = "error.mongo.masked_field_reference";

    private final MongoQueryParser parser = new MongoQueryParser(TestMessages.keyEcho());
    private final MongoMaskGuard guard = new MongoMaskGuard(TestMessages.keyEcho());

    private static List<ColumnMaskDirective> masks(String... refs) {
        return java.util.Arrays.stream(refs)
                .map(ref -> new ColumnMaskDirective(ref, MaskingStrategy.FULL, Map.of(),
                        UUID.randomUUID()))
                .toList();
    }

    private boolean inspect(String query, List<String> restricted,
                            List<ColumnMaskDirective> masks) {
        return guard.inspect(parser.parseCommand(query), restricted, masks);
    }

    private boolean inspect(String query, String... maskRefs) {
        return inspect(query, List.of(), masks(maskRefs));
    }

    private void assertRefused(String query, String reference, String... maskRefs) {
        assertThatThrownBy(() -> inspect(query, maskRefs))
                .as(query)
                .isInstanceOf(InvalidSqlException.class)
                .hasMessage(REFUSED + " [" + reference + "]");
    }

    // ---- what counts as reshaping ----

    @Test
    void aPlainReadDoesNotReshapeItsDocuments() {
        assertThat(inspect("db.users.find({ ssn: '1' })", "users.ssn")).isFalse();
        assertThat(inspect("db.users.find({}, { ssn: 1, profile: { city: true }, _id: 0 })",
                "users.ssn")).isFalse();
        assertThat(inspect("db.users.countDocuments({})", "users.ssn")).isFalse();
        assertThat(inspect("db.users.aggregate([{ $match: { ssn: '1' } }, { $sort: { ssn: 1 } },"
                + " { $skip: 1 }, { $limit: 5 }, { $unwind: '$emails' }, { $sample: { size: 2 } }])",
                "users.ssn", "users.emails")).isFalse();
    }

    @Test
    void aComputedProjectionAShapingStageAndDistinctReshape() {
        assertThat(inspect("db.users.find({}, { label: '$name' })", "users.ssn")).isTrue();
        assertThat(inspect("db.users.find({}, { tags: { $slice: 2 } })", "users.ssn")).isTrue();
        assertThat(inspect("db.users.aggregate([{ $group: { _id: '$team' } }])", "users.ssn"))
                .isTrue();
        assertThat(inspect("db.users.distinct('ssn')", "users.ssn")).isTrue();
    }

    @Test
    void nothingIsRefusedWhenNoFieldIsMaskedOrRestricted() {
        assertThat(inspect("db.users.aggregate([{ $project: { x: '$ssn',"
                + " all: { $objectToArray: '$$ROOT' }, s: { $toString: '$_id' } } }])")).isTrue();
        assertThat(guard.inspect(parser.parseCommand("db.users.find({}, { x: '$ssn' })"), null,
                null)).isTrue();
    }

    // ---- a masked field under another name ----

    @Test
    void refusesAStageThatRenamesAMaskedField() {
        assertRefused("db.users.aggregate([{ $project: { x: '$ssn' } }])", "$ssn", "users.ssn");
        assertRefused("db.users.aggregate([{ $addFields: { x: '$SSN' } }])", "$SSN", "users.ssn");
        assertRefused("db.users.aggregate([{ $group: { _id: '$ssn', n: { $sum: 1 } } }])",
                "$ssn", "ssn");
        assertRefused("db.users.aggregate([{ $sortByCount: '$ssn' }])", "$ssn", "ssn");
        assertRefused("db.users.aggregate([{ $replaceRoot: { newRoot: { v: '$profile.ssn' } } }])",
                "$profile.ssn", "users.profile.ssn");
        assertRefused("db.users.aggregate([{ $match: { a: 1 } },"
                + " { $group: { _id: null, all: { $push: '$ssn' } } }])", "$ssn", "users.ssn");
    }

    @Test
    void refusesAStageThatComputesFromAMaskedField() {
        assertRefused("db.users.aggregate([{ $project: { x: { $concat: ['id-', '$ssn'] } } }])",
                "$ssn", "users.ssn");
        assertRefused("db.users.aggregate([{ $project: { x: { $substrCP: ['$profile.ssn', 0, 3] } } }])",
                "$profile.ssn", "profile.ssn");
    }

    @Test
    void refusesAMaskedFieldReadThroughAVariable() {
        assertRefused("db.users.aggregate([{ $project: { x: '$$ROOT.ssn' } }])", "$$ROOT.ssn",
                "users.ssn");
        assertRefused("db.users.aggregate([{ $project: { x: { $map: { input: '$contacts',"
                + " as: 'c', in: '$$c.email' } } } }])", "$$c.email", "users.contacts.email");
        assertRefused("db.orders.aggregate([{ $lookup: { from: 'users', let: { s: '$ssn' },"
                + " pipeline: [], as: 'u' } }])", "$ssn", "ssn");
    }

    @Test
    void refusesAMaskedFieldRenamedInsideASubPipeline() {
        assertRefused("db.orders.aggregate([{ $lookup: { from: 'users', as: 'u', pipeline: ["
                + " { $match: { a: 1 } }, { $project: { x: '$ssn' } }] } }])", "$ssn", "users.ssn");
        assertRefused("db.users.aggregate([{ $facet: { a: [{ $sort: { ssn: 1 } },"
                + " { $group: { _id: '$ssn' } }] } }])", "$ssn", "users.ssn");
        assertRefused("db.orders.aggregate([{ $unionWith: { coll: 'users', pipeline: ["
                + " { $addFields: { x: '$ssn' } }] } }])", "$ssn", "users.ssn");
    }

    @Test
    void aStageNameInsideAnExpressionDoesNotHideAMaskedField() {
        // No such expression exists today; if one ever does, it must not be skipped as a stage.
        assertRefused("db.users.aggregate([{ $project: { x: { $match: '$ssn' } } }])", "$ssn",
                "users.ssn");
    }

    @Test
    void refusesAFieldBelowAMaskedOne() {
        assertRefused("db.users.aggregate([{ $project: { x: '$profile.city' } }])",
                "$profile.city", "users.profile");
    }

    @Test
    void refusesAComputedFindProjectionOfAMaskedField() {
        assertRefused("db.users.find({}, { x: '$ssn' })", "$ssn", "users.ssn");
        assertRefused("{ \"find\": \"users\", \"projection\": { \"x\": { \"$toUpper\": \"$ssn\" } } }",
                "$ssn", "users.ssn");
    }

    @Test
    void aRestrictedColumnIsProtectedLikeAMaskedOne() {
        assertThatThrownBy(() -> inspect("db.users.aggregate([{ $project: { x: '$salary' } }])",
                List.of("users.salary"), List.of()))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessage(REFUSED + " [$salary]");
    }

    @Test
    void refusesOperatorsThatDetachAValueFromItsFieldName() {
        for (var operator : List.of("$objectToArray", "$getField", "$toString", "$convert")) {
            assertRefused("db.users.aggregate([{ $project: { x: { " + operator
                    + ": '$$ROOT' } } }])", operator, "users.ssn");
        }
        assertRefused("db.users.find({}, { x: { $objectToArray: '$profile' } })",
                "$objectToArray", "ssn");
    }

    // ---- what stays allowed ----

    @Test
    void allowsStagesThatDoNotReadAMaskedField() {
        assertThat(inspect("db.users.aggregate([{ $group: { _id: '$team',"
                + " total: { $sum: '$salary' } } }])", "users.ssn")).isTrue();
        assertThat(inspect("db.users.aggregate([{ $project: { name: 1, ssn: 1 } }])",
                "users.ssn")).isTrue();
        // The whole document or a parent keeps its field names, which the result mapper follows.
        assertThat(inspect("db.users.aggregate([{ $group: { _id: '$team',"
                + " docs: { $push: '$$ROOT' } } }, { $project: { p: '$profile' } }])",
                "users.profile.ssn")).isTrue();
    }

    @Test
    void allowsAMaskedFieldWhereItOnlyFiltersOrOrders() {
        assertThat(inspect("db.users.aggregate([{ $match: { $expr: { $eq: ['$ssn', '1'] } } },"
                + " { $sort: { ssn: 1 } }, { $unwind: '$emails' },"
                + " { $project: { name: 1 } }])", "users.ssn", "users.emails")).isTrue();
        assertThat(inspect("db.orders.aggregate([{ $lookup: { from: 'users', as: 'u', pipeline: ["
                + " { $match: { $expr: { $eq: ['$ssn', '1'] } } }] } }])", "users.ssn")).isTrue();
    }

    @Test
    void aHostWithoutTheMessageStillNamesWhatWasRefused() {
        var olderHost = new MongoMaskGuard(TestMessages.of(
                Map.of("error.mongo.forbidden_operator", "not allowed: {0}")));
        var command = parser.parseCommand("db.users.aggregate([{ $project: { x: '$ssn' } }])");
        assertThatThrownBy(() -> olderHost.inspect(command, List.of(), masks("users.ssn")))
                .isInstanceOf(InvalidSqlException.class)
                .hasMessage("not allowed: $ssn");
    }

    @Test
    void blankReferencesAreIgnored() {
        assertThat(inspect("db.users.aggregate([{ $project: { x: '$name' } }])",
                List.of(" ", "users.ssn"), masks(" "))).isTrue();
    }
}
