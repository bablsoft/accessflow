/** One key press, or a two-key sequence such as `g` then `d`. */
export type ShortcutKeys =
  | {
      /** `KeyboardEvent.key`, letters in lower case. */
      key: string;
      /** Other keys that do the same. */
      aliases?: readonly string[];
      /** `⌘` or `Ctrl`. */
      mod?: boolean;
      shift?: boolean;
      alt?: boolean;
    }
  | { sequence: readonly [string, string] };

export type ShortcutGroup = 'global' | 'navigation' | 'review' | 'editor';

interface ShortcutDefinitionShape {
  id: string;
  keys: ShortcutKeys;
  group: ShortcutGroup;
  labelKey: string;
  /** Also works while the focus is in a field. Only for chords: a plain key there is text. */
  whileTyping?: boolean;
  /** Also works while an Ant Design modal is open. */
  whileModal?: boolean;
  /** Also acts on the repeats of a held key. Only for plain keys: chords always do. */
  whileHeld?: boolean;
  /** The sidebar entry a navigation shortcut leads to. */
  navId?: string;
}

/**
 * Every keyboard shortcut of the app. A definition does nothing by itself: it works, and shows up in
 * the cheat sheet, while a component registers a handler for it with `useShortcut`.
 */
export const SHORTCUTS = [
  { id: 'palette.open', keys: { key: 'k', mod: true }, group: 'global', labelKey: 'shortcuts.palette_open', whileTyping: true, whileModal: true },
  { id: 'palette.open_slash', keys: { key: '/' }, group: 'global', labelKey: 'shortcuts.palette_open_slash' },
  { id: 'help.shortcuts', keys: { key: '?' }, group: 'global', labelKey: 'shortcuts.help_shortcuts' },
  { id: 'nav.dashboard', keys: { sequence: ['g', 'd'] }, group: 'navigation', labelKey: 'shortcuts.nav_dashboard', navId: 'dashboard' },
  { id: 'nav.reviews', keys: { sequence: ['g', 'r'] }, group: 'navigation', labelKey: 'shortcuts.nav_reviews', navId: 'reviews' },
  { id: 'nav.editor', keys: { sequence: ['g', 'e'] }, group: 'navigation', labelKey: 'shortcuts.nav_editor', navId: 'editor' },
  { id: 'nav.queries', keys: { sequence: ['g', 'q'] }, group: 'navigation', labelKey: 'shortcuts.nav_queries', navId: 'queries' },
  { id: 'nav.request_access', keys: { sequence: ['g', 'a'] }, group: 'navigation', labelKey: 'shortcuts.nav_request_access', navId: 'request-access' },
  { id: 'nav.datasources', keys: { sequence: ['g', 's'] }, group: 'navigation', labelKey: 'shortcuts.nav_datasources', navId: 'datasources' },
  { id: 'review.next', keys: { key: 'j', aliases: ['ArrowDown'] }, group: 'review', labelKey: 'shortcuts.review_next', whileHeld: true },
  { id: 'review.previous', keys: { key: 'k', aliases: ['ArrowUp'] }, group: 'review', labelKey: 'shortcuts.review_previous', whileHeld: true },
  { id: 'review.open', keys: { key: 'Enter' }, group: 'review', labelKey: 'shortcuts.review_open' },
  { id: 'review.approve', keys: { key: 'a' }, group: 'review', labelKey: 'shortcuts.review_approve' },
  { id: 'review.reject', keys: { key: 'r' }, group: 'review', labelKey: 'shortcuts.review_reject' },
  { id: 'editor.submit', keys: { key: 'Enter', mod: true }, group: 'editor', labelKey: 'shortcuts.editor_submit', whileTyping: true },
  { id: 'editor.analyze', keys: { key: 'Enter', mod: true, shift: true }, group: 'editor', labelKey: 'shortcuts.editor_analyze', whileTyping: true },
  { id: 'editor.dry_run', keys: { key: 'Enter', alt: true }, group: 'editor', labelKey: 'shortcuts.editor_dry_run', whileTyping: true },
  { id: 'editor.format', keys: { key: 'f', mod: true, shift: true }, group: 'editor', labelKey: 'shortcuts.editor_format', whileTyping: true },
] as const satisfies readonly ShortcutDefinitionShape[];

export type ShortcutId = (typeof SHORTCUTS)[number]['id'];

export interface ShortcutDefinition extends ShortcutDefinitionShape {
  id: ShortcutId;
}

export const SHORTCUT_DEFINITIONS: readonly ShortcutDefinition[] = SHORTCUTS;

export const IS_MAC = typeof navigator !== 'undefined' && /Mac|iPhone|iPad/.test(navigator.platform);

type KeyPress = Pick<KeyboardEvent, 'key' | 'metaKey' | 'ctrlKey' | 'altKey' | 'shiftKey'>;

/** Browser autofill sends key events without a `key`. */
export const normalizeKey = (key: string | undefined) =>
  (key?.length === 1 ? key.toLowerCase() : (key ?? ''));

/** Whether a key types a character, unlike `Enter` or an arrow. */
export const isCharacter = (key: string) => key.length === 1;

/** What is left of `keys` without the presses of a lone character; `null` when nothing is. */
export function withoutCharacters(keys: ShortcutKeys): ShortcutKeys | null {
  if ('sequence' in keys) return null;
  if (keys.mod || keys.alt) return keys;
  const [key, ...aliases] = [keys.key, ...(keys.aliases ?? [])].filter((k) => !isCharacter(k));
  return key === undefined ? null : { ...keys, key, aliases };
}

/** Whether one key press is `keys`. Always false for a sequence, which takes two. */
export function matches(event: KeyPress, keys: ShortcutKeys): boolean {
  if ('sequence' in keys) return false;
  const pressed = normalizeKey(event.key);
  if (pressed !== keys.key && !keys.aliases?.includes(pressed)) return false;
  const mod = event.metaKey || event.ctrlKey;
  if (mod !== Boolean(keys.mod) || event.altKey !== Boolean(keys.alt)) return false;
  // Shift tells two chords apart, but a plain key may need it to be typed at all (`?`).
  return !(keys.mod || keys.alt) || event.shiftKey === Boolean(keys.shift);
}

const KEY_LABELS: Record<string, string> = { ArrowDown: '↓', ArrowUp: '↑' };

const keyLabel = (key: string) => KEY_LABELS[key] ?? (key.length === 1 ? key.toUpperCase() : key);

/** The labels to show: the two keys of a sequence, else the key and its aliases. */
export function formatKeys(keys: ShortcutKeys, isMac: boolean = IS_MAC): string[] {
  if ('sequence' in keys) return keys.sequence.map(keyLabel);
  const modifiers = [
    keys.mod && (isMac ? '⌘' : 'Ctrl'),
    keys.alt && (isMac ? '⌥' : 'Alt'),
    keys.shift && '⇧',
  ].filter((label): label is string => Boolean(label));
  return [keys.key, ...(keys.aliases ?? [])].map((key) =>
    [...modifiers, modifiers.length > 0 && key === 'Enter' ? '↵' : keyLabel(key)].join(
      isMac ? '' : '+',
    ),
  );
}

/** The key hint for a button that has a shortcut. */
export function shortcutHint(id: ShortcutId, isMac: boolean = IS_MAC): string {
  const definition = SHORTCUT_DEFINITIONS.find((d) => d.id === id);
  return definition ? formatKeys(definition.keys, isMac).join(' ') : '';
}
