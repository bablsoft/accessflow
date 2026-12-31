package com.bablsoft.accessflow.notifications.internal.persistence.repo;

import com.bablsoft.accessflow.notifications.internal.persistence.entity.NotificationDigestItemEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface NotificationDigestItemRepository
        extends JpaRepository<NotificationDigestItemEntity, UUID> {

    /**
     * Users with due items, a page at a time. The caller passes the last id it was given: users who were
     * sent their digest leave the result and users whose send failed stay in it, so an offset would skip
     * the former's successors and page 0 would repeat the latter.
     */
    @Query("select distinct i.userId from NotificationDigestItemEntity i "
            + "where i.deliverAfter <= :now and i.userId > :afterUserId order by i.userId")
    List<UUID> findDueUserIds(@Param("now") Instant now, @Param("afterUserId") UUID afterUserId,
                              Limit limit);

    /** Oldest first. The lock keeps a second replica from sending the same items. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from NotificationDigestItemEntity i "
            + "where i.userId = :userId and i.deliverAfter <= :now order by i.createdAt, i.id")
    List<NotificationDigestItemEntity> findDueForUpdate(@Param("userId") UUID userId,
                                                        @Param("now") Instant now);

    @Modifying
    @Transactional
    @Query("delete from NotificationDigestItemEntity i where i.deliverAfter < :cutoff")
    int deleteAllDueBefore(@Param("cutoff") Instant cutoff);
}
