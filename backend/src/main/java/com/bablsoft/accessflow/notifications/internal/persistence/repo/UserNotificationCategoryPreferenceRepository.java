package com.bablsoft.accessflow.notifications.internal.persistence.repo;

import com.bablsoft.accessflow.notifications.internal.persistence.entity.UserNotificationCategoryPreferenceEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface UserNotificationCategoryPreferenceRepository
        extends JpaRepository<UserNotificationCategoryPreferenceEntity,
        UserNotificationCategoryPreferenceEntity.Key> {

    List<UserNotificationCategoryPreferenceEntity> findAllByUserIdIn(Collection<UUID> userIds);

    /**
     * Lets a caller replace a user's rows in one transaction. The delete runs at once, and clearing the
     * persistence context forgets rows the caller has already read: saving a replacement for one that is
     * still managed would update a row that is gone. Flushing first keeps the caller's other changes.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query("delete from UserNotificationCategoryPreferenceEntity p where p.userId = :userId")
    int deleteAllByUserId(@Param("userId") UUID userId);
}
