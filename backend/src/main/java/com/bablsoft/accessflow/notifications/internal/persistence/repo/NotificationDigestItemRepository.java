package com.bablsoft.accessflow.notifications.internal.persistence.repo;

import com.bablsoft.accessflow.notifications.internal.persistence.entity.NotificationDigestItemEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface NotificationDigestItemRepository
        extends JpaRepository<NotificationDigestItemEntity, UUID> {
}
