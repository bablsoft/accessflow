package com.bablsoft.accessflow.proxy.internal.dryrun;

import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryDryRunResult;
import com.bablsoft.accessflow.core.api.QueryPlanNode;
import com.bablsoft.accessflow.core.api.QueryType;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import static com.bablsoft.accessflow.proxy.internal.dryrun.BoundValueRedactor.MARKER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class DryRunPlannerTest {

    private final Clock clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);

    /** A dialect without its own override, planning with the values bound and inlined. */
    private final DryRunPlanner planner = new DryRunPlanner() {
        @Override
        public Set<DbType> supportedTypes() {
            return Set.of(DbType.ORACLE);
        }

        @Override
        public QueryDryRunResult plan(DryRunPlanRequest request) {
            var node = new QueryPlanNode("TABLE ACCESS", "USERS", 2.0, 3.0,
                    "\"EMAIL\"='dana@acme.example'");
            return QueryDryRunResult.of("oracle", request.queryType(), 2L, node,
                    "TABLE ACCESS FULL USERS filter(\"EMAIL\"='dana@acme.example')",
                    request.appliedRowSecurityPolicyIds(), request.elapsed());
        }
    };

    @Test
    void theDefaultMasksEachBoundValueInThePlanText() throws Exception {
        var request = new DryRunPlanRequest(mock(Connection.class), "SELECT * FROM users",
                List.of("dana@acme.example"), QueryType.SELECT, "oracle", Duration.ofSeconds(5),
                Set.of(), clock.instant(), clock);

        var result = planner.planWithoutBoundValues(request);

        assertThat(result.plan().detail()).isEqualTo("\"EMAIL\"='" + MARKER + "'");
        assertThat(result.rawPlan())
                .isEqualTo("TABLE ACCESS FULL USERS filter(\"EMAIL\"='" + MARKER + "')");
        assertThat(result.estimatedRows()).isEqualTo(2L);
        assertThat(result.plan().estimatedCost()).isEqualTo(3.0);
    }
}
