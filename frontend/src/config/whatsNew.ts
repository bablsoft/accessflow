export interface WhatsNewItem {
  id: string;
  /** The sidebar entry the item is about. Only who has it sees the item, with a button that opens it. */
  navId?: string;
}

export interface WhatsNewRelease {
  /** `x.y.0`, without a suffix. */
  version: string;
  /** Five at most. The card on the dashboard shows the first three the user may see. */
  items: readonly WhatsNewItem[];
}

/**
 * What the app tells its users about each release (#1473), newest first, three releases at most. It
 * ships with the app and is never fetched. `prep-gh-release` adds a release and drops the oldest.
 */
export const WHATS_NEW: readonly WhatsNewRelease[] = [
  {
    version: '2.11.0',
    items: [
      { id: 'guided_tours', navId: 'dashboard' },
      { id: 'getting_started', navId: 'dashboard' },
      { id: 'help_menu' },
    ],
  },
];

/** Where the `title` and `body` of an item are in the locale files. */
export const whatsNewTextKey = (version: string, itemId: string): string =>
  `whats_new.releases.${version.replaceAll('.', '_')}.${itemId}`;
