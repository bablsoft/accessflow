package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.notifications.internal.persistence.entity.UserNotificationCategoryPreferenceEntity;
import com.bablsoft.accessflow.notifications.internal.persistence.entity.UserNotificationPreferenceEntity;
import com.bablsoft.accessflow.notifications.internal.persistence.repo.UserNotificationCategoryPreferenceRepository;
import com.bablsoft.accessflow.notifications.internal.persistence.repo.UserNotificationPreferenceRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Loads the settings that decide how each recipient is notified (#1484). A failed lookup means the
 * defaults for everybody, so it can cost a user their settings once but never a notification.
 *
 * <p>Callers must not hold a transaction, and {@code NotificationHandlerTransactionTest} checks that they
 * do not. A failure inside one would mark it rollback-only even though it is caught here, and the inbox
 * rows written next would be lost. Giving the lookup a transaction of its own instead would take a second
 * pooled connection per handler, and a burst of handlers would then wait for each other.
 */
@Component
@RequiredArgsConstructor
@Slf4j
class NotificationPreferenceResolver {

    private final UserNotificationPreferenceRepository preferences;
    private final UserNotificationCategoryPreferenceRepository categoryPreferences;

    /** Has an entry for every id it is given. */
    Map<UUID, EffectiveNotificationPreferences> resolve(Collection<UUID> userIds) {
        var ids = new LinkedHashSet<>(userIds);
        var resolved = new HashMap<UUID, EffectiveNotificationPreferences>();
        ids.forEach(id -> resolved.put(id, EffectiveNotificationPreferences.DEFAULT));
        if (ids.isEmpty()) {
            return resolved;
        }
        try {
            resolved.putAll(load(ids));
        } catch (DataAccessException | TransactionException ex) {
            log.warn("Could not load notification preferences; notifying {} recipient(s) as if none were set",
                    ids.size(), ex);
        }
        return resolved;
    }

    private Map<UUID, EffectiveNotificationPreferences> load(Set<UUID> ids) {
        var rows = preferences.findAllByUserIdIn(ids);
        if (rows.isEmpty()) {
            // A category row cannot exist without its user's preference row.
            return Map.of();
        }
        var categories = categoryPreferences.findAllByUserIdIn(ids).stream()
                .collect(Collectors.groupingBy(UserNotificationCategoryPreferenceEntity::getUserId));
        return rows.stream().collect(Collectors.toMap(UserNotificationPreferenceEntity::getUserId,
                row -> EffectiveNotificationPreferences.of(row,
                        categories.getOrDefault(row.getUserId(), List.of()))));
    }
}
