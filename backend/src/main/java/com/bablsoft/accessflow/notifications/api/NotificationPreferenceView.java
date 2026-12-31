package com.bablsoft.accessflow.notifications.api;

import java.time.LocalTime;
import java.util.List;

/**
 * @param timezone         IANA zone id of the times below; null means UTC
 * @param quietHoursStart  null, together with the end, when there are no quiet hours
 * @param version          0 when nothing is stored, and never 0 once something is
 * @param slackDmAvailable whether a personal Slack direct message can be delivered to the user
 */
public record NotificationPreferenceView(String timezone, LocalTime quietHoursStart, LocalTime quietHoursEnd,
                                         int digestHour, long version, boolean slackDmAvailable,
                                         List<NotificationCategoryPreferenceView> categories) {
}
