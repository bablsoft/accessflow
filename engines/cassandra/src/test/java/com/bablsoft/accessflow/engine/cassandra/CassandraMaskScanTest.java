package com.bablsoft.accessflow.engine.cassandra;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import com.bablsoft.accessflow.engine.cassandra.CassandraMaskScan.Plan;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class CassandraMaskScanTest {

    private static final UUID SSN_POLICY = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    private static final UUID EMAIL_POLICY = UUID.fromString("00000000-0000-0000-0000-0000000000b2");
    private static final ColumnMaskDirective SSN = new ColumnMaskDirective(
            "users.ssn", MaskingStrategy.PARTIAL, Map.of("visible_suffix", "4"), SSN_POLICY);
    private static final ColumnMaskDirective EMAIL = new ColumnMaskDirective(
            "email", MaskingStrategy.EMAIL, Map.of(), EMAIL_POLICY);

    private static final CqlQueryParser PARSER = new CqlQueryParser(TestMessages.keyEcho());

    private static Plan scan(String cql, List<String> restricted, ColumnMaskDirective... masks) {
        return CassandraMaskScan.scan(PARSER.parseStatement(cql), restricted, List.of(masks));
    }

    private static Plan scan(String cql) {
        return scan(cql, List.of(), SSN, EMAIL);
    }

    // ---- untouched ------------------------------------------------------------------------------

    @Test
    void aStatementWithNoMasksIsNotScanned() {
        assertThat(scan("SELECT ssn AS x FROM users", List.of())).isSameAs(Plan.NONE);
        assertThat(CassandraMaskScan.scan(PARSER.parseStatement("SELECT ssn AS x FROM users"),
                null, null)).isSameAs(Plan.NONE);
        assertThat(Plan.NONE.isNone()).isTrue();
    }

    @Test
    void blankAndNullEntriesAreIgnored() {
        var plan = CassandraMaskScan.scan(PARSER.parseStatement("SELECT ssn AS x FROM users"),
                Arrays.asList(null, " "), Arrays.asList(null,
                        new ColumnMaskDirective(" ", MaskingStrategy.FULL, Map.of(), SSN_POLICY)));
        assertThat(plan).isSameAs(Plan.NONE);
    }

    @Test
    void aStatementThatReadsNoMaskedColumnIsUntouched() {
        assertThat(scan("SELECT id, name FROM users")).isSameAs(Plan.NONE);
        assertThat(scan("SELECT * FROM users")).isSameAs(Plan.NONE);
        assertThat(scan("SELECT DISTINCT * FROM users")).isSameAs(Plan.NONE);
        assertThat(scan("SELECT count(*) FROM users")).isSameAs(Plan.NONE);
        assertThat(scan("SELECT count(1) AS n FROM users")).isSameAs(Plan.NONE);
    }

    @Test
    void aMaskedColumnOutsideTheSelectListMasksNothing() {
        assertThat(scan("SELECT id FROM users WHERE ssn = 'x' ALLOW FILTERING")).isSameAs(Plan.NONE);
        assertThat(scan("SELECT id FROM users WHERE id = 1 ORDER BY ssn")).isSameAs(Plan.NONE);
        assertThat(scan("SELECT id FROM users GROUP BY ssn")).isSameAs(Plan.NONE);
        assertThat(scan("SELECT id FROM users PER PARTITION LIMIT 1")).isSameAs(Plan.NONE);
    }

    @Test
    void commentsAndStringLiteralsAreNotColumns() {
        assertThat(scan("SELECT id /* ssn */, name -- ssn\n FROM users")).isSameAs(Plan.NONE);
        assertThat(scan("SELECT id, (text) 'ssn' FROM users")).isSameAs(Plan.NONE);
        assertThat(scan("SELECT id, $$ssn$$ FROM users")).isSameAs(Plan.NONE);
    }

    @Test
    void aFunctionNamedLikeAMaskedColumnIsNotTheColumn() {
        assertThat(scan("SELECT ssn(id) FROM users")).isSameAs(Plan.NONE);
        assertThat(scan("SELECT \"ssn\"(id) FROM users")).isSameAs(Plan.NONE);
    }

    @Test
    void aWriteIsNotScanned() {
        assertThat(CassandraMaskScan.scan(
                PARSER.parseStatement("UPDATE users SET ssn = 'x' WHERE id = 1"),
                List.of("ssn"), List.of(SSN))).isSameAs(Plan.NONE);
    }

    // ---- the policy's strategy ------------------------------------------------------------------

    @Test
    void aBareColumnKeepsItsPolicyUnderAnyName() {
        for (var cql : List.of("SELECT ssn FROM users", "SELECT ssn AS x FROM users",
                "SELECT \"ssn\" AS \"X y\" FROM users", "select SSN as phone from USERS",
                "SELECT DISTINCT ssn FROM users", "SELECT ssn /* , */ AS x FROM app.users")) {
            var plan = scan(cql);
            assertThat(plan.maskAll()).as(cql).isFalse();
            assertThat(plan.slots()).as(cql).hasSize(1);
            assertThat(plan.slots().get(0).strategy()).as(cql).isEqualTo(MaskingStrategy.PARTIAL);
            assertThat(plan.slots().get(0).params()).containsEntry("visible_suffix", "4");
            assertThat(plan.slots().get(0).policyIds()).containsExactly(SSN_POLICY);
            assertThat(plan.policyIds()).containsExactly(SSN_POLICY);
        }
    }

    @Test
    void eachItemIsItsOwnSlot() {
        var plan = scan("SELECT id, ssn AS s, name, email FROM users");
        assertThat(plan.slots()).hasSize(4);
        assertThat(plan.slots().get(0)).isNull();
        assertThat(plan.slots().get(1).strategy()).isEqualTo(MaskingStrategy.PARTIAL);
        assertThat(plan.slots().get(2)).isNull();
        assertThat(plan.slots().get(3).strategy()).isEqualTo(MaskingStrategy.EMAIL);
        assertThat(plan.policyIds()).containsExactlyInAnyOrder(SSN_POLICY, EMAIL_POLICY);
    }

    @Test
    void aRestrictedColumnIsFullyMaskedWithNoPolicy() {
        var plan = scan("SELECT profile AS p FROM users", List.of("users.profile"));
        assertThat(plan.slots().get(0).strategy()).isEqualTo(MaskingStrategy.FULL);
        assertThat(plan.slots().get(0).policyIds()).isEmpty();
        assertThat(plan.policyIds()).isEmpty();
    }

    @Test
    void aDirectiveNamingTheTableWinsOverABareOneAndOverARestrictedEntry() {
        var bare = new ColumnMaskDirective("ssn", MaskingStrategy.HASH, Map.of(), EMAIL_POLICY);
        var plan = scan("SELECT ssn AS x FROM users", List.of("ssn"), bare, SSN);
        assertThat(plan.slots().get(0).strategy()).isEqualTo(MaskingStrategy.PARTIAL);
        assertThat(plan.slots().get(0).policyIds()).containsExactly(SSN_POLICY);

        var firstOfTwoBare = scan("SELECT ssn AS x FROM users", List.of("ssn"), bare,
                new ColumnMaskDirective("ssn", MaskingStrategy.EMAIL, Map.of(), null));
        assertThat(firstOfTwoBare.slots().get(0).strategy()).isEqualTo(MaskingStrategy.HASH);
    }

    @Test
    void aDirectiveWithNoPolicyIdRecordsNone() {
        var plan = scan("SELECT ssn AS x FROM users", List.of(),
                new ColumnMaskDirective("ssn", MaskingStrategy.HASH, Map.of(), null));
        assertThat(plan.slots().get(0).policyIds()).isEmpty();
    }

    // ---- computed: *** --------------------------------------------------------------------------

    @Test
    void aValueComputedFromAMaskedColumnIsFullyMasked() {
        for (var cql : List.of(
                "SELECT CAST(ssn AS text) FROM users",
                "SELECT toJson(ssn) AS ssn FROM users",
                "SELECT blobAsText(textAsBlob(ssn)) FROM users",
                "SELECT app.reveal(ssn) FROM users",
                "SELECT min(ssn) FROM users",
                "SELECT count(ssn) FROM users",
                "SELECT writetime(ssn) FROM users",
                "SELECT ttl(ssn) FROM users",
                "SELECT ssn.field FROM users",
                "SELECT ssn['k'] FROM users",
                "SELECT ssn['a'..'b'] FROM users",
                "SELECT (ssn) FROM users",
                "SELECT (text) ssn FROM users",
                "SELECT (id, ssn) FROM users",
                "SELECT [ssn] FROM users",
                "SELECT {ssn} FROM users",
                "SELECT {id: ssn} FROM users",
                "SELECT -ssn FROM users",
                "SELECT ssn + 1 AS x FROM users")) {
            var plan = scan(cql);
            assertThat(plan.maskAll()).as(cql).isFalse();
            assertThat(plan.slots()).as(cql).hasSize(1);
            assertThat(plan.slots().get(0).strategy()).as(cql).isEqualTo(MaskingStrategy.FULL);
            assertThat(plan.slots().get(0).policyIds()).as(cql).containsExactly(SSN_POLICY);
        }
    }

    @Test
    void aComputedItemMasksOnlyItsOwnSlot() {
        var plan = scan("SELECT id, toJson(ssn) AS j, name FROM users");
        assertThat(plan.slots()).hasSize(3);
        assertThat(plan.slots().get(0)).isNull();
        assertThat(plan.slots().get(1).strategy()).isEqualTo(MaskingStrategy.FULL);
        assertThat(plan.slots().get(2)).isNull();
    }

    @Test
    void aComputedItemCarriesEveryPolicyItReads() {
        var plan = scan("SELECT (ssn, email) FROM users");
        assertThat(plan.slots().get(0).policyIds())
                .containsExactlyInAnyOrder(SSN_POLICY, EMAIL_POLICY);
    }

    // ---- SELECT JSON ----------------------------------------------------------------------------

    @Test
    void selectJsonIsOneFullyMaskedColumnWhenItCarriesAMaskedOne() {
        for (var cql : List.of("SELECT JSON ssn FROM users", "SELECT JSON id, ssn AS x FROM users",
                "SELECT JSON id, toJson(ssn) FROM users", "SELECT JSON * FROM users",
                "SELECT JSON DISTINCT ssn FROM users", "select json \"ssn\" from users")) {
            var plan = scan(cql);
            assertThat(plan.maskAll()).as(cql).isFalse();
            assertThat(plan.slots()).as(cql).hasSize(1);
            assertThat(plan.slots().get(0).strategy()).as(cql).isEqualTo(MaskingStrategy.FULL);
            assertThat(plan.policyIds()).as(cql).contains(SSN_POLICY);
        }
    }

    @Test
    void selectJsonOverUnmaskedColumnsIsUntouched() {
        assertThat(scan("SELECT JSON id, name FROM users")).isSameAs(Plan.NONE);
        assertThat(scan("SELECT JSON * FROM accounts", List.of(), SSN)).isSameAs(Plan.NONE);
    }

    @Test
    void jsonAndDistinctAreColumnsWhereNoSelectListFollows() {
        assertThat(scan("SELECT json FROM users")).isSameAs(Plan.NONE);
        assertThat(scan("SELECT distinct FROM users")).isSameAs(Plan.NONE);
        var plan = scan("SELECT json, distinct AS d, ssn FROM users");
        assertThat(plan.slots()).hasSize(3);
        assertThat(plan.slots().get(0)).isNull();
        assertThat(plan.slots().get(1)).isNull();
        assertThat(plan.slots().get(2).strategy()).isEqualTo(MaskingStrategy.PARTIAL);
        var masked = scan("SELECT json AS j FROM users", List.of("json"));
        assertThat(masked.slots()).hasSize(1);
        assertThat(masked.slots().get(0).strategy()).isEqualTo(MaskingStrategy.FULL);
    }

    @Test
    void anAmbiguousKeywordStaysInTheFirstItem() {
        // The server reads JSON mode over the literal [0]; read as a column, it is an element of it.
        var asColumn = scan("SELECT json[0] FROM users", List.of("json"));
        assertThat(asColumn.slots()).hasSize(1);
        assertThat(asColumn.slots().get(0).strategy()).isEqualTo(MaskingStrategy.FULL);
        // Two items here, one column there: the mapper masks all on the mismatch.
        assertThat(scan("SELECT json[0], ssn FROM users").slots()).hasSize(2);
        for (var cql : List.of("SELECT json (ssn) FROM users", "SELECT distinct (ssn) FROM users",
                "SELECT json - ssn FROM users")) {
            var plan = scan(cql);
            assertThat(plan.slots()).as(cql).hasSize(1);
            assertThat(plan.slots().get(0).strategy()).as(cql).isEqualTo(MaskingStrategy.FULL);
        }
        assertThat(scan("SELECT json * 2 FROM users")).isSameAs(Plan.NONE);
    }

    // ---- the whole result -----------------------------------------------------------------------

    @Test
    void aStarAmongOtherItemsMasksEverything() {
        for (var cql : List.of("SELECT *, id FROM users", "SELECT id, * FROM users",
                "SELECT JSON *, id FROM users")) {
            var plan = scan(cql);
            assertThat(plan.maskAll()).as(cql).isTrue();
            assertThat(plan.isNone()).isFalse();
            assertThat(plan.policyIds()).containsExactlyInAnyOrder(SSN_POLICY, EMAIL_POLICY);
        }
    }

    // ---- which table ----------------------------------------------------------------------------

    @Test
    void anItemNamingAMaskedColumnIsMaskedWhateverTableTheStatementReads() {
        // The mapper masks a returned column named ssn on any table; an alias must not slip that.
        for (var cql : List.of("SELECT ssn AS x FROM accounts", "SELECT ssn AS x FROM app.accounts",
                "SELECT ssn AS x FROM other.users", "SELECT ssn AS x FROM users_by_ssn")) {
            var plan = scan(cql, List.of(), SSN);
            assertThat(plan.slots()).as(cql).hasSize(1);
            assertThat(plan.slots().get(0).strategy()).as(cql).isEqualTo(MaskingStrategy.PARTIAL);
            assertThat(plan.policyIds()).as(cql).containsExactly(SSN_POLICY);
        }
        var computed = scan("SELECT toJson(ssn) FROM accounts", List.of(), SSN);
        assertThat(computed.slots().get(0).strategy()).isEqualTo(MaskingStrategy.FULL);
        assertThat(computed.policyIds()).containsExactly(SSN_POLICY);
        var json = scan("SELECT JSON id, ssn FROM accounts", List.of("app.users.ssn"));
        assertThat(json.slots()).hasSize(1);
        assertThat(json.slots().get(0).strategy()).isEqualTo(MaskingStrategy.FULL);
    }

    @Test
    void aFormThatNamesNoColumnIsMaskedOnlyWhenTheStatementReadsTheRefsTable() {
        assertThat(scan("SELECT JSON * FROM accounts", List.of(), SSN)).isSameAs(Plan.NONE);
        assertThat(scan("SELECT JSON * FROM app.accounts", List.of("users.ssn")))
                .isSameAs(Plan.NONE);
        assertThat(scan("SELECT *, id FROM accounts", List.of(), SSN)).isSameAs(Plan.NONE);
        for (var cql : List.of("SELECT JSON * FROM users", "SELECT JSON * FROM app.users",
                "SELECT JSON * FROM \"users\"", "SELECT JSON * FROM \"Users\"")) {
            var plan = scan(cql, List.of(), SSN);
            assertThat(plan.slots()).as(cql).hasSize(1);
            assertThat(plan.policyIds()).as(cql).containsExactly(SSN_POLICY);
        }
        assertThat(scan("SELECT *, id FROM users", List.of(), SSN).maskAll()).isTrue();
        // A * beside an item that names the column is masked on any table.
        var named = scan("SELECT *, ssn FROM accounts", List.of(), SSN);
        assertThat(named.maskAll()).isTrue();
        assertThat(named.policyIds()).containsExactly(SSN_POLICY);
    }

    @Test
    void aRefNamingAKeyspaceCoversThatKeyspaceAndUnqualifiedTables() {
        var restricted = List.of("app.users.ssn");
        assertThat(scan("SELECT JSON * FROM app.users", restricted).isNone()).isFalse();
        assertThat(scan("SELECT JSON * FROM users", restricted).isNone()).isFalse();
        assertThat(scan("SELECT JSON * FROM other.users", restricted)).isSameAs(Plan.NONE);
        assertThat(scan("SELECT JSON * FROM app.accounts", restricted)).isSameAs(Plan.NONE);
        // Only the last three segments are read.
        assertThat(scan("SELECT JSON * FROM app.users", List.of("cluster.app.users.ssn")).isNone())
                .isFalse();
    }

    @Test
    void theBaseTableOfAViewCountsAsReadWhenTheExecutorNamesIt() {
        var statement = PARSER.parseStatement("SELECT JSON * FROM users_by_ssn");
        assertThat(CassandraMaskScan.scan(statement, List.of(), List.of(SSN))).isSameAs(Plan.NONE);
        var plan = CassandraMaskScan.scan(statement, Set.of("users_by_ssn", "app.users"),
                List.of(), List.of(SSN));
        assertThat(plan.slots()).hasSize(1);
        assertThat(plan.slots().get(0).strategy()).isEqualTo(MaskingStrategy.FULL);
        assertThat(plan.policyIds()).containsExactly(SSN_POLICY);
    }

    @Test
    void aBareRefAppliesToEveryTable() {
        assertThat(scan("SELECT email AS e FROM accounts").slots().get(0).strategy())
                .isEqualTo(MaskingStrategy.EMAIL);
        assertThat(scan("SELECT JSON * FROM accounts").policyIds()).containsExactly(EMAIL_POLICY);
    }

    @Test
    void aTableTheParserCouldNotNameCountsAsEveryTable() {
        var statement = PARSER.parseStatement("SELECT JSON * FROM accounts JOIN");
        assertThat(statement.tables()).contains(CqlQueryParser.ANY_TABLE);
        var plan = CassandraMaskScan.scan(statement, List.of(), List.of(SSN));
        assertThat(plan.slots().get(0).strategy()).isEqualTo(MaskingStrategy.FULL);
    }
}
