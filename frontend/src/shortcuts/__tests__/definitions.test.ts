import { describe, expect, it } from 'vitest';
import en from '@/locales/en.json';
import {
  formatKeys,
  matches,
  SHORTCUT_DEFINITIONS,
  shortcutHint,
  withoutCharacters,
  type ShortcutKeys,
} from '../definitions';

const press = (key: string, init: Partial<Record<'metaKey' | 'ctrlKey' | 'altKey' | 'shiftKey', boolean>> = {}) => ({
  key,
  metaKey: false,
  ctrlKey: false,
  altKey: false,
  shiftKey: false,
  ...init,
});

const combinations = (keys: ShortcutKeys): string[] =>
  'sequence' in keys
    ? [keys.sequence.join(' ')]
    : [keys.key, ...(keys.aliases ?? [])].map((key) =>
        [keys.mod && 'mod', keys.alt && 'alt', keys.shift && 'shift', key].filter(Boolean).join('+'),
      );

describe('shortcut definitions', () => {
  it('gives every shortcut its own id and its own keys', () => {
    const ids = SHORTCUT_DEFINITIONS.map((d) => d.id);
    expect(new Set(ids).size).toBe(ids.length);
    const keys = SHORTCUT_DEFINITIONS.flatMap((d) => combinations(d.keys));
    expect(new Set(keys).size).toBe(keys.length);
  });

  it('never uses the first key of a sequence as a shortcut of its own', () => {
    const starters = new Set(
      SHORTCUT_DEFINITIONS.flatMap((d) => ('sequence' in d.keys ? [d.keys.sequence[0]] : [])),
    );
    const single = SHORTCUT_DEFINITIONS.flatMap((d) => combinations(d.keys));
    expect([...starters].filter((key) => single.includes(key))).toEqual([]);
  });

  it('only lets a chord work while typing', () => {
    for (const { id, keys, whileTyping } of SHORTCUT_DEFINITIONS) {
      const chord = !('sequence' in keys) && Boolean(keys.mod || keys.alt);
      expect(Boolean(whileTyping), id).toBe(chord);
    }
  });

  it('has a label and a group heading for every shortcut', () => {
    const labels = en.shortcuts as Record<string, string>;
    for (const { labelKey, group } of SHORTCUT_DEFINITIONS) {
      expect(labels[labelKey.replace('shortcuts.', '')], labelKey).toBeTruthy();
      expect(labels[`group_${group}`], group).toBeTruthy();
    }
  });
});

describe('matches', () => {
  it('matches a plain key in either case and its aliases, never with a modifier', () => {
    const keys: ShortcutKeys = { key: 'j', aliases: ['ArrowDown'] };
    expect(matches(press('j'), keys)).toBe(true);
    expect(matches(press('J', { shiftKey: true }), keys)).toBe(true);
    expect(matches(press('ArrowDown'), keys)).toBe(true);
    expect(matches(press('k'), keys)).toBe(false);
    expect(matches(press('j', { ctrlKey: true }), keys)).toBe(false);
    expect(matches(press('j', { metaKey: true }), keys)).toBe(false);
    expect(matches(press('j', { altKey: true }), keys)).toBe(false);
  });

  it('matches ? although it is typed with Shift', () => {
    expect(matches(press('?', { shiftKey: true }), { key: '?' })).toBe(true);
  });

  it('takes Cmd or Ctrl for mod and tells chords apart by Shift', () => {
    const submit: ShortcutKeys = { key: 'Enter', mod: true };
    const analyze: ShortcutKeys = { key: 'Enter', mod: true, shift: true };
    expect(matches(press('Enter', { metaKey: true }), submit)).toBe(true);
    expect(matches(press('Enter', { ctrlKey: true }), submit)).toBe(true);
    expect(matches(press('Enter', { ctrlKey: true, shiftKey: true }), submit)).toBe(false);
    expect(matches(press('Enter', { ctrlKey: true, shiftKey: true }), analyze)).toBe(true);
    expect(matches(press('Enter', { ctrlKey: true, altKey: true }), submit)).toBe(false);
    expect(matches(press('Enter'), submit)).toBe(false);
    // ⌘⇧K deletes a line in the SQL editor; it is not ⌘K.
    expect(matches(press('K', { metaKey: true, shiftKey: true }), { key: 'k', mod: true })).toBe(false);
  });

  it('matches an Alt chord only without other modifiers', () => {
    const keys: ShortcutKeys = { key: 'Enter', alt: true };
    expect(matches(press('Enter', { altKey: true }), keys)).toBe(true);
    expect(matches(press('Enter', { altKey: true, shiftKey: true }), keys)).toBe(false);
    expect(matches(press('Enter', { altKey: true, metaKey: true }), keys)).toBe(false);
  });

  it('matches nothing for an event without a key, which browser autofill sends', () => {
    const event = { ...press(''), key: undefined } as unknown as KeyboardEvent;
    expect(matches(event, { key: 'a' })).toBe(false);
  });

  it('never matches a sequence with one key press', () => {
    expect(matches(press('g'), { sequence: ['g', 'd'] })).toBe(false);
  });
});

describe('formatKeys', () => {
  it.each<[ShortcutKeys, string[], string[]]>([
    [{ key: 'k', mod: true }, ['⌘K'], ['Ctrl+K']],
    [{ key: 'Enter', mod: true, shift: true }, ['⌘⇧↵'], ['Ctrl+⇧+↵']],
    [{ key: 'Enter', alt: true }, ['⌥↵'], ['Alt+↵']],
    [{ key: 'Enter' }, ['Enter'], ['Enter']],
    [{ key: 'j', aliases: ['ArrowDown'] }, ['J', '↓'], ['J', '↓']],
    [{ sequence: ['g', 'd'] }, ['G', 'D'], ['G', 'D']],
  ])('formats %j', (keys, mac, other) => {
    expect(formatKeys(keys, true)).toEqual(mac);
    expect(formatKeys(keys, false)).toEqual(other);
  });

  it('gives a button the hint of its shortcut', () => {
    expect(shortcutHint('editor.submit', true)).toBe('⌘↵');
    expect(shortcutHint('editor.submit', false)).toBe('Ctrl+↵');
  });
});

describe('withoutCharacters', () => {
  it.each<[ShortcutKeys, string[] | null]>([
    [{ key: 'j', aliases: ['ArrowDown'] }, ['↓']],
    [{ key: 'Enter' }, ['Enter']],
    [{ key: 'k', mod: true }, ['⌘K']],
    [{ key: 'Enter', alt: true }, ['⌥↵']],
    [{ key: '?' }, null],
    [{ sequence: ['g', 'd'] }, null],
  ])('leaves of %j what is not a lone character', (keys, left) => {
    const rest = withoutCharacters(keys);
    expect(rest && formatKeys(rest, true)).toEqual(left);
  });
});
