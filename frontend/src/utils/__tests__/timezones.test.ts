import { afterEach, describe, expect, it, vi } from 'vitest';
import { browserTimezone, timezoneOptions } from '../timezones';

afterEach(() => {
  vi.restoreAllMocks();
});

describe('timezoneOptions', () => {
  it('lists IANA time zones once each, with the local zone first', () => {
    const zones = timezoneOptions();
    expect(zones[0]).toBe(browserTimezone());
    expect(zones).toContain('Europe/Berlin');
    expect(new Set(zones).size).toBe(zones.length);
  });

  it('lists UTC even when the browser leaves it out', () => {
    vi.spyOn(Intl, 'supportedValuesOf').mockReturnValue(['Europe/Berlin']);
    expect(timezoneOptions()).toContain('UTC');
  });

  it('adds a stored zone the browser does not know', () => {
    expect(timezoneOptions('+02:00')).toContain('+02:00');
    expect(timezoneOptions(null)).not.toContain('+02:00');
  });
});
