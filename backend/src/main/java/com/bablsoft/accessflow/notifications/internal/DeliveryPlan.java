package com.bablsoft.accessflow.notifications.internal;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Who gets one notification on each personal delivery path (#1484). It says nothing about the
 * organization's shared channels, which no preference affects.
 */
record DeliveryPlan(Set<UUID> inApp, List<RecipientView> emailNow, List<HeldEmail> emailHeld,
                    Set<UUID> push, Set<UUID> slackDm) {

    record HeldEmail(RecipientView recipient, HeldReason reason) {
    }

    enum HeldReason {
        DIGEST,
        QUIET_HOURS
    }
}
