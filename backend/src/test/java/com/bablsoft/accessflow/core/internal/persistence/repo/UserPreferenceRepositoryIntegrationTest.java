package com.bablsoft.accessflow.core.internal.persistence.repo;

import com.bablsoft.accessflow.EscalationFixtures;
import com.bablsoft.accessflow.TestcontainersConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The {@code user_preferences} table (#1503) against real PostgreSQL. */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class UserPreferenceRepositoryIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-12-29T12:00:00.123456Z");

    @Autowired UserPreferenceRepository repository;
    @Autowired JdbcTemplate jdbc;
    // The only TransactionTemplate bean belongs to the audit data source.
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired ObjectMapper objectMapper;

    private UUID userId;

    @BeforeEach
    void setUp() {
        EscalationFixtures.cleanup(jdbc);
        userId = EscalationFixtures.user(jdbc, EscalationFixtures.organization(jdbc));
    }

    @AfterEach
    void tearDown() {
        EscalationFixtures.cleanup(jdbc);
    }

    @Test
    void createsAnEmptyDocumentOnceAndNeverOverwritesOne() {
        assertThat(insertIfAbsent(userId)).isEqualTo(1);
        var created = repository.findById(userId).orElseThrow();
        assertThat(created.getDocument()).isEqualTo("{}");
        assertThat(created.getUpdatedAt()).isNotNull();

        save("{\"ui.theme\":\"dark\"}");

        assertThat(insertIfAbsent(userId)).isZero();
        assertThat(repository.findById(userId).orElseThrow().getDocument()).contains("dark");
    }

    @Test
    void doesNothingForAUserWhoDoesNotExist() {
        var unknown = UUID.randomUUID();

        assertThat(insertIfAbsent(unknown)).isZero();
        assertThat(repository.findById(unknown)).isEmpty();
    }

    @Test
    void keepsNestedValuesAndTheirNulls() {
        var document = """
                {"ui.theme":"dark","dashboard.layout":{"order":["b","a"],"size":null,"nested":{"n":1.5,"on":false}}}""";
        insertIfAbsent(userId);

        save(document);

        var stored = repository.findById(userId).orElseThrow();
        assertThat(objectMapper.readTree(stored.getDocument())).isEqualTo(objectMapper.readTree(document));
        assertThat(stored.getUpdatedAt()).isEqualTo(NOW);
        assertThat(jdbc.queryForObject("SELECT jsonb_typeof(document) FROM user_preferences WHERE user_id = ?",
                String.class, userId)).isEqualTo("object");
    }

    @Test
    void deletingTheUserDeletesTheDocument() {
        insertIfAbsent(userId);

        jdbc.update("DELETE FROM users WHERE id = ?", userId);

        assertThat(repository.findById(userId)).isEmpty();
    }

    private int insertIfAbsent(UUID id) {
        return new TransactionTemplate(transactionManager).execute(status -> repository.insertIfAbsent(id));
    }

    private void save(String document) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            var entity = repository.findByUserIdForUpdate(userId).orElseThrow();
            entity.setDocument(document);
            entity.setUpdatedAt(NOW);
        });
    }
}
