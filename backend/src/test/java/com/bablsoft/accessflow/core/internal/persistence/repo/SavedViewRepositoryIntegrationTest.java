package com.bablsoft.accessflow.core.internal.persistence.repo;

import com.bablsoft.accessflow.EscalationFixtures;
import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.internal.persistence.entity.SavedViewEntity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The {@code saved_views} table (#1505) against real PostgreSQL. */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class SavedViewRepositoryIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-12-30T12:00:00.123456Z");

    @Autowired SavedViewRepository repository;
    @Autowired JdbcTemplate jdbc;
    // The only TransactionTemplate bean belongs to the audit data source.
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired ObjectMapper objectMapper;

    private UUID alice;
    private UUID bob;

    @BeforeEach
    void setUp() {
        EscalationFixtures.cleanup(jdbc);
        var organization = EscalationFixtures.organization(jdbc);
        alice = EscalationFixtures.user(jdbc, organization);
        bob = EscalationFixtures.user(jdbc, organization);
    }

    @AfterEach
    void tearDown() {
        EscalationFixtures.cleanup(jdbc);
    }

    @Test
    void aNameIsUniquePerUserAndListWithoutRegardToCase() {
        insert(alice, "queries", "Failed", false);
        insert(alice, "audit_log", "Failed", false);
        insert(bob, "queries", "Failed", false);

        assertThatThrownBy(() -> insert(alice, "queries", "FAILED", false))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uq_saved_views_user_list_name");
    }

    @Test
    void aListHasOneDefaultPerUser() {
        insert(alice, "queries", "a", true);
        insert(alice, "queries", "b", false);
        insert(alice, "queries", "c", false);
        insert(alice, "audit_log", "a", true);
        insert(bob, "queries", "a", true);

        assertThatThrownBy(() -> insert(alice, "queries", "d", true))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uq_saved_views_user_list_default");
    }

    @Test
    void clearDefaultTouchesOnlyTheOtherViewsOfTheList() {
        var cleared = insert(alice, "queries", "a", true);
        var otherList = insert(alice, "audit_log", "a", true);
        var otherUser = insert(bob, "queries", "a", true);

        assertThat(clearDefault(alice, "queries", cleared)).isZero();
        assertThat(isDefault(cleared)).isTrue();

        assertThat(clearDefault(alice, "queries", UUID.randomUUID())).isEqualTo(1);
        assertThat(isDefault(cleared)).isFalse();
        assertThat(isDefault(otherList)).isTrue();
        assertThat(isDefault(otherUser)).isTrue();
    }

    @Test
    void isNameTakenIgnoresCaseAndTheViewItself() {
        var id = insert(alice, "queries", "Failed", false);

        assertThat(repository.isNameTaken(alice, "queries", "failed", UUID.randomUUID())).isTrue();
        assertThat(repository.isNameTaken(alice, "queries", "failed", id)).isFalse();
        assertThat(repository.isNameTaken(alice, "audit_log", "failed", UUID.randomUUID())).isFalse();
        assertThat(repository.isNameTaken(bob, "queries", "failed", UUID.randomUUID())).isFalse();
    }

    @Test
    void readsOneUsersListOrderedByNameWithoutRegardToCase() {
        insert(alice, "queries", "beta", false);
        insert(alice, "queries", "Gamma", false);
        insert(alice, "queries", "Alpha", false);
        insert(alice, "audit_log", "other list", false);
        var foreign = insert(bob, "queries", "other user", false);

        assertThat(repository.findAllOfList(alice, "queries")).extracting(SavedViewEntity::getName)
                .containsExactly("Alpha", "beta", "Gamma");
        assertThat(repository.countByUserIdAndListKey(alice, "queries")).isEqualTo(3);
        assertThat(repository.findByIdAndUserId(foreign, alice)).isEmpty();
        assertThat(repository.findByIdAndUserId(foreign, bob)).isPresent();
    }

    @Test
    void keepsNestedValuesAndTheirNulls() {
        var state = """
                {"v":1,"filters":{"status":"FAILED","q":null},"hidden_columns":["a",null],"n":1.5}""";
        var entity = view(alice, "queries", "a", false);
        entity.setState(state);
        repository.saveAndFlush(entity);

        var stored = repository.findById(entity.getId()).orElseThrow();
        assertThat(objectMapper.readTree(stored.getState())).isEqualTo(objectMapper.readTree(state));
        assertThat(stored.getUpdatedAt()).isEqualTo(NOW);
        assertThat(jdbc.queryForObject("SELECT jsonb_typeof(state) FROM saved_views WHERE id = ?",
                String.class, entity.getId())).isEqualTo("object");
    }

    @Test
    void deletingTheUserDeletesTheirViews() {
        var gone = insert(alice, "queries", "a", false);
        var kept = insert(bob, "queries", "a", false);

        jdbc.update("DELETE FROM users WHERE id = ?", alice);

        assertThat(repository.findById(gone)).isEmpty();
        assertThat(repository.findById(kept)).isPresent();
    }

    private int clearDefault(UUID userId, String listKey, UUID exceptId) {
        return new TransactionTemplate(transactionManager)
                .execute(status -> repository.clearDefault(userId, listKey, exceptId));
    }

    private boolean isDefault(UUID id) {
        return repository.findById(id).orElseThrow().isDefaultView();
    }

    private UUID insert(UUID userId, String listKey, String name, boolean isDefault) {
        return repository.saveAndFlush(view(userId, listKey, name, isDefault)).getId();
    }

    private static SavedViewEntity view(UUID userId, String listKey, String name, boolean isDefault) {
        var entity = new SavedViewEntity();
        entity.setId(UUID.randomUUID());
        entity.setUserId(userId);
        entity.setListKey(listKey);
        entity.setName(name);
        entity.setState("{}");
        entity.setDefaultView(isDefault);
        entity.setCreatedAt(NOW);
        entity.setUpdatedAt(NOW);
        return entity;
    }
}
