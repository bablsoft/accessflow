export type Version = readonly [major: number, minor: number, patch: number];

const PATTERN = /^(\d+)\.(\d+)\.(\d+)(?:-[0-9A-Za-z][0-9A-Za-z.-]*)?$/;

/**
 * Reads `2.11.0`, and `2.11.0-beta.1` as the release it leads up to. Null for anything else. The
 * backend's `SemanticVersion` also ranks a pre-release below its release; nothing here needs that.
 */
export function parseVersion(version: string): Version | null {
  const match = PATTERN.exec(version);
  return match && [Number(match[1]), Number(match[2]), Number(match[3])];
}

/** Negative when `a` is older than `b`, positive when it is newer, 0 when they are the same. */
export function compareVersions(a: Version, b: Version): number {
  return a[0] - b[0] || a[1] - b[1] || a[2] - b[2];
}
