package com.bablsoft.accessflow.notifications.api;

import java.util.UUID;

/**
 * A user's own notification preferences (#1483). They only say how that user is notified. Who may review
 * a request must never depend on them, so nothing outside this module may use this service
 * ({@code NotificationPreferenceBoundaryTest}).
 */
public interface NotificationPreferenceService {

    /** Always all categories, in enum order; the defaults for a user who never saved any. */
    NotificationPreferenceView get(UUID organizationId, UUID userId);

    /**
     * Replaces every setting. A category the command leaves out goes back to its default.
     *
     * @throws NotificationPreferenceInvalidException          when the settings break a rule
     * @throws NotificationPreferenceConcurrentUpdateException when they were saved since the command's
     *                                                         version was read
     */
    NotificationPreferenceView update(UUID organizationId, UUID userId,
                                      UpdateNotificationPreferencesCommand command);
}
