import type {
  NotificationCategory,
  NotificationCategoryChoice,
  NotificationEmailMode,
  NotificationPreferences,
  UpdateNotificationPreferencesInput,
} from '@/types/api';
import { NOTIFICATION_EMAIL_MODES } from '@/utils/enumLabels';

export type CategoryChoices = Partial<
  Record<NotificationCategory, Partial<NotificationCategoryChoice>>
>;

export interface NotificationPreferencesFormValues {
  timezone: string;
  quiet_hours_enabled: boolean;
  /** `HH:mm` */
  quiet_start: string | null;
  quiet_end: string | null;
  digest_hour: number;
  categories: CategoryChoices;
}

export function hasDigestCategory(categories: CategoryChoices | undefined): boolean {
  return Object.values(categories ?? {}).some((choice) => choice.email_mode === 'DAILY_DIGEST');
}

function choicesOf(preferences: NotificationPreferences): CategoryChoices {
  return Object.fromEntries(
    preferences.categories.map(({ category, in_app, email_mode, push, slack_dm }) => [
      category,
      { in_app, email_mode, push, slack_dm },
    ]),
  );
}

/**
 * No stored time zone means UTC on the server. The browser's zone is suggested only while nothing
 * depends on the zone yet; otherwise the form would show times the server does not use.
 */
function timezoneFor(preferences: NotificationPreferences, browserZone: string): string {
  if (preferences.timezone != null) return preferences.timezone;
  const inUse = preferences.quiet_hours != null || hasDigestCategory(choicesOf(preferences));
  return inUse ? 'UTC' : browserZone;
}

export function toFormValues(
  preferences: NotificationPreferences,
  browserZone: string,
): NotificationPreferencesFormValues {
  return {
    timezone: timezoneFor(preferences, browserZone),
    quiet_hours_enabled: preferences.quiet_hours != null,
    quiet_start: preferences.quiet_hours?.start ?? null,
    quiet_end: preferences.quiet_hours?.end ?? null,
    digest_hour: preferences.digest_hour,
    categories: choicesOf(preferences),
  };
}

/**
 * Starts from the copy the form was filled with: a path without a control on screen (push where it
 * is not supported, Slack while it is not linked) keeps its stored value.
 */
export function toUpdateInput(
  loaded: NotificationPreferences,
  values: NotificationPreferencesFormValues,
): UpdateNotificationPreferencesInput {
  return {
    timezone: values.timezone,
    quiet_hours:
      values.quiet_hours_enabled && values.quiet_start && values.quiet_end
        ? { start: values.quiet_start, end: values.quiet_end }
        : null,
    digest_hour: values.digest_hour,
    version: loaded.version,
    categories: loaded.categories.map(({ category, in_app, email_mode, push, slack_dm }) => ({
      category,
      in_app,
      email_mode,
      push,
      slack_dm,
      ...values.categories[category],
    })),
  };
}

/** The server's `no_delivery_path` rule: the bell and email cannot both be off. */
export function hasDeliveryPath(choice: Partial<NotificationCategoryChoice> | undefined): boolean {
  return !(choice?.in_app === false && choice.email_mode === 'OFF');
}

/** The email modes a category offers: no daily digest where the server refuses it. */
export function emailModesFor(digestible: boolean): readonly NotificationEmailMode[] {
  return digestible
    ? NOTIFICATION_EMAIL_MODES
    : NOTIFICATION_EMAIL_MODES.filter((mode) => mode !== 'DAILY_DIGEST');
}
