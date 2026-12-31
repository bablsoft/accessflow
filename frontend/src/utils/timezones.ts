export function browserTimezone(): string {
  return Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC';
}

/**
 * The IANA zone list for a time zone select, with the browser's own zone first. UTC is always
 * listed, because browsers leave it out. `stored` adds a saved zone this browser does not know,
 * such as a fixed offset.
 */
export function timezoneOptions(stored?: string | null): string[] {
  const known =
    typeof Intl.supportedValuesOf === 'function' ? Intl.supportedValuesOf('timeZone') : [];
  return [...new Set([browserTimezone(), ...(stored ? [stored] : []), 'UTC', ...known])];
}
