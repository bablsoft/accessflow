import { apiClient } from './client';
import type { NotificationPreferences, UpdateNotificationPreferencesInput } from '@/types/api';

const BASE = '/api/v1/me/notification-preferences';

export const notificationPreferenceKeys = {
  all: ['notificationPreferences'] as const,
  current: () => ['notificationPreferences', 'current'] as const,
};

export async function getNotificationPreferences(): Promise<NotificationPreferences> {
  const { data } = await apiClient.get<NotificationPreferences>(BASE);
  return data;
}

/** Replaces every setting; answers 409 when `version` is not the stored one. */
export async function updateNotificationPreferences(
  input: UpdateNotificationPreferencesInput,
): Promise<NotificationPreferences> {
  const { data } = await apiClient.put<NotificationPreferences>(BASE, input);
  return data;
}
