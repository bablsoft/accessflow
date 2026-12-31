import { describe, expect, it } from 'vitest';
import type { TFunction } from 'i18next';
import { buildNavGroups } from '@/components/common/Sidebar';
import { WHATS_NEW, whatsNewTextKey } from '@/config/whatsNew';
import en from '@/locales/en.json';
import { compareVersions, parseVersion } from '@/utils/semver';

const text = (key: string): unknown =>
  key
    .split('.')
    .reduce<unknown>((tree, part) => (tree as Record<string, unknown> | undefined)?.[part], en);

const navIds = buildNavGroups(((key: string) => key) as unknown as TFunction).flatMap((group) =>
  [...(group.items ?? []), ...(group.subgroups ?? []).flatMap(({ items }) => items)].map(
    ({ id }) => id,
  ),
);

describe('WHATS_NEW', () => {
  it('lists three releases at most, the newest first', () => {
    expect(WHATS_NEW.length).toBeGreaterThan(0);
    expect(WHATS_NEW.length).toBeLessThanOrEqual(3);
    const versions = WHATS_NEW.map(({ version }) => version);
    versions.forEach((version) => expect(version).toMatch(/^\d+\.\d+\.\d+$/));
    versions.slice(1).forEach((older, index) => {
      expect(compareVersions(parseVersion(versions[index]!)!, parseVersion(older)!)).toBeGreaterThan(0);
    });
  });

  it.each(WHATS_NEW.map((release) => [release.version, release.items] as const))(
    'has one to five items for %s, each with its text and a page that exists',
    (version, items) => {
      expect(items.length).toBeGreaterThan(0);
      expect(items.length).toBeLessThanOrEqual(5);
      expect(new Set(items.map(({ id }) => id)).size).toBe(items.length);
      for (const { id, navId } of items) {
        const key = whatsNewTextKey(version, id);
        expect(text(`${key}.title`), `${key}.title`).toEqual(expect.any(String));
        expect(text(`${key}.body`), `${key}.body`).toEqual(expect.any(String));
        if (navId !== undefined) expect(navIds).toContain(navId);
      }
    },
  );

  it('has no text left of a release or an item that is no longer listed', () => {
    const listed = Object.fromEntries(
      WHATS_NEW.map(({ version, items }) => [
        version.replaceAll('.', '_'),
        items.map(({ id }) => id).sort(),
      ]),
    );
    const translated = Object.fromEntries(
      Object.entries(en.whats_new.releases).map(([version, items]) => [
        version,
        Object.keys(items).sort(),
      ]),
    );
    expect(translated).toEqual(listed);
  });
});
