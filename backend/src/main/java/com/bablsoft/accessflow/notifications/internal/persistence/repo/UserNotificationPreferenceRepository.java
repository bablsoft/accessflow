package com.bablsoft.accessflow.notifications.internal.persistence.repo;

import com.bablsoft.accessflow.notifications.internal.persistence.entity.UserNotificationPreferenceEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface UserNotificationPreferenceRepository
        extends JpaRepository<UserNotificationPreferenceEntity, UUID> {

    List<UserNotificationPreferenceEntity> findAllByUserIdIn(Collection<UUID> userIds);
}
