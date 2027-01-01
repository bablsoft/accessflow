/**
 * The queries open in the editor, kept so that leaving the page (to check a table, open a
 * notification) does not lose them. Stored in `sessionStorage`: they survive navigation and a reload
 * of this browser tab, and are gone when it closes — SQL can carry literal data, so it is not kept
 * longer.
 */
export interface EditorTab {
  id: string;
  /** `null` means the default numbered label. */
  title: string | null;
  datasourceId: string | null;
  sql: string;
  justification: string;
  /** The declined query this one is sent in place of (#1458). */
  resubmissionOf: string | null;
}

export interface EditorTabsState {
  activeId: string;
  /** Never empty. */
  tabs: EditorTab[];
}

export type EditorTabContent = Omit<EditorTab, 'id' | 'title'>;

export const EDITOR_TABS_MAX = 10;
export const EDITOR_TAB_TITLE_MAX = 40;

const VERSION = 1;
const key = (userId: string) => `af-editor-tabs:${userId}`;
/** Where the single draft was kept before there were tabs. */
const legacyKey = (userId: string) => `af-editor-draft:${userId}`;

/** `crypto.randomUUID` exists only in secure contexts; AccessFlow can also be served over HTTP. */
function newTabId(): string {
  return typeof crypto.randomUUID === 'function'
    ? crypto.randomUUID()
    : `${Date.now().toString(36)}-${Math.random().toString(36).slice(2)}`;
}

type TabSeed = Partial<Omit<EditorTab, 'id'>>;

function newTab(seed: TabSeed = {}): EditorTab {
  return {
    id: newTabId(),
    title: null,
    datasourceId: null,
    sql: '',
    justification: '',
    resubmissionOf: null,
    ...seed,
  };
}

function oneTab(tab: EditorTab): EditorTabsState {
  return { activeId: tab.id, tabs: [tab] };
}

function normalizeTitle(title: string): string | null {
  return title.trim().slice(0, EDITOR_TAB_TITLE_MAX).trim() || null;
}

export function emptyTabsState(): EditorTabsState {
  return oneTab(newTab());
}

export function activeTab(state: EditorTabsState): EditorTab {
  return state.tabs.find((tab) => tab.id === state.activeId) ?? state.tabs[0]!;
}

/** Nothing in it worth keeping; a chosen datasource or a title alone does not count. */
export function isTabBlank(tab: EditorTab): boolean {
  return !tab.sql.trim() && !tab.justification.trim();
}

/** Opens a tab at the end and activates it; does nothing at the cap. */
export function addTab(
  state: EditorTabsState,
  seed?: Partial<EditorTabContent>,
): EditorTabsState {
  if (state.tabs.length >= EDITOR_TABS_MAX) return state;
  const tab = newTab(seed);
  return { activeId: tab.id, tabs: [...state.tabs, tab] };
}

/** Puts a fresh tab in the place of `id` and activates it. The new id makes the page mount it anew. */
export function replaceTab(
  state: EditorTabsState,
  id: string,
  seed: TabSeed,
): EditorTabsState {
  if (!state.tabs.some((tab) => tab.id === id)) return state;
  const fresh = newTab(seed);
  return { activeId: fresh.id, tabs: state.tabs.map((tab) => (tab.id === id ? fresh : tab)) };
}

/**
 * Opens a query that comes from outside the editor: in the active tab when that is blank, else in a
 * new one, else in another blank one. `null` when something would have to give way. Content that
 * names no datasource is for the one the user was working on.
 */
export function openInTab(
  state: EditorTabsState,
  content: Partial<EditorTabContent>,
): EditorTabsState | null {
  const active = activeTab(state);
  const seed = { datasourceId: active.datasourceId, ...content };
  if (!isTabBlank(active) && state.tabs.length < EDITOR_TABS_MAX) return addTab(state, seed);
  const blank = isTabBlank(active) ? active : state.tabs.find(isTabBlank);
  // A name the user gave the blank tab stays.
  return blank ? replaceTab(state, blank.id, { ...seed, title: blank.title }) : null;
}

/**
 * Closing the active tab activates its right neighbour, else the left. The last one is replaced by
 * a blank tab on the same datasource.
 */
export function closeTab(state: EditorTabsState, id: string): EditorTabsState {
  const index = state.tabs.findIndex((tab) => tab.id === id);
  const closed = state.tabs[index];
  if (!closed) return state;
  const tabs = state.tabs.filter((tab) => tab.id !== id);
  const neighbour = tabs[index] ?? tabs[index - 1];
  if (!neighbour) return oneTab(newTab({ datasourceId: closed.datasourceId }));
  return { activeId: state.activeId === id ? neighbour.id : state.activeId, tabs };
}

