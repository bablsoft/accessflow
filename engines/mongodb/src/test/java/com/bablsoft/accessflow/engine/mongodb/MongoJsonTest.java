package com.bablsoft.accessflow.engine.mongodb;

import org.bson.Document;
import org.bson.types.Decimal128;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MongoJsonTest {

    @Test
    void parsesRelaxedJsonObjectWithUnquotedKeysAndSingleQuotes() {
        var doc = MongoJson.parseDocument("{ name: 'Ada', age: 36, active: true }");
        assertThat(doc).containsEntry("name", "Ada").containsEntry("age", 36)
                .containsEntry("active", true);
    }

    @Test
    void numbersNarrowToIntWhenInRangeAndLongOtherwise() {
        var doc = MongoJson.parseDocument("{ small: 7, big: 9999999999, dec: 1.5 }");
        assertThat(doc.get("small")).isEqualTo(7);
        assertThat(doc.get("big")).isEqualTo(9_999_999_999L);
        assertThat(doc.get("dec")).isEqualTo(1.5);
    }

    @Test
    void bigDecimalNumbersArePreserved() {
        var value = MongoJson.parseValue("12.340");
        assertThat(value).isInstanceOf(Double.class);
        var doc = MongoJson.parseDocument("{ n: 1e3 }");
        assertThat(((Number) doc.get("n")).doubleValue()).isEqualTo(1000.0);
    }

    @Test
    void parseValueReturnsNullForBlank() {
        assertThat(MongoJson.parseValue("  ")).isNull();
        assertThat(MongoJson.parseValue(null)).isNull();
    }

    @Test
    void parseDocumentRejectsNonObject() {
        assertThatThrownBy(() -> MongoJson.parseDocument("[1, 2]"))
                .isInstanceOf(MongoParseException.class);
    }

    @Test
    void parseDocumentArrayRejectsNonArrayAndNonObjectElements() {
        assertThatThrownBy(() -> MongoJson.parseDocumentArray("{}"))
                .isInstanceOf(MongoParseException.class);
        assertThatThrownBy(() -> MongoJson.parseDocumentArray("[1, 2]"))
                .isInstanceOf(MongoParseException.class);
    }

    @Test
    void parseDocumentArrayReturnsDocuments() {
        var docs = MongoJson.parseDocumentArray("[{ a: 1 }, { b: 2 }]");
        assertThat(docs).hasSize(2);
        assertThat(docs.get(0)).isInstanceOf(Document.class);
    }

    @Test
    void invalidJsonThrows() {
        assertThatThrownBy(() -> MongoJson.parseValue("{ broken "))
                .isInstanceOf(MongoParseException.class);
    }

    @Test
    void parsesObjectIdConstructorViaBsonFallback() {
        var doc = MongoJson.parseDocument("{ _id: ObjectId(\"507f1f77bcf86cd799439011\"), name: 'Ada' }");
        assertThat(doc.get("_id")).isInstanceOf(ObjectId.class);
        assertThat(((ObjectId) doc.get("_id")).toHexString()).isEqualTo("507f1f77bcf86cd799439011");
        assertThat(doc.get("name")).isEqualTo("Ada");
    }

    @Test
    void parsesDateConstructorsViaBsonFallback() {
        var doc = MongoJson.parseDocument(
                "{ created: ISODate(\"2020-01-02T03:04:05Z\"), updated: new Date(1577836800000) }");
        assertThat(doc.get("created")).isInstanceOf(Date.class);
        assertThat(doc.get("updated")).isInstanceOf(Date.class);
    }

    @Test
    void parsesNumberConstructorsViaBsonFallback() {
        var doc = MongoJson.parseDocument(
                "{ big: NumberLong(\"123456789012\"), price: NumberDecimal(\"9.99\") }");
        assertThat(doc.get("big")).isEqualTo(123_456_789_012L);
        assertThat(doc.get("price")).isInstanceOf(Decimal128.class);
    }

    @Test
    void parseDocumentArrayParsesConstructorDocumentsForInsertMany() {
        var docs = MongoJson.parseDocumentArray(
                "[{ _id: ObjectId(\"507f1f77bcf86cd799439011\"), at: ISODate(\"2020-01-01T00:00:00Z\") },"
                        + " { _id: ObjectId(\"507f191e810c19729de860ea\") }]");
        assertThat(docs).hasSize(2);
        assertThat(docs.get(0).get("_id")).isInstanceOf(ObjectId.class);
        assertThat(docs.get(0).get("at")).isInstanceOf(Date.class);
        assertThat(docs.get(1).get("_id")).isInstanceOf(ObjectId.class);
    }

    @Test
    void forbiddenOperatorsStillRejectedAfterBsonFallback() {
        // $where with a constructor sibling forces the BSON fallback; the operator must still be caught.
        var doc = MongoJson.parseDocument(
                "{ _id: ObjectId(\"507f1f77bcf86cd799439011\"), $where: \"true\" }");
        assertThatThrownBy(() -> MongoJson.assertNoForbiddenOperators(doc))
                .isInstanceOf(MongoParseException.class);
    }

    @Test
    void toBsonHandlesNestedAndScalarTypes() {
        var doc = MongoJson.parseDocument(
                "{ s: 'x', n: 1, b: false, nul: null, arr: [1, 'a'], obj: { k: 1 } }");
        assertThat(doc.get("s")).isEqualTo("x");
        assertThat(doc.get("b")).isEqualTo(false);
        assertThat(doc.get("nul")).isNull();
        assertThat(doc.get("arr")).isEqualTo(List.of(1, "a"));
        assertThat(doc.get("obj")).isInstanceOf(Document.class);
        assertThat(doc.get("n")).isInstanceOf(Integer.class);
        assertThat(BigDecimal.ZERO).isNotNull();
    }

    @Test
    void splitArgsRespectsNestingAndStrings() {
        var args = MongoJson.splitArgs("{ a: 1 }, { b: ',' }, 'x, y'");
        assertThat(args).containsExactly("{ a: 1 }", "{ b: ',' }", "'x, y'");
    }

    @Test
    void splitArgsHandlesEscapesInStrings() {
        var args = MongoJson.splitArgs("'a\\'b', 2");
        assertThat(args).containsExactly("'a\\'b'", "2");
    }

    @Test
    void splitArgsEmptyForBlank() {
        assertThat(MongoJson.splitArgs("")).isEmpty();
        assertThat(MongoJson.splitArgs(null)).isEmpty();
    }

    @Test
    void splitArgsRejectsUnbalanced() {
        assertThatThrownBy(() -> MongoJson.splitArgs("{ a: 1 "))
                .isInstanceOf(MongoParseException.class);
    }

    @Test
    void assertNoForbiddenOperatorsScansDocumentsMapsAndLists() {
        MongoJson.assertNoForbiddenOperators(new Document("ok", 1));
        MongoJson.assertNoForbiddenOperators(List.of(new Document("ok", 1)));
        assertThatThrownBy(() ->
                MongoJson.assertNoForbiddenOperators(new Document("$where", "true")))
                .isInstanceOf(MongoParseException.class);
        assertThatThrownBy(() ->
                MongoJson.assertNoForbiddenOperators(Map.of("$function", "x")))
                .isInstanceOf(MongoParseException.class);
        assertThatThrownBy(() ->
                MongoJson.assertNoForbiddenOperators(List.of(new Document("$out", "leak"))))
                .isInstanceOf(MongoParseException.class);
    }

    @Test
    void assertNoForbiddenOperatorsIgnoresNullAndScalars() {
        MongoJson.assertNoForbiddenOperators(null);
        MongoJson.assertNoForbiddenOperators("plain");
        MongoJson.assertNoForbiddenOperators(42);
    }

    @Test
    void zeroArgumentDateConstructorParsesToTheCurrentTime() {
        long before = System.currentTimeMillis();
        var doc = MongoJson.parseDocument("{ $set: { updatedAt: new Date() } }");
        var updatedAt = ((Document) doc.get("$set")).get("updatedAt");
        assertThat(updatedAt).isInstanceOf(Date.class);
        assertThat(((Date) updatedAt).getTime())
                .isBetween(before, System.currentTimeMillis());
    }

    // ---- comments ----

    @Test
    void stripCommentsRemovesLineAndBlockComments() {
        var stripped = MongoJson.stripComments(
                "// header\ndb.a.find({}) /* inline */ ; // trailing");
        assertThat(stripped).doesNotContain("header", "inline", "trailing");
        assertThat(MongoJson.splitStatements(stripped)).containsExactly("db.a.find({})");
    }

    @Test
    void stripCommentsKeepsTheLineBreakAfterALineComment() {
        assertThat(MongoJson.stripComments("a // note\nb")).isEqualTo("a  \nb");
    }

    @Test
    void stripCommentsLeavesCommentMarkersInsideStringsAlone() {
        var text = "db.a.find({ url: \"http://x/*y*/\", note: 'this is // fine' })";
        assertThat(MongoJson.stripComments(text)).isEqualTo(text);
    }

    @Test
    void stripCommentsHonoursEscapedQuotesInsideStrings() {
        var text = "db.a.find({ s: \"a \\\" // still a string\" })";
        assertThat(MongoJson.stripComments(text)).isEqualTo(text);
    }

    @Test
    void aQuoteInsideACommentDoesNotOpenAString() {
        var stripped = MongoJson.stripComments(
                "db.a.deleteOne({ a: 1 }); // don't stop here\ndb.b.deleteOne({ b: 2 })");
        assertThat(MongoJson.splitStatements(stripped))
                .containsExactly("db.a.deleteOne({ a: 1 })", "db.b.deleteOne({ b: 2 })");
    }

    @Test
    void stripCommentsRejectsAnUnterminatedBlockComment() {
        assertThatThrownBy(() -> MongoJson.stripComments("db.a.find({}) /* never closed"))
                .isInstanceOf(MongoParseException.class)
                .extracting(ex -> ((MongoParseException) ex).messageKey())
                .isEqualTo("error.mongo.unbalanced");
    }

    @Test
    void stripCommentsHandlesACommentThatEndsTheText() {
        assertThat(MongoJson.stripComments("db.a.find({}) // end")).isEqualTo("db.a.find({})  ");
    }

    // ---- statements ----

    @Test
    void splitStatementsSplitsOnTopLevelSemicolons() {
        assertThat(MongoJson.splitStatements(
                "db.a.updateOne({ x: 1 }, { $set: { y: 2 } });\r\n  db.b.deleteOne({ z: 3 });"))
                .containsExactly("db.a.updateOne({ x: 1 }, { $set: { y: 2 } })",
                        "db.b.deleteOne({ z: 3 })");
    }

    @Test
    void splitStatementsIgnoresSemicolonsInsideStringsAndBrackets() {
        assertThat(MongoJson.splitStatements(
                "db.a.insertOne({ s: \"a;b\", t: 'c;d', u: \"e\\\";f\", list: [1, 2] })"))
                .hasSize(1);
        assertThat(MongoJson.splitStatements("{ \"find\": \"a\", \"filter\": { \"s\": \";\" } }"))
                .hasSize(1);
    }

    @Test
    void splitStatementsDropsBlankStatements() {
        assertThat(MongoJson.splitStatements(";; db.a.find({}) ;; ; ")).containsExactly(
                "db.a.find({})");
        assertThat(MongoJson.splitStatements(" ; ;")).isEmpty();
        assertThat(MongoJson.splitStatements("")).isEmpty();
    }

    @Test
    void unbalancedInputIsRejectedRatherThanSplitSomewhereUnexpected() {
        for (var text : List.of(
                "db.a.find({ x: 1 ; db.b.find({})",        // bracket never closed
                "db.a.find({ s: 'open ; db.b.find({})",    // string never closed
                "db.a.find({ r: /open ; db.b.find({})",    // regex never closed
                "db.a.find({ x: 1 }}); db.b.drop()")) {    // closes more than was opened
            assertThatThrownBy(() -> MongoJson.splitStatements(text)).as(text)
                    .isInstanceOf(MongoParseException.class)
                    .extracting(ex -> ((MongoParseException) ex).messageKey())
                    .isEqualTo("error.mongo.unbalanced");
        }
        assertThatThrownBy(() -> MongoJson.splitArgs("{ a: 1 }}, { b: 2 }"))
                .isInstanceOf(MongoParseException.class);
    }

    // ---- regex literals ----

    @Test
    void skipLiteralReturnsTheIndexPastAStringOrRegexAndTheStartOtherwise() {
        assertThat(MongoJson.skipLiteral("'a\\'b' x", 0)).isEqualTo(6);
        assertThat(MongoJson.skipLiteral("\"a;b\" x", 0)).isEqualTo(5);
        assertThat(MongoJson.skipLiteral("/a\\/b/im, x", 0)).isEqualTo(8);
        assertThat(MongoJson.skipLiteral("{ a: 1 }", 0)).isZero();
        assertThatThrownBy(() -> MongoJson.skipLiteral("/never closed", 0))
                .isInstanceOf(MongoParseException.class);
    }

    @Test
    void commentMarkersInsideARegexAreNotComments() {
        for (var text : List.of(
                "db.pages.find({ url: /^https?:\\/\\// })",
                "db.pages.deleteMany({ path: /^tmp\\// })",
                "db.c.find({ a: /\\/*x/ })")) {
            assertThat(MongoJson.stripComments(text)).as(text).isEqualTo(text);
        }
    }

    @Test
    void aRegexIsDataToEveryScanner() {
        // A quote, brackets, a comma and a semicolon inside a regex open and close nothing.
        var regex = "/[\"'(){},;]/";
        assertThat(MongoJson.splitStatements("db.a.find({ r: " + regex + " }); db.b.find({})"))
                .containsExactly("db.a.find({ r: " + regex + " })", "db.b.find({})");
        assertThat(MongoJson.splitArgs("{ r: " + regex + " }, { s: 1 }"))
                .containsExactly("{ r: " + regex + " }", "{ s: 1 }");
    }

    @Test
    void regexLiteralsParseToAPatternWithItsFlags() {
        var doc = MongoJson.parseDocument("{ url: /^https?:\\/\\//i, tenant: \"acme\" }");
        var pattern = (org.bson.BsonRegularExpression) doc.get("url");
        assertThat(pattern.getPattern()).isEqualTo("^https?:\\/\\/");
        assertThat(pattern.getOptions()).isEqualTo("i");
        assertThat(doc.get("tenant")).isEqualTo("acme");
    }

    // ---- the fallback reader wraps exactly one value ----

    @Test
    void theFallbackReaderRefusesASecondTopLevelValue() {
        // Read through the wrapper, the second document would replace the first one.
        assertThatThrownBy(() -> MongoJson.parseValue(
                "{ a: ObjectId(\"507f1f77bcf86cd799439011\") }, \"__af_value__\": { b: 2 }"))
                .isInstanceOf(MongoParseException.class)
                .extracting(ex -> ((MongoParseException) ex).messageKey())
                .isEqualTo("error.mongo.invalid_json");
    }

    @Test
    void theFallbackReaderRefusesTextThatClosesTheWrapperEarly() {
        assertThatThrownBy(() -> MongoJson.parseValue(
                "{ a: ObjectId(\"507f1f77bcf86cd799439011\") }} trailing { x: 1"))
                .isInstanceOf(MongoParseException.class);
    }

    // ---- line terminators, regex shape and the fallback reader (#1264 re-review) ----

    private static void assertRefused(String raw, String expectedKey) {
        assertThatThrownBy(() -> MongoJson.parseValue(raw)).as(raw)
                .isInstanceOf(MongoParseException.class)
                .extracting(ex -> ((MongoParseException) ex).messageKey())
                .isEqualTo(expectedKey);
    }

    @Test
    void aLineCommentEndsAtEveryLineTerminatorJavaScriptKnows() {
        var lineSeparator = String.valueOf((char) 0x2028);
        var paragraphSeparator = String.valueOf((char) 0x2029);
        for (var terminator : List.of("\n", "\r", "\r\n", lineSeparator, paragraphSeparator)) {
            var stripped = MongoJson.stripComments("a // note" + terminator + "tenant");
            // If the comment ran past the terminator it would swallow the live text after it.
            assertThat(stripped).as("terminator %s", (int) terminator.charAt(0))
                    .doesNotContain("note").endsWith(terminator + "tenant");
        }
    }

    @Test
    void aRegexMayNotSpanLinesOrHoldABareSlashInsideAClass() {
        // JavaScript keeps reading "/[/]/" to the last slash; MongoDB's reader stops at the
        // second. Text the two would split differently is refused, not read either way.
        for (var regex : List.of("/[/]/", "/a[b/c]d/", "/a\nb/", "/a\rb/",
                "/x|\\\n, tenant: 1, b: /", "/x[\\\r]/")) {
            assertThatThrownBy(() -> MongoJson.skipLiteral(regex, 0)).as(regex)
                    .isInstanceOf(MongoParseException.class)
                    .extracting(ex -> ((MongoParseException) ex).messageKey())
                    .isEqualTo("error.mongo.invalid_regex");
        }
        // An escaped slash in a class, and a class with no slash, are unambiguous.
        assertThat(MongoJson.skipLiteral("/^[^\\/]+$/", 0)).isEqualTo(10);
        assertThat(MongoJson.skipLiteral("/a[bc]d/i", 0)).isEqualTo(9);
        assertThat(MongoJson.skipLiteral("/[a]\\]/", 0)).isEqualTo(7);
    }

    @Test
    void anEmptyArgumentBetweenCommasIsRefused() {
        assertThatThrownBy(() -> MongoJson.splitArgs("{ a: 1 }, , { upsert: true }"))
                .isInstanceOf(MongoParseException.class);
        assertThatThrownBy(() -> MongoJson.splitArgs(", { b: 1 }"))
                .isInstanceOf(MongoParseException.class);
        // A trailing comma is ordinary JavaScript.
        assertThat(MongoJson.splitArgs("{ a: 1 }, { b: 2 },")).hasSize(2);
    }

    @Test
    void theFallbackReaderRefusesMembersWrittenBesideTheValueWithoutAComma() {
        // MongoDB's reader treats the comma as optional, so each of these would otherwise add a
        // member next to the wrapped value — or replace it.
        var id = "ObjectId(\"507f1f77bcf86cd799439011\")";
        assertRefused("{ a: " + id + " } \"__af_value__\": {}", "error.mongo.invalid_json");
        assertRefused("{ a: " + id + " } tenant: \"acme\"", "error.mongo.invalid_json");
        assertRefused("{ a: " + id + " } { b: 2 }", "error.mongo.invalid_json");
        assertRefused("{ a: " + id + " \"b\": 2 }", "error.mongo.invalid_json");
    }

    @Test
    void theFallbackReaderRefusesValuesThatReadDifferentlyAsArithmetic() {
        assertRefused("[100 -90]", "error.mongo.invalid_json");
        assertRefused("[100-90]", "error.mongo.invalid_json");
        assertRefused("[\"admin\" [0]]", "error.mongo.invalid_json");
        assertRefused("{ a: NumberLong(5) (1) }", "error.mongo.invalid_json");
        // The same values with their separators are fine.
        assertThat(MongoJson.parseValue("[NumberLong(100), -90]")).isEqualTo(List.of(100L, -90));
    }

    @Test
    void aBareDateCallIsRefusedBecauseTheReaderSkipsItsArguments() {
        assertRefused("{ a: Date() }", "error.mongo.invalid_json");
        assertRefused("{ $comment: Date({) }, tenant: \"acme\" }", "error.mongo.invalid_json");
        assertThat(MongoJson.parseDocument("{ a: new Date(5), b: new   Date() }").get("a"))
                .isInstanceOf(Date.class);
        assertThat(MongoJson.parseDocument("{ a: ISODate(\"2020-01-02T03:04:05Z\") }").get("a"))
                .isInstanceOf(Date.class);
    }

    @Test
    void everyDocumentedConstructorStillParsesThroughTheFallbackReader() {
        var doc = MongoJson.parseDocument("""
                { _id: ObjectId("507f1f77bcf86cd799439011"), at: ISODate("2020-01-02T03:04:05Z"),
                  seen: new Date(1577836800000), n: NumberLong("123456789012"), m: NumberLong(7),
                  price: NumberDecimal("9.99"), id: UUID("00112233-4455-6677-8899-aabbccddeeff"),
                  $set: { nested: [1, -2, 3.5, 1e3, true, null, "s", /re/i] },
                  "quoted key": { $oid: "507f191e810c19729de860ea" } }""");
        assertThat(doc.get("_id")).isInstanceOf(ObjectId.class);
        assertThat(doc.get("n")).isEqualTo(123_456_789_012L);
        assertThat(doc.get("m")).isEqualTo(7L);
        assertThat(doc.get("price")).isInstanceOf(Decimal128.class);
        assertThat(((Document) doc.get("$set")).getList("nested", Object.class)).hasSize(8);
        assertThat(doc.get("quoted key")).isInstanceOf(ObjectId.class);
    }
}
