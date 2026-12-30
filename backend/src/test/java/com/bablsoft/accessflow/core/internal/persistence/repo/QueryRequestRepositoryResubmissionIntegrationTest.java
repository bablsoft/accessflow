package com.bablsoft.accessflow.core.internal.persistence.repo;

import com.bablsoft.accessflow.EscalationFixtures;
import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.ResubmissionSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The #1456 resubmission link on {@code query_requests}, against real PostgreSQL. */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class QueryRequestRepositoryResubmissionIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-12-29T12:00:00Z");

    @Autowired QueryRequestRepository repository;
    @Autowired JdbcTemplate jdbc;

    private UUID datasourceId;
    private UUID submitter;

    @BeforeEach
    void setUp() {
        EscalationFixtures.cleanup(jdbc);
        var organizationId = EscalationFixtures.organization(jdbc);
        submitter = EscalationFixtures.user(jdbc, organizationId);
        datasourceId = EscalationFixtures.datasource(jdbc, organizationId,
                EscalationFixtures.reviewPlan(jdbc, organizationId, null, null));
    }

    @AfterEach
    void tearDown() {
        EscalationFixtures.cleanup(jdbc);
    }

    @Test
    void readsTheOriginalAndTheNewestResubmission() {
        var original = query(NOW.minusSeconds(300), null);
        jdbc.update("UPDATE query_requests SET status = 'REJECTED'::query_status WHERE id = ?", original);
        // Inserted newest first, so insertion order cannot pass for the sort.
        var newest = query(NOW, original);
        query(NOW.minusSeconds(60), original);

        assertThat(repository.findById(newest).orElseThrow().getResubmissionOfId()).isEqualTo(original);
        assertThat(repository.findResubmissionSource(original))
                .contains(new ResubmissionSource(original, QueryStatus.REJECTED));
        assertThat(repository.findNewestResubmissionId(original)).contains(newest);
        assertThat(repository.findNewestResubmissionId(newest)).isEmpty();
    }

    @Test
    void deletingTheOriginalKeepsTheResubmissionAndClearsTheLink() {
        var original = query(NOW.minusSeconds(300), null);
        var resubmission = query(NOW, original);

        jdbc.update("DELETE FROM query_requests WHERE id = ?", original);

        assertThat(repository.findById(resubmission).orElseThrow().getResubmissionOfId()).isNull();
    }

    private UUID query(Instant createdAt, UUID resubmissionOf) {
        var id = EscalationFixtures.pendingQuery(jdbc, datasourceId, submitter, createdAt, null);
        jdbc.update("UPDATE query_requests SET resubmission_of_id = ? WHERE id = ?", resubmissionOf, id);
        return id;
    }
}
