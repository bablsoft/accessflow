import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { UpdateNotificationPreferencesInput } from '@/types/api';

const { get, put } = vi.hoisted(() => ({ get: vi.fn(), put: vi.fn() }));

vi.mock('./client', () => ({ apiClient: { get, put } }));

import {
  getNotificationPreferences,
  notificationPreferenceKeys,
  updateNotificationPreferences,
} from './notificationPreferences';

describe('api/notificationPreferences', () => {
  beforeEach(() => {
    get.mockReset();
    put.mockReset();
  });

  it('keeps every key under one prefix', () => {
    expect(notificationPreferenceKeys.current()[0]).toBe(notificationPreferenceKeys.all[0]);
  });

  it('reads the caller’s own settings', async () => {
    get.mockResolvedValueOnce({ data: { version: 3 } });
    await expect(getNotificationPreferences()).resolves.toEqual({ version: 3 });
    expect(get).toHaveBeenCalledWith('/api/v1/me/notification-preferences');
  });

  it('replaces them with one PUT', async () => {
    const input: UpdateNotificationPreferencesInput = {
      timezone: 'UTC',
      quiet_hours: null,
      digest_hour: 8,
      version: 3,
      categories: [],
    };
    put.mockResolvedValueOnce({ data: { version: 4 } });
    await expect(updateNotificationPreferences(input)).resolves.toEqual({ version: 4 });
    expect(put).toHaveBeenCalledWith('/api/v1/me/notification-preferences', input);
  });
});
