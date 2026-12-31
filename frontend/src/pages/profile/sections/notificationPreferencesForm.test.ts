import { describe, expect, it } from 'vitest';
import type { NotificationCategoryPreference, NotificationPreferences } from '@/types/api';
import {
  emailModesFor,
  hasDeliveryPath,
  hasDigestCategory,
  toFormValues,
  toUpdateInput,
} from './notificationPreferencesForm';

const row = (
  overrides: Partial<NotificationCategoryPreference> = {},
): NotificationCategoryPreference => ({
  category: 'MY_REQUESTS',
  in_app: true,
  email_mode: 'IMMEDIATE',
  push: true,
  slack_dm: false,
  locked: false,
  digestible: true,
  push_supported: false,
  ...overrides,
});

// As a fresh account reads: the server leaves out timezone and quiet_hours.
const fresh = (overrides: Partial<NotificationPreferences> = {}): NotificationPreferences => ({
  digest_hour: 8,
  version: 0,
  slack_dm_available: false,
  categories: [row()],
  ...overrides,
});

describe('toFormValues', () => {
  it('suggests the browser zone for a fresh account', () => {
    expect(toFormValues(fresh(), 'Europe/Berlin')).toEqual({
      timezone: 'Europe/Berlin',
      quiet_hours_enabled: false,
      quiet_start: null,
      quiet_end: null,
      digest_hour: 8,
      categories: {
        MY_REQUESTS: { in_app: true, email_mode: 'IMMEDIATE', push: true, slack_dm: false },
      },
    });
  });

  it('shows UTC, not the browser zone, where the server already applies UTC', () => {
    const quiet = fresh({ quiet_hours: { start: '22:00', end: '07:00' } });
    expect(toFormValues(quiet, 'Europe/Berlin').timezone).toBe('UTC');
    const digest = fresh({ categories: [row({ email_mode: 'DAILY_DIGEST' })] });
    expect(toFormValues(digest, 'Europe/Berlin').timezone).toBe('UTC');
  });

  it('shows the stored zone and quiet hours', () => {
    const values = toFormValues(
      fresh({ timezone: 'Asia/Tokyo', quiet_hours: { start: '22:00', end: '07:00' } }),
      'Europe/Berlin',
    );
    expect(values).toMatchObject({
      timezone: 'Asia/Tokyo',
      quiet_hours_enabled: true,
      quiet_start: '22:00',
      quiet_end: '07:00',
    });
  });

  it('treats an explicit null like a missing value', () => {
    const values = toFormValues(fresh({ timezone: null, quiet_hours: null }), 'Europe/Berlin');
    expect(values).toMatchObject({ timezone: 'Europe/Berlin', quiet_hours_enabled: false });
  });
});

describe('toUpdateInput', () => {
  it('sends the choices and the version, without the read-only fields', () => {
    const loaded = fresh({ version: 4 });
    expect(toUpdateInput(loaded, toFormValues(loaded, 'UTC'))).toEqual({
      timezone: 'UTC',
      quiet_hours: null,
      digest_hour: 8,
      version: 4,
      categories: [
        { category: 'MY_REQUESTS', in_app: true, email_mode: 'IMMEDIATE', push: true, slack_dm: false },
      ],
    });
  });

  it('keeps the stored value of a path that has no control on screen', () => {
    const loaded = fresh({ categories: [row({ slack_dm: true, push: false })] });
    const values = {
      ...toFormValues(loaded, 'UTC'),
      categories: { MY_REQUESTS: { in_app: true, email_mode: 'OFF' as const } },
    };
    expect(toUpdateInput(loaded, values).categories[0]).toEqual({
      category: 'MY_REQUESTS',
      in_app: true,
      email_mode: 'OFF',
      push: false,
      slack_dm: true,
    });
  });

  it('sends quiet hours only while they are switched on', () => {
    const loaded = fresh({ quiet_hours: { start: '22:00', end: '07:00' } });
    const values = toFormValues(loaded, 'UTC');
    expect(toUpdateInput(loaded, values).quiet_hours).toEqual({ start: '22:00', end: '07:00' });
    expect(
      toUpdateInput(loaded, { ...values, quiet_hours_enabled: false }).quiet_hours,
    ).toBeNull();
  });
});

describe('guards', () => {
  it('needs the bell or email', () => {
    expect(hasDeliveryPath({ in_app: false, email_mode: 'OFF' })).toBe(false);
    expect(hasDeliveryPath({ in_app: true, email_mode: 'OFF' })).toBe(true);
    expect(hasDeliveryPath({ in_app: false, email_mode: 'DAILY_DIGEST' })).toBe(true);
    expect(hasDeliveryPath(undefined)).toBe(true);
  });

  it('offers the daily digest only where the server allows it', () => {
    expect(emailModesFor(true)).toEqual(['IMMEDIATE', 'DAILY_DIGEST', 'OFF']);
    expect(emailModesFor(false)).toEqual(['IMMEDIATE', 'OFF']);
  });

  it('knows whether any category waits for the digest', () => {
    expect(hasDigestCategory(undefined)).toBe(false);
    expect(hasDigestCategory({ MY_REQUESTS: { email_mode: 'OFF' } })).toBe(false);
    expect(hasDigestCategory({ MY_REQUESTS: { email_mode: 'DAILY_DIGEST' } })).toBe(true);
  });
});
