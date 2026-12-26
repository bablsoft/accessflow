package com.bablsoft.accessflow.changeledger.internal.persistence.repo;

import com.bablsoft.accessflow.changeledger.internal.persistence.entity.ChangeLedgerSettingsEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface ChangeLedgerSettingsRepository extends JpaRepository<ChangeLedgerSettingsEntity, UUID> {

    Optional<ChangeLedgerSettingsEntity> findByDatasourceIdAndOrganizationId(UUID datasourceId,
                                                                             UUID organizationId);

    Optional<ChangeLedgerSettingsEntity> findByDatasourceId(UUID datasourceId);
}