export function activateTab(state: EditorTabsState, id: string): EditorTabsState {
  return state.tabs.some((tab) => tab.id === id) ? { ...state, activeId: id } : state;
}

function patchTab(state: EditorTabsState, id: string, patch: Partial<EditorTab>): EditorTabsState {
  return { ...state, tabs: state.tabs.map((tab) => (tab.id === id ? { ...tab, ...patch } : tab)) };
}

export function updateTab(
  state: EditorTabsState,
  id: string,
  patch: Partial<EditorTabContent>,
): EditorTabsState {
  return patchTab(state, id, patch);
}

/** A blank title puts the default label back. */
export function renameTab(state: EditorTabsState, id: string, title: string): EditorTabsState {
  return patchTab(state, id, { title: normalizeTitle(title) });
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null;
}

function parseContent(value: Record<string, unknown>): EditorTabContent | null {
  const { datasourceId, sql, justification, resubmissionOf } = value;
  if (typeof sql !== 'string' || typeof justification !== 'string') return null;
  return {
    datasourceId: typeof datasourceId === 'string' ? datasourceId : null,
    sql,
    justification,
    resubmissionOf: typeof resubmissionOf === 'string' ? resubmissionOf : null,
  };
}

function parseTab(value: unknown): EditorTab | null {
  if (!isRecord(value) || typeof value.id !== 'string' || !value.id) return null;
  const content = parseContent(value);
  if (!content) return null;
  return {
    id: value.id,
    title: typeof value.title === 'string' ? normalizeTitle(value.title) : null,
    ...content,
  };
}

function hasNothingToKeep({ tabs }: EditorTabsState): boolean {
  return tabs.length === 1 && tabs.every(isTabBlank);
}

function parseState(raw: string): EditorTabsState | null {
  const parsed: unknown = JSON.parse(raw);
  if (!isRecord(parsed) || parsed.version !== VERSION || !Array.isArray(parsed.tabs)) return null;
  const tabs = parsed.tabs
    .map(parseTab)
    .filter((tab) => tab !== null)
    .slice(0, EDITOR_TABS_MAX);
  const first = tabs[0];
  if (!first) return null;
  const active = tabs.find((tab) => tab.id === parsed.activeId) ?? first;
  const state = { activeId: active.id, tabs };
  return hasNothingToKeep(state) ? null : state;
}

function parseLegacyDraft(raw: string): EditorTabsState | null {
  const parsed: unknown = JSON.parse(raw);
  const content = isRecord(parsed) ? parseContent(parsed) : null;
  if (!content) return null;
  const tab = newTab(content);
  return isTabBlank(tab) ? null : oneTab(tab);
}

function write(userId: string, { activeId, tabs }: EditorTabsState): void {
  sessionStorage.setItem(key(userId), JSON.stringify({ version: VERSION, activeId, tabs }));
}

/** Removes the old key too: a draft that could not be taken over must not outlive its query. */
function remove(userId: string): void {
  sessionStorage.removeItem(key(userId));
  sessionStorage.removeItem(legacyKey(userId));
}

/** Takes over a draft written before there were tabs, so an upgrade does not lose it. */
function migrateLegacyDraft(userId: string): EditorTabsState | null {
  const raw = sessionStorage.getItem(legacyKey(userId));
  const state = raw ? parseLegacyDraft(raw) : null;
  if (!state) return null;
  try {
    // Written before the old key goes: React may run the caller twice, or drop its render.
    write(userId, state);
    sessionStorage.removeItem(legacyKey(userId));
  } catch {
    // The old key stays, so the draft is taken over on the next visit.
  }
  return state;
}

/** The stored tabs, or `null` when there is nothing worth restoring. */
export function loadEditorTabs(userId: string | undefined): EditorTabsState | null {
  if (!userId) return null;
  try {
    const raw = sessionStorage.getItem(key(userId));
    return raw ? parseState(raw) : migrateLegacyDraft(userId);
  } catch {
    return null;
  }
}

/** Saves the tabs, or removes them when there is nothing worth keeping. */
export function saveEditorTabs(userId: string | undefined, state: EditorTabsState): void {
  if (!userId) return;
  try {
    if (hasNothingToKeep(state)) {
      remove(userId);
    } else {
      write(userId, state);
    }
  } catch {
    // Storage can be unavailable (private mode, quota); the editor works without it.
  }
}

/**
 * Closes a tab in storage only, from what is stored now: the answer to a submission can arrive when
 * the page that sent it is gone and the other tabs have been edited since.
 */
export function closeStoredTab(userId: string | undefined, id: string): void {
  const stored = loadEditorTabs(userId);
  if (stored) saveEditorTabs(userId, closeTab(stored, id));
}
