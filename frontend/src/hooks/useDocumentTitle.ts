import { useEffect, useId, useSyncExternalStore } from 'react';

const APP_NAME = 'AccessFlow';

interface Entry {
  id: string;
  title: string;
}

/** The titles of the mounted pages and page sections; the one mounted last names the tab. */
let entries: readonly Entry[] = [];
const listeners = new Set<() => void>();

/** The name of the page on screen, or `null` while it has none. */
export const currentPageTitle = (): string | null => entries.at(-1)?.title ?? null;

function update(next: readonly Entry[]) {
  entries = next;
  const title = currentPageTitle();
  document.title = title === null ? APP_NAME : `${title} · ${APP_NAME}`;
  listeners.forEach((listener) => listener());
}

/** Names the browser tab after the page while the caller is mounted. Blank means no name yet. */
export function useDocumentTitle(title: string): void {
  const id = useId();
  const name = title.trim();
  // Two effects, so that a page whose title changes keeps its place.
  useEffect(() => () => update(entries.filter((entry) => entry.id !== id)), [id]);
  useEffect(() => {
    const entry = { id, title: name };
    if (name === '') update(entries.filter((e) => e.id !== id));
    else if (entries.some((e) => e.id === id)) update(entries.map((e) => (e.id === id ? entry : e)));
    else update([...entries, entry]);
  }, [id, name]);
}

/** `currentPageTitle`, rendering again when it changes. */
export function useCurrentPageTitle(): string | null {
  return useSyncExternalStore((listener) => {
    listeners.add(listener);
    return () => listeners.delete(listener);
  }, currentPageTitle);
}
