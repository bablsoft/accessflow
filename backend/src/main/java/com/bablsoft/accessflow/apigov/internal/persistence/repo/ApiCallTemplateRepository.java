package com.bablsoft.accessflow.apigov.internal.persistence.repo;

import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiCallTemplateEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface ApiCallTemplateRepository
        extends JpaRepository<ApiCallTemplateEntity, UUID>,
                JpaSpecificationExecutor<ApiCallTemplateEntity> {

    @Query("select t from ApiCallTemplateEntity t where t.organizationId = :organizationId "
            + "and t.ownerId = :ownerId and lower(t.name) = lower(:name)")
    Optional<ApiCallTemplateEntity> findByOrganizationIdAndOwnerIdAndNameIgnoreCase(
            @Param("organizationId") UUID organizationId,
            @Param("ownerId") UUID ownerId,
            @Param("name") String name);

    // Serializes saves of one template: without the lock two concurrent saves race on @Version and on
    // the version number, and the loser surfaces as a raw 500.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from ApiCallTemplateEntity t where t.id = :id")
    Optional<ApiCallTemplateEntity> findByIdForUpdate(@Param("id") UUID id);
}
