package com.bablsoft.accessflow.engine.cassandra;

import com.datastax.oss.driver.api.core.DriverTimeoutException;
import com.datastax.oss.driver.api.core.servererrors.InvalidQueryException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class CassandraQueryExecutorTest {

    private static String refused(String serverMessage, String... splicedColumns) {
        return CassandraQueryExecutor.columnOfRefusedPolicyRelation(
                new InvalidQueryException(null, serverMessage), Set.of(splicedColumns));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "tenant_id cannot be restricted by more than one relation if it includes an Equal",
            "tenant_id cannot be restricted by more than one relation if it includes a IN",
            "Column \"tenant_id\" cannot be restricted by both an equality and an inequality relation",
            "More than one restriction was found for the start bound on tenant_id",
            "More than one restriction was found for the end bound on tenant_id",
            "TENANT_ID cannot be restricted by more than one relation if it includes an Equal"
    })
    void aRefusalOfASecondRelationOnAPolicyColumnNamesThatColumn(String serverMessage) {
        assertThat(refused(serverMessage, "tenant_id")).isEqualTo("tenant_id");
    }

    @Test
    void theColumnIsReportedInItsCanonicalForm() {
        assertThat(refused("Region cannot be restricted by more than one relation if it includes "
                + "an Equal", "tenant_id", "Region")).isEqualTo("Region");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            // another column of the statement, restricted twice by the submitter
            "id cannot be restricted by more than one relation if it includes an Equal",
            // a column whose name only contains the policy column's
            "old_tenant_id cannot be restricted by more than one relation if it includes an Equal",
            "tenant_id2 cannot be restricted by more than one relation if it includes an Equal",
            // any other refusal that happens to name the column
            "Undefined column name tenant_id in table app.users",
            "Cannot execute this query as it might involve data filtering"
    })
    void anyOtherServerRefusalIsNotAttributedToThePolicy(String serverMessage) {
        assertThat(refused(serverMessage, "tenant_id")).isNull();
    }

    @Test
    void nothingIsAttributedWhenNoRelationWasAppended() {
        assertThat(refused("tenant_id cannot be restricted by more than one relation if it "
                + "includes an Equal")).isNull();
    }

    @Test
    void onlyAnInvalidQueryIsRead() {
        var timeout = new DriverTimeoutException(
                "tenant_id cannot be restricted by more than one relation");

        assertThat(CassandraQueryExecutor.columnOfRefusedPolicyRelation(timeout,
                Set.of("tenant_id"))).isNull();
    }

    @Test
    void aColumnNameWithRegexCharactersIsMatchedLiterally() {
        assertThat(refused("my.col cannot be restricted by more than one relation if it includes "
                + "an Equal", "my.col")).isEqualTo("my.col");
        assertThat(refused("myXcol cannot be restricted by more than one relation if it includes "
                + "an Equal", "my.col")).isNull();
    }
}
