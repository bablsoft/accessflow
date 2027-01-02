import { useEffect, useMemo, useState, type ReactNode } from 'react';
import { usePreferencesStore } from '@/store/preferencesStore';
import {
  isCharacter,
  matches,
  normalizeKey,
  SHORTCUT_DEFINITIONS,
  type ShortcutDefinition,
} from './definitions';
import { ShortcutSheetContext, ShortcutStoreContext } from './shortcutContext';
import { createShortcutStore, type ShortcutStore } from './shortcutStore';

const TYPING = 'input, textarea, select, [contenteditable="true"], [role="dialog"], [role="combobox"]';
/** Worked with the keyboard, where a stray `A` must not approve the row behind them. */
const POPUPS = '[role="menu"], .af-column-chooser, .af-saved-views';
const OPEN_MODAL = '.ant-modal-wrap:not([style*="display: none"]), .ant-tour';
const MODIFIER_KEYS = ['Shift', 'Control', 'Alt', 'Meta', 'AltGraph', 'CapsLock'];
const SEQUENCE_TIMEOUT_MS = 1000;

const CHORDS = SHORTCUT_DEFINITIONS.filter((d) => d.whileTyping);
const PLAIN = SHORTCUT_DEFINITIONS.filter((d) => !d.whileTyping);

const sequenceOf = ({ keys }: ShortcutDefinition) => ('sequence' in keys ? keys.sequence : null);
const startsSequence = (key: string) => PLAIN.some((d) => sequenceOf(d)?.[0] === key);

/** Attaches the app's keyboard shortcuts to `window`; returns the function that detaches them. */
function listen(store: ShortcutStore): () => void {
  let pending: string | null = null;
  let timer: ReturnType<typeof setTimeout> | undefined;
  const setPending = (key: string | null) => {
    clearTimeout(timer);
    pending = key;
    if (key !== null) timer = setTimeout(() => { pending = null; }, SEQUENCE_TIMEOUT_MS);
  };

  const run = (definition: ShortcutDefinition | undefined, event: KeyboardEvent) => {
    const handler = definition && store.handlerOf(definition.id);
    if (!handler || handler(event) === false) return;
    event.preventDefault();
    event.stopPropagation();
  };

  // Capture phase: CodeMirror binds Mod-Enter itself and would swallow the event otherwise.
  const onChord = (event: KeyboardEvent) => {
    const definition = CHORDS.find((d) => matches(event, d.keys));
    if (!definition) return;
    setPending(null);
    if (!definition.whileModal && document.querySelector(OPEN_MODAL)) return;
    run(definition, event);
  };

  // Bubble phase: an open menu, a tab list or a popup that handled the key has the first say.
  const onPlainKey = (event: KeyboardEvent) => {
    // Shift goes down before the `?` it is held for.
    if (MODIFIER_KEYS.includes(event.key)) return;
    const first = pending;
    setPending(null);
    if (event.defaultPrevented || event.metaKey || event.ctrlKey || event.altKey) return;
    const target = event.target as HTMLElement | null;
    if (target?.closest?.(`${TYPING}, ${POPUPS}`) || document.querySelector(OPEN_MODAL)) {
      return;
    }
    const key = normalizeKey(event.key);
    if (isCharacter(key) && !usePreferencesStore.getState().characterShortcuts) return;
    if (startsSequence(key)) {
      setPending(key);
      return;
    }
    if (first !== null) {
      // The second key belongs to the sequence even when it leads nowhere: `g` then `a` must not
      // approve the selected request for a user who has no such destination.
      run(PLAIN.find((d) => sequenceOf(d)?.[0] === first && sequenceOf(d)?.[1] === key), event);
      return;
    }
    const definition = PLAIN.find((d) => matches(event, d.keys));
    // A held key counts once, so holding the `a` of `g` `a` does not go on to approve.
    if (event.repeat && !definition?.whileHeld) return;
    run(definition, event);
  };

  window.addEventListener('keydown', onChord, true);
  window.addEventListener('keydown', onPlainKey);
  return () => {
    setPending(null);
    window.removeEventListener('keydown', onChord, true);
    window.removeEventListener('keydown', onPlainKey);
  };
}

/** The only keyboard-shortcut listener of the app. Mounted once, around the signed-in shell. */
export function ShortcutProvider({ children }: { children: ReactNode }) {
  const [store] = useState(createShortcutStore);
  const [open, setOpen] = useState(false);
  const sheet = useMemo(() => ({ open, setOpen }), [open]);
  useEffect(() => listen(store), [store]);
  return (
    <ShortcutStoreContext.Provider value={store}>
      <ShortcutSheetContext.Provider value={sheet}>{children}</ShortcutSheetContext.Provider>
    </ShortcutStoreContext.Provider>
  );
}
