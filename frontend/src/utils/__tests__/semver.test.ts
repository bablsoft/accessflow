import { describe, expect, it } from 'vitest';
import { compareVersions, parseVersion } from '../semver';

describe('parseVersion', () => {
  it.each([
    ['2.11.0', [2, 11, 0]],
    ['0.1.0', [0, 1, 0]],
    ['2.11.0-beta.1', [2, 11, 0]],
    ['1.0.0-SNAPSHOT', [1, 0, 0]],
  ])('reads %s', (version, expected) => {
    expect(parseVersion(version)).toEqual(expected);
  });

  it.each(['', 'dev', '2.11', 'v2.11.0', '2.11.0.1', '2.11.0-', '2.11.0+build', ' 2.11.0', '2.x.0'])(
    'refuses %j',
    (version) => {
      expect(parseVersion(version)).toBeNull();
    },
  );
});

describe('compareVersions', () => {
  it('orders by number, not by text', () => {
    const sorted = ['2.10.0', '2.9.1', '10.0.0', '2.9.0', '2.10.1']
      .map((version) => parseVersion(version)!)
      .sort(compareVersions)
      .map((version) => version.join('.'));
    expect(sorted).toEqual(['2.9.0', '2.9.1', '2.10.0', '2.10.1', '10.0.0']);
  });

  it('counts a pre-release as its release', () => {
    expect(compareVersions(parseVersion('2.11.0-beta.1')!, parseVersion('2.11.0')!)).toBe(0);
  });
});
