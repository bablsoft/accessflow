package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettings;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsConcurrentUpdateException;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsService;
import com.bablsoft.accessflow.netzone.internal.persistence.repo.NetworkZoneSettingsRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class DefaultNetworkZoneSettingsServiceIntegrationTest {

    @Autowired NetworkZoneSettingsService service;
    @Autowired NetworkZoneSettingsRepository repository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired @Qualifier("transactionManager") PlatformTransactionManager transactionManager;
    @Autowired JdbcTemplate jdbcTemplate;

    @Test
    void aSaveRolledBackAfterItsAuditRowIsAnsweredByARevertedRow() {
        var org = saveOrganization();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            service.update(org, settings(), null, null);
            status.setRollbackOnly();
        });

        assertThat(repository.findByOrganizationId(org)).isEmpty();
        assertThat(jdbcTemplate.queryForList(
                "select action from audit_log where resource_id = ? order by created_at, action", String.class, org))
                .containsExactlyInAnyOrder("NETWORK_ZONE_SETTINGS_UPDATED", "NETWORK_ZONE_SETTINGS_UPDATE_REVERTED");
    }

    @Test
    void aCommittedSaveLeavesOnlyItsUpdatedRow() {
        var org = saveOrganization();
        service.update(org, settings(), null, null);

        assertThat(jdbcTemplate.queryForList("select action from audit_log where resource_id = ?", String.class, org))
                .containsExactly("NETWORK_ZONE_SETTINGS_UPDATED");
    }

    @Test
    void twoConcurrentFirstSavesLeaveOneRowAndTheLoserGetsAConflict() throws Exception {
        var org = saveOrganization();
        // The app's JPA manager — the only TransactionTemplate bean is the audit datasource's.
        var transactionTemplate = new TransactionTemplate(transactionManager);
        var firstSaved = new CountDownLatch(1);
        var releaseFirst = new CountDownLatch(1);
        var first = CompletableFuture.runAsync(() -> transactionTemplate.executeWithoutResult(status -> {
            service.update(org, settings(), null, null);
            firstSaved.countDown();
            await(releaseFirst);
        }));
        assertThat(firstSaved.await(30, TimeUnit.SECONDS)).isTrue();

        // The first save is flushed but not committed, so this one also sees no row, inserts, and
        // waits on the unique constraint until the first commits.
        var second = CompletableFuture.runAsync(() -> service.update(org, settings(), null, null));
        Thread.sleep(500);
        releaseFirst.countDown();
        first.get(30, TimeUnit.SECONDS);

        assertThatThrownBy(() -> second.get(30, TimeUnit.SECONDS))
                .hasCauseInstanceOf(NetworkZoneSettingsConcurrentUpdateException.class);
        assertThat(repository.findByOrganizationId(org)).isPresent();
    }

    private static NetworkZoneSettings settings() {
        return new NetworkZoneSettings(false, true, List.of(), List.of(), List.of(), null, null);
    }

    private UUID saveOrganization() {
        var org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Concurrent save");
        org.setSlug("concurrent-" + UUID.randomUUID());
        return organizationRepository.save(org).getId();
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(30, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }
}
