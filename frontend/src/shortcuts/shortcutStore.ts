import type { ShortcutId } from './definitions';

/** Return `false` for "not mine": the key press is then left to the browser and the page. */
export type ShortcutHandler = (event: KeyboardEvent) => void | false;

interface Registration {
  handler: ShortcutHandler;
  listed: boolean;
}

export interface ShortcutStore {
  /** Adds a handler and returns the function that removes it. */
  register: (id: ShortcutId, handler: ShortcutHandler, listed?: boolean) => () => void;
  /** The handler registered last, or undefined when the shortcut is not in use. */
  handlerOf: (id: ShortcutId) => ShortcutHandler | undefined;
  subscribe: (listener: () => void) => () => void;
  /** Ids the cheat sheet shows. The same set object until a registration changes. */
  listedIds: () => ReadonlySet<ShortcutId>;
}

export function createShortcutStore(): ShortcutStore {
  const registrations = new Map<ShortcutId, Registration[]>();
  const listeners = new Set<() => void>();
  let listed: ReadonlySet<ShortcutId> = new Set();

  const changed = () => {
    listed = new Set(
      [...registrations].filter(([, stack]) => stack.at(-1)?.listed).map(([id]) => id),
    );
    listeners.forEach((listener) => listener());
  };

  return {
    register(id, handler, isListed = true) {
      const registration: Registration = { handler, listed: isListed };
      registrations.set(id, [...(registrations.get(id) ?? []), registration]);
      changed();
      return () => {
        registrations.set(id, (registrations.get(id) ?? []).filter((r) => r !== registration));
        changed();
      };
    },
    handlerOf: (id) => registrations.get(id)?.at(-1)?.handler,
    subscribe(listener) {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    listedIds: () => listed,
  };
}
