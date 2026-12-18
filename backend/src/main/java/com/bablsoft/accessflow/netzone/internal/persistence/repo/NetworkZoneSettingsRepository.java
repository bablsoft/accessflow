package com.bablsoft.accessflow.netzone.internal.persistence.repo;

import com.bablsoft.accessflow.netzone.internal.persistence.entity.NetworkZoneSettingsEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface NetworkZoneSettingsRepository extends JpaRepository<NetworkZoneSettingsEntity, UUID> {

    Optional<NetworkZoneSettingsEntity> findByOrganizationId(UUID organizationId);
}
