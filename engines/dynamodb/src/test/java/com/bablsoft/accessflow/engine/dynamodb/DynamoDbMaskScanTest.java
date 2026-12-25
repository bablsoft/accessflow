package com.bablsoft.accessflow.engine.dynamodb;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.engine.dynamodb.DynamoDbMaskScan.Plan;
import com.bablsoft.accessflow.engine.dynamodb.DynamoDbMaskScan.Target;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class DynamoDbMaskScanTest {

    private static final UUID SSN_POLICY = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    private static final UUID PHONE_POLICY = UUID.fromString("00000000-0000-0000-0000-0000000000b2");
    private static final ColumnMaskDirective SSN = new ColumnMaskDirective(
            "Users.ssn", MaskingStrategy.PARTIAL, Map.of("visible_suffix", "4"), SSN_POLICY);
    private static final ColumnMaskDirective PHONE = new ColumnMaskDirective(
            "Users.contact.phone", MaskingStrategy.HASH, Map.of(), PHONE_POLICY);
    private static final List<String> RESTRICTED = List.of("Users.profile", "tags");

    private static final PartiQlQueryParser PARSER = new PartiQlQueryParser(TestMessages.keyEcho());

    private static Plan scan(String sql, List<String> restricted, ColumnMaskDirective... masks) {
        return DynamoDbMaskScan.scan(PARSER.parseStatement(sql), restricted, List.of(masks));
    }

    private static Plan scan(String sql) {
        return scan(sql, RESTRICTED, SSN, PHONE);
    }

    // ---- untouched ------------------------------------------------------------------------------

    @Test
    void aStatementWithNoMasksIsNotScanned() {
        assertThat(scan("SELECT profile.ssn FROM Users", List.of())).isSameAs(Plan.NONE);
        assertThat(DynamoDbMaskScan.scan(PARSER.parseStatement("SELECT profile.ssn FROM Users"),
                null, null)).isSameAs(Plan.NONE);
        assertThat(Plan.NONE.isNone()).isTrue();
    }

    @Test
    void blankAndNullEntriesAreIgnored() {
        var plan = DynamoDbMaskScan.scan(PARSER.parseStatement("SELECT ssn FROM Users"),
                Arrays.asList(null, " "), Arrays.asList(null,
                        new ColumnMaskDirective(" ", MaskingStrategy.FULL, Map.of(), SSN_POLICY)));
        assertThat(plan).isSameAs(Plan.NONE);
    }

    @Test
    void aStatementThatReadsNoMaskedAttributeIsUntouched() {
        assertThat(scan("SELECT id, name FROM Users")).isSameAs(Plan.NONE);
        assertThat(scan("SELECT * FROM Users")).isSameAs(Plan.NONE);
        assertThat(scan("SELECT ALL * FROM Users")).isSameAs(Plan.NONE);
        assertThat(scan("SELECT contact.email FROM Users")).isSameAs(Plan.NONE);
        assertThat(scan("SELECT scores[0] FROM Users")).isSameAs(Plan.NONE);
        assertThat(scan("SELECT COUNT(*) FROM Users")).isSameAs(Plan.NONE);
        assertThat(scan("SELECT ((name)) FROM Users")).isSameAs(Plan.NONE);
    }

    @Test
    void aMaskedAttributeOutsideTheSelectListMasksNothing() {
        assertThat(scan("SELECT id FROM Users WHERE ssn = 'x'")).isSameAs(Plan.NONE);
        assertThat(scan("SELECT id FROM Users WHERE profile.ssn = 'x' ORDER BY ssn"))
                .isSameAs(Plan.NONE);
        assertThat(scan("SELECT id FROM Users WHERE contains(tags, 'x')")).isSameAs(Plan.NONE);
    }

    @Test
    void aCommentIsNotAnAttribute() {
        assertThat(scan("SELECT id /* ssn */, name -- profile\n FROM Users")).isSameAs(Plan.NONE);
    }

    @Test
    void aWriteIsNotScanned() {
        assertThat(DynamoDbMaskScan.scan(
                PARSER.parseStatement("UPDATE Users SET ssn = 'x' WHERE id = 'u1'"),
                List.of("ssn"), List.of(SSN))).isSameAs(Plan.NONE);
    }

    // ---- plain paths ----------------------------------------------------------------------------

    @Test
    void aMaskedAttributeKeepsItsPolicy() {
        for (var sql : List.of("SELECT ssn FROM Users", "SELECT \"ssn\" FROM \"Users\"",
                "SELECT ALL ssn FROM Users", "SELECT DISTINCT ssn FROM Users",
                "SELECT ssn -- c\n FROM Users WHERE id = 'u1'")) {
            var plan = scan(sql);
            assertThat(plan.maskAll()).as(sql).isFalse();
            assertThat(plan.byKey()).as(sql).containsOnlyKeys("ssn");
            assertThat(plan.byKey().get("ssn").whole().strategy()).isEqualTo(MaskingStrategy.PARTIAL);
            assertThat(plan.byKey().get("ssn").whole().params()).containsEntry("visible_suffix", "4");
            assertThat(plan.policyIds()).containsExactly(SSN_POLICY);
        }
    }

    @Test
    void everyPlainPathIsAccountedForByItsLastName() {
        var plan = scan("SELECT id, ssn, contact.email, profile.deep.city FROM Users");
        assertThat(plan.byKey()).containsOnlyKeys("id", "ssn", "email", "city");
        assertThat(plan.byKey().get("id")).isEqualTo(Target.UNTOUCHED);
        assertThat(plan.byKey().get("email").isMasked()).isFalse();
        assertThat(plan.byKey().get("ssn").isMasked()).isTrue();
        assertThat(plan.byKey().get("city").whole().strategy()).isEqualTo(MaskingStrategy.FULL);
    }

    @Test
    void aPathBelowAMaskedAttributeTakesThatMaskUnderItsOwnKey() {
        for (var sql : List.of("SELECT profile.ssn FROM Users", "SELECT profile['ssn'] FROM Users",
                "SELECT \"profile\".\"ssn\" FROM Users", "SELECT Profile.SSN FROM Users")) {
            var plan = scan(sql);
            assertThat(plan.byKey()).as(sql).hasSize(1);
            var target = plan.byKey().values().iterator().next();
            assertThat(target.whole().strategy()).as(sql).isEqualTo(MaskingStrategy.FULL);
            assertThat(target.whole().policyId()).isNull();
        }
        assertThat(scan("SELECT profile['it''s'] FROM Users").byKey()).containsOnlyKeys("it's");
    }

    @Test
    void theExactPathOfANestedMaskKeepsItsPolicy() {
        var plan = scan("SELECT contact.phone FROM Users");
        assertThat(plan.byKey()).containsOnlyKeys("phone");
        assertThat(plan.byKey().get("phone").whole().strategy()).isEqualTo(MaskingStrategy.HASH);
        assertThat(plan.policyIds()).containsExactly(PHONE_POLICY);
    }

    @Test
    void aPathAboveAMaskIsMaskedInside() {
        var plan = scan("SELECT contact FROM Users");
        var target = plan.byKey().get("contact");
        assertThat(target.whole()).isNull();
        assertThat(target.paths()).hasSize(1);
        assertThat(target.paths().get(0).path()).containsExactly("phone");
        assertThat(target.paths().get(0).mask().strategy()).isEqualTo(MaskingStrategy.HASH);
        assertThat(plan.policyIds()).containsExactly(PHONE_POLICY);

        var deeper = scan("SELECT a.b FROM Users", List.of("a.b.c.d", "users.a.b.e"));
        assertThat(deeper.byKey().get("b").paths()).extracting(path -> path.path())
                .containsExactly(List.of("c", "d"), List.of("e"));
    }

    @Test
    void theOutermostMaskWinsAndADirectiveBeatsARestrictedEntryOnTheSamePath() {
        var inner = new ColumnMaskDirective("profile.ssn", MaskingStrategy.PARTIAL, Map.of(),
                SSN_POLICY);
        var outer = scan("SELECT profile.ssn FROM Users", List.of("profile"), inner);
        assertThat(outer.byKey().get("ssn").whole().strategy()).isEqualTo(MaskingStrategy.FULL);

        var same = scan("SELECT profile.ssn FROM Users", List.of("profile.ssn"), inner);
        assertThat(same.byKey().get("ssn").whole().strategy()).isEqualTo(MaskingStrategy.PARTIAL);
        assertThat(same.policyIds()).containsExactly(SSN_POLICY);

        var first = scan("SELECT ssn FROM Users", List.of(), SSN,
                new ColumnMaskDirective("ssn", MaskingStrategy.HASH, Map.of(), PHONE_POLICY));
        assertThat(first.byKey().get("ssn").whole().strategy()).isEqualTo(MaskingStrategy.PARTIAL);
    }

    // ---- which table ----------------------------------------------------------------------------

    @Test
    void aRefIsReadAsTheMapperReadsItWhateverTableTheStatementReads() {
        // The mapper masks a returned "profile" or "phone" on any table: it anchors on the name
        // within the ref's first three segments and never asks for the table.
        assertThat(scan("SELECT profile.city FROM Accounts").byKey().get("city").whole().strategy())
                .isEqualTo(MaskingStrategy.FULL);
        var phone = scan("SELECT contact.phone FROM Accounts");
        assertThat(phone.byKey().get("phone").whole().strategy()).isEqualTo(MaskingStrategy.HASH);
        assertThat(phone.policyIds()).containsExactly(PHONE_POLICY);
        assertThat(scan("SELECT id, ssn FROM Accounts").byKey().get("ssn").whole().strategy())
                .isEqualTo(MaskingStrategy.PARTIAL);
        assertThat(scan("SELECT contact FROM Accounts").byKey().get("contact").paths()).hasSize(1);
        assertThat(scan("SELECT tags[0], profile.pets[1] FROM Accounts").maskAll()).isTrue();
        // Read from the item's root, the ref is the path Users → profile.
        assertThat(scan("SELECT Users.profile.city FROM Accounts").byKey().get("city").isMasked())
                .isTrue();
        // Two segments of qualification at most, as in the mapper.
        var schema = List.of("prod.Users.profile");
        assertThat(scan("SELECT profile.city FROM Accounts", schema).isNone()).isFalse();
    }

    @Test
    void aLongerQualificationCountsOnlyForATableTheStatementReads() {
        var restricted = List.of("eu.prod.users-v2.secret");
        assertThat(scan("SELECT secret.x FROM \"prod.users-v2\"", restricted).isNone()).isFalse();
        assertThat(scan("SELECT secret.x FROM \"eu.prod.users-v2\"", restricted).isNone())
                .isFalse();
        assertThat(scan("SELECT secret.x FROM Users", restricted)).isSameAs(Plan.NONE);
    }

    @Test
    void aTableTheParserCouldNotNameCountsAsEveryTable() {
        var statement = PARSER.parseStatement("SELECT secret.x FROM Accounts JOIN");
        assertThat(statement.tables()).contains(PartiQlQueryParser.ANY_TABLE);
        assertThat(DynamoDbMaskScan.scan(statement, List.of("eu.prod.users-v2.secret"), List.of())
                .isNone()).isFalse();
    }

    // ---- the whole result -----------------------------------------------------------------------

    @Test
    void anIndexedPathThroughAMaskMasksEverything() {
        for (var sql : List.of("SELECT tags[0] FROM Users", "SELECT id, tags[1].ssn FROM Users",
                "SELECT profile.pets[0] FROM Users", "SELECT history[0].contact.phone FROM Users",
                "SELECT contact[0] FROM Users")) {
            var plan = scan(sql, RESTRICTED, SSN, PHONE,
                    new ColumnMaskDirective("history.contact.phone", MaskingStrategy.HASH, Map.of(),
                            PHONE_POLICY));
            assertThat(plan.maskAll()).as(sql).isTrue();
            assertThat(plan.isNone()).isFalse();
        }
        assertThat(scan("SELECT contact[0] FROM Users").policyIds()).containsExactly(PHONE_POLICY);
    }

    @Test
    void anIndexedPathBesideAMaskIsLeftForTheMapperToMaskAsUnaccounted() {
        var plan = scan("SELECT scores[0], ssn FROM Users");
        assertThat(plan.maskAll()).isFalse();
        assertThat(plan.byKey()).containsOnlyKeys("ssn");
    }

    @Test
    void anythingThatIsNoPathAndNamesAMaskMasksEverything() {
        for (var sql : List.of("SELECT ssn AS x FROM Users", "SELECT ssn x FROM Users",
                "SELECT size(ssn) FROM Users", "SELECT upper(profile.ssn) FROM Users",
                "SELECT ssn || 'x' FROM Users", "SELECT (ssn) FROM Users",
                "SELECT (profile).ssn FROM Users", "SELECT VALUE ssn FROM Users",
                "SELECT ['ssn'] FROM Users", "SELECT {'a': ssn} FROM Users",
                "SELECT CASE WHEN id = 'u1' THEN ssn END FROM Users", "SELECT ssn.* FROM Users",
                "SELECT ALL ALL ssn FROM Users", "SELECT id, -ssn FROM Users")) {
            var plan = scan(sql);
            assertThat(plan.maskAll()).as(sql).isTrue();
            assertThat(plan.policyIds()).as(sql).contains(SSN_POLICY);
        }
    }

    @Test
    void anythingThatIsNoPathAndNamesNoMaskIsUntouched() {
        assertThat(scan("SELECT size(name) FROM Users")).isSameAs(Plan.NONE);
        assertThat(scan("SELECT name AS n FROM Users")).isSameAs(Plan.NONE);
        assertThat(scan("SELECT FROM Users")).isSameAs(Plan.NONE);
    }

    @Test
    void aStarBesideOtherItemsMasksEverything() {
        for (var sql : List.of("SELECT *, id FROM Users", "SELECT id, * FROM Users")) {
            var plan = scan(sql);
            assertThat(plan.maskAll()).as(sql).isTrue();
            assertThat(plan.policyIds()).containsExactlyInAnyOrder(SSN_POLICY, PHONE_POLICY);
        }
    }

    @Test
    void twoItemsUnderOneKeyMaskEverythingWhenEitherIsMasked() {
        assertThat(scan("SELECT ssn, profile.ssn FROM Users").maskAll()).isTrue();
        assertThat(scan("SELECT name, profile.name FROM Users").maskAll()).isTrue();
        assertThat(scan("SELECT profile.name, name FROM Users").maskAll()).isTrue();
        var unmasked = scan("SELECT name, other.name, ssn FROM Users");
        assertThat(unmasked.maskAll()).isFalse();
        assertThat(unmasked.byKey()).containsOnlyKeys("name", "ssn");
    }

    @Test
    void allAndDistinctAreAttributesWhereNoSelectListFollows() {
        var plan = scan("SELECT \"all\", ssn FROM Users");
        assertThat(plan.byKey()).containsOnlyKeys("all", "ssn");
        assertThat(scan("SELECT all.ssn FROM Users", List.of("all")).byKey())
                .containsOnlyKeys("ssn");
        assertThat(scan("SELECT distinct FROM Users", List.of("distinct")).byKey())
                .containsOnlyKeys("distinct");
    }
}
