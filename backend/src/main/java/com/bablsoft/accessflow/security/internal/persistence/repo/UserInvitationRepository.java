package com.bablsoft.accessflow.security.internal.persistence.repo;

import com.bablsoft.accessflow.security.api.UserInvitationStatusType;
import com.bablsoft.accessflow.security.internal.persistence.entity.UserInvitationEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface UserInvitationRepository extends JpaRepository<UserInvitationEntity, UUID>,
        JpaSpecificationExecutor<UserInvitationEntity> {

    Optional<UserInvitationEntity> findByTokenHash(String tokenHash);

    /**
     * Every write of an existing invitation starts from one of the row-locked finders. A save writes
     * the whole row, so a writer working from an older read would bring back the role, groups and
     * token that a reissue has just replaced.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<UserInvitationEntity> findForUpdateByIdAndOrganizationId(UUID id, UUID organizationId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<UserInvitationEntity> findForUpdateByTokenHash(String tokenHash);

    /**
     * The invitation of this email with the given stored status, row-locked. For {@code PENDING}
     * there is at most one: the comparison is the one of {@code uq_user_invitations_pending_email}.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select i from UserInvitationEntity i
            where i.organizationId = :organizationId
              and i.status = :status
              and lower(i.email) = lower(cast(:email as string))
            """)
    Optional<UserInvitationEntity> findByEmailForUpdate(@Param("organizationId") UUID organizationId,
                                                        @Param("email") String email,
                                                        @Param("status") UserInvitationStatusType status);
}
