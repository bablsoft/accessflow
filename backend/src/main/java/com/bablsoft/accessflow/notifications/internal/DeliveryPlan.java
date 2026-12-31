package com.bablsoft.accessflow.notifications.internal;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Who gets one notification on each personal delivery path (#1484). It says nothing about the
 * organization's shared channels, which no preference affects.
 */
record DeliveryPlan(Set<UUID> inApp, List<RecipientView> emailNow, List<HeldEmail> emailHeld,
                    Set<UUID> push, Set<UUID> slackDm) {

    /** An email that waits for the recipient's digest or for the end of their quiet hours (#1485). */
    record HeldEmail(RecipientView recipient, Instant deliverAfter) {
    }
}
