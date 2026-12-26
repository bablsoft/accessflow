package com.bablsoft.accessflow.changeledger.internal;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.changeledger.api.DataChangeEntryState;
import com.bablsoft.accessflow.changeledger.internal.persistence.entity.ChangeLedgerSettingsEntity;
import com.bablsoft.accessflow.changeledger.internal.persistence.entity.DataChangeEntryEntity;
import com.bablsoft.accessflow.changeledger.internal.persistence.entity.DataChangeRowChunkEntity;
import com.bablsoft.accessflow.changeledger.internal.persistence.repo.ChangeLedgerSettingsRepository;
import com.bablsoft.accessflow.changeledger.internal.persistence.repo.DataChangeEntryRepository;
import com.bablsoft.accessflow.changeledger.internal.persistence.repo.DataChangeRowChunkRepository;
import com.bablsoft.accessflow.core.api.DataChangeOrigin;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.proxy.api.DataChange;
import com.bablsoft.accessflow.proxy.api.DataChangeAfterState;
import com.bablsoft.accessflow.proxy.api.DataChangeOperation;
import com.bablsoft.accessflow.proxy.api.DataChangePolicy;
import com.bablsoft.accessflow.proxy.api.DataChangeRecorder;
import com.bablsoft.accessflow.proxy.api.DataChangeSet;
import com.bablsoft.accessflow.proxy.api.DataChangeUnrecordedReason;
import com.bablsoft.accessflow.proxy.api.UnrecordedDataChange;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class DefaultDataChangeRecorderIntegrationTest {

    @Autowired DataChangeRecorder recorder;
    @Autowired ChangeLedgerSettingsRepository settingsRepository;
    @Autowired DataChangeEntryRepository entryRepository;
    @Autowired DataChangeRowChunkRepository chunkRepository;
    @Autowired DataChangeRowStore rowStore;
    @Autowired PlatformTransactionManager transactionManager;

    private final UUID organizationId = UUID.randomUUID();
    private final UUID datasourceId = UUID.randomUUID();

    @BeforeEach
    @AfterEach
    void cleanup() {
        entryRepository.deleteAll();
        settingsRepository.deleteAll();
    }

    private void settings(boolean enabled, int retentionDays) {
        var settings = new ChangeLedgerSettingsEntity();
        settings.setId(UUID.randomUUID());
        settings.setOrganizationId(organizationId);
        settings.setDatasourceId(datasourceId);
        settings.setEnabled(enabled);
        settings.setMaxRows(50);
        settings.setRetentionDays(retentionDays);
        settings.setRejectUnrecordable(false);
        settings.setCreatedAt(Instant.EPOCH);
        settings.setUpdatedAt(Instant.EPOCH);
        settingsRepository.save(settings);
    }

    private static DataChange update(int index) {
        return new DataChange(index, "public.users", DataChangeOperation.UPDATE, List.of("id"),
                DataChangeAfterState.RECORDED,
                List.of(new DataChange.Column("id", false), new DataChange.Column("email", true)),
                List.of(new DataChange.Row(List.of("1", "***.com"), Arrays.asList("1", null), List.of(1))));
    }

    private DataChangeSet changeSet(DataChangeOrigin.Kind kind, UUID id) {
        return new DataChangeSet(new DataChangeOrigin(organizationId, kind, id), datasourceId,
                DbType.POSTGRESQL, List.of(update(0), new DataChange(1, "users", DataChangeOperation.DELETE,
                List.of(), DataChangeAfterState.DELETED, List.of(new DataChange.Column("id", false)),
                List.of(new DataChange.Row(List.of("2"), null, List.of())))), List.of());
    }

    private List<DataChangeEntryEntity> entries() {
        return entryRepository.findAll().stream()
                .sorted(Comparator.comparingInt(DataChangeEntryEntity::getStatementIndex)).toList();
    }

    @Test
    void onlyAnEnabledDatasourceHasAPolicy() {
        assertThat(recorder.policyFor(datasourceId)).isEmpty();
        settings(false, 30);
        assertThat(recorder.policyFor(datasourceId)).isEmpty();
        settingsRepository.deleteAll();
        settings(true, 30);
        assertThat(recorder.policyFor(datasourceId)).contains(new DataChangePolicy(50, false));
    }

    @Test
    void preparesOneEncryptedRowPerStatementAndConfirmsThemTogether() {
        settings(true, 30);
        var queryId = UUID.randomUUID();
        var changeSet = changeSet(DataChangeOrigin.Kind.QUERY_REQUEST, queryId);

        var id = recorder.prepare(changeSet);

        var stored = entries();
        assertThat(stored).hasSize(2).allSatisfy(entry -> {
            assertThat(entry.getChangeSetId()).isEqualTo(id);
            assertThat(entry.getOrganizationId()).isEqualTo(organizationId);
            assertThat(entry.getQueryRequestId()).isEqualTo(queryId);
            assertThat(entry.getRequestGroupItemId()).isNull();
            assertThat(entry.getState()).isEqualTo(DataChangeEntryState.PENDING);
            assertThat(entry.getExpiresAt()).isEqualTo(entry.getCapturedAt().plus(Duration.ofDays(30)));
        });
        var first = stored.getFirst();
        assertThat(first.getTableName()).isEqualTo("public.users");
        assertThat(first.getRowCount()).isEqualTo(1);
        assertThat(first.getPrimaryKeyColumns()).containsExactly("id");
        assertThat(first.getColumnNames()).containsExactly("id", "email");
        assertThat(first.getMaskedColumns()).containsExactly("email");
        assertThat(first.getUnrecordedReason()).isNull();
        assertThat(chunkRepository.findCovering(first.getId(), 0, 1)).singleElement()
                .satisfies(chunk -> assertThat(chunk.getRowsEncrypted()).doesNotContain(".com"));
        assertThat(rowStore.load(first.getId(), 0, 10)).isEqualTo(update(0).rows());

        recorder.confirm(id);
        assertThat(entries()).extracting(DataChangeEntryEntity::getState)
                .containsOnly(DataChangeEntryState.COMMITTED);

        recorder.discard(id);
        assertThat(entries()).as("a confirmed set is never discarded").hasSize(2);
    }

    @Test
    void aStatementThatWasNotRecordedKeepsItsReason() {
        recorder.prepare(new DataChangeSet(new DataChangeOrigin(organizationId,
                DataChangeOrigin.Kind.QUERY_REQUEST, UUID.randomUUID()), datasourceId, DbType.MYSQL,
                List.of(), List.of(new UnrecordedDataChange(3, "users", DataChangeOperation.DELETE,
                20_000, DataChangeUnrecordedReason.TOO_MANY_ROWS))));

        assertThat(entries()).singleElement().satisfies(entry -> {
            assertThat(entry.getStatementIndex()).isEqualTo(3);
            assertThat(entry.getTableName()).isEqualTo("users");
            assertThat(entry.getOperation()).isEqualTo(DataChangeOperation.DELETE);
            assertThat(entry.getRowCount()).isEqualTo(20_000);
            assertThat(entry.getUnrecordedReason()).isEqualTo(DataChangeUnrecordedReason.TOO_MANY_ROWS);
            assertThat(entry.getAfterState()).isNull();
            assertThat(entry.getColumnNames()).isEmpty();
        });
        assertThat(chunkRepository.count()).isZero();
    }

    @Test
    void rowsAreReadBackFromTheChunksThatHoldThem() {
        var rows = IntStream.range(0, 250).mapToObj(i -> new DataChange.Row(
                List.of(String.valueOf(i)), null, List.of())).toList();
        recorder.prepare(new DataChangeSet(new DataChangeOrigin(organizationId,
                DataChangeOrigin.Kind.QUERY_REQUEST, UUID.randomUUID()), datasourceId, DbType.MYSQL,
                List.of(new DataChange(0, "users", DataChangeOperation.DELETE, List.of(),
                        DataChangeAfterState.DELETED, List.of(new DataChange.Column("id", false)), rows)),
                List.of()));
        var id = entries().getFirst().getId();

        assertThat(chunkRepository.findCovering(id, 0, 250))
                .extracting(DataChangeRowChunkEntity::getFirstRow).containsExactly(0, 100, 200);
        assertThat(chunkRepository.findCovering(id, 100, 200)).hasSize(1);
        assertThat(rowStore.load(id, 95, 205)).isEqualTo(rows.subList(95, 205));
        assertThat(rowStore.load(id, 240, 260)).isEqualTo(rows.subList(240, 250));
    }

    @Test
    void largeRowsGetSmallerChunks() {
        var value = "x".repeat((int) DataChangeRowStore.MAX_CHUNK_CHARS / 2);
        var row = new DataChange.Row(List.of(value), null, List.of());
        recorder.prepare(new DataChangeSet(new DataChangeOrigin(organizationId,
                DataChangeOrigin.Kind.QUERY_REQUEST, UUID.randomUUID()), datasourceId, DbType.MYSQL,
                List.of(new DataChange(0, "users", DataChangeOperation.DELETE, List.of(),
                        DataChangeAfterState.DELETED, List.of(new DataChange.Column("doc", false)),
                        List.of(row, row, row))), List.of()));

        assertThat(chunkRepository.findCovering(entries().getFirst().getId(), 0, 3))
                .extracting(DataChangeRowChunkEntity::getRowCount).containsExactly(2, 1);
    }

    @Test
    void discardRemovesOnlyItsOwnSet() {
        var groupItem = UUID.randomUUID();
        var kept = recorder.prepare(changeSet(DataChangeOrigin.Kind.REQUEST_GROUP_ITEM, groupItem));
        var dropped = recorder.prepare(changeSet(DataChangeOrigin.Kind.QUERY_REQUEST, UUID.randomUUID()));

        recorder.discard(dropped);

        assertThat(entries()).hasSize(2).allSatisfy(entry -> {
            assertThat(entry.getChangeSetId()).isEqualTo(kept);
            assertThat(entry.getRequestGroupItemId()).isEqualTo(groupItem);
            assertThat(entry.getQueryRequestId()).isNull();
        });
        assertThat(chunkRepository.count()).as("one per kept entry").isEqualTo(2);
    }

    @Test
    void aPreparedSetOutlivesTheCallersRollback() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            recorder.prepare(changeSet(DataChangeOrigin.Kind.QUERY_REQUEST, UUID.randomUUID()));
            status.setRollbackOnly();
        });

        assertThat(entries()).hasSize(2);
    }

    @Test
    void onlyExpiredEntriesAreDeleted() {
        settings(true, 10);
        recorder.prepare(changeSet(DataChangeOrigin.Kind.QUERY_REQUEST, UUID.randomUUID()));
        var expiresAt = entries().getFirst().getExpiresAt();

        assertThat(entryRepository.deleteExpired(expiresAt)).isZero();
        assertThat(entryRepository.deleteExpired(expiresAt.plusSeconds(1))).isEqualTo(2);
        assertThat(chunkRepository.count()).as("deleted with their entries").isZero();
    }
}
