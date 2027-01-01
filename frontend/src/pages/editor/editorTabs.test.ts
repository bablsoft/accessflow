import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  EDITOR_TAB_TITLE_MAX,
  EDITOR_TABS_MAX,
  activateTab,
  activeTab,
  addTab,
  closeStoredTab,
  closeTab,
  emptyTabsState,
  isTabBlank,
  loadEditorTabs,
  openInTab,
  renameTab,
  replaceTab,
  saveEditorTabs,
  updateTab,
  type EditorTab,
  type EditorTabsState,
} from './editorTabs';

const KEY = 'af-editor-tabs:u1';
const LEGACY_KEY = 'af-editor-draft:u1';

const tab = (id: string, over: Partial<EditorTab> = {}): EditorTab => ({
  id,
  title: null,
  datasourceId: 'ds',
  sql: `select '${id}'`,
  justification: '',
  resubmissionOf: null,
  ...over,
});
const stateOf = (activeId: string, ...tabs: EditorTab[]): EditorTabsState => ({ activeId, tabs });
const abc = (activeId: string) => stateOf(activeId, tab('a'), tab('b'), tab('c'));
const store = (value: unknown) => sessionStorage.setItem(KEY, JSON.stringify(value));

afterEach(() => {
  sessionStorage.clear();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

describe('editorTabs transitions', () => {
  it('starts with one blank, active tab', () => {
    const state = emptyTabsState();
    expect(state.tabs).toEqual([
      {
        id: state.activeId,
        title: null,
        datasourceId: null,
        sql: '',
        justification: '',
        resubmissionOf: null,
      },
    ]);
    expect(isTabBlank(activeTab(state))).toBe(true);
  });

  it('gives tabs distinct ids, also over plain HTTP where randomUUID is missing', () => {
    expect(emptyTabsState().activeId).not.toBe(emptyTabsState().activeId);
    vi.stubGlobal('crypto', {});
    const first = emptyTabsState().activeId;
    expect(first).toBeTruthy();
    expect(emptyTabsState().activeId).not.toBe(first);
  });

  it('adds a seeded tab at the end and activates it, leaving the input alone', () => {
    const before = stateOf('a', tab('a'));
    const after = addTab(before, { sql: 'select 2', datasourceId: 'ds-2' });
    expect(before.tabs).toHaveLength(1);
    expect(after.tabs).toHaveLength(2);
    expect(activeTab(after)).toMatchObject({ sql: 'select 2', datasourceId: 'ds-2', title: null });
    expect(after.tabs[1]!.id).toBe(after.activeId);
  });

  it('does not add a tab past the cap', () => {
    let state = emptyTabsState();
    for (let i = 1; i < EDITOR_TABS_MAX; i += 1) state = addTab(state);
    expect(state.tabs).toHaveLength(EDITOR_TABS_MAX);
    expect(addTab(state)).toBe(state);
  });

  it.each([
    ['the right neighbour', 'b', 'b', 'c'],
    ['the left neighbour when there is no right one', 'c', 'c', 'b'],
    ['the active tab when another one closes', 'a', 'b', 'a'],
  ])('closing a tab activates %s', (_case, active, closed, expected) => {
    const after = closeTab(abc(active), closed);
    expect(after.activeId).toBe(expected);
    expect(after.tabs.map((t) => t.id)).not.toContain(closed);
    expect(after.tabs).toHaveLength(2);
  });

  it('puts a fresh tab in the place of another one and activates it', () => {
    const after = replaceTab(abc('a'), 'b', { sql: 'select new' });
    expect(after.tabs.map((t) => t.sql)).toEqual(["select 'a'", 'select new', "select 'c'"]);
    expect(activeTab(after)).toMatchObject({ sql: 'select new', title: null, datasourceId: null });
    expect(after.activeId).not.toBe('b');
    const state = abc('a');
    expect(replaceTab(state, 'x', { sql: 'no' })).toBe(state);
  });

  it('opens a query in a blank active tab, else in a new one, and never at the cap', () => {
    const blank = stateOf('b', tab('a'), tab('b', { sql: ' ', datasourceId: 'ds-b' }));
    const inBlank = openInTab(blank, { sql: 'select new' })!;
    expect(inBlank.tabs).toHaveLength(2);
    // Without one of its own it stays on the datasource the user was working on.
    expect(activeTab(inBlank)).toMatchObject({ sql: 'select new', datasourceId: 'ds-b' });
    // A new id, so that the page mounts it anew.
    expect(inBlank.activeId).not.toBe('b');

    const beside = openInTab(abc('b'), { datasourceId: 'ds-new' })!;
    expect(beside.tabs.slice(0, 3)).toEqual(abc('b').tabs);
    expect(activeTab(beside)).toMatchObject({ sql: '', datasourceId: 'ds-new' });

    const full = Array.from({ length: EDITOR_TABS_MAX }, (_, i) => tab(`t${i}`));
    expect(openInTab(stateOf('t0', ...full), { sql: 'x' })).toBeNull();
    full[3] = tab('t3', { sql: '', title: 'Later' });
    const elsewhere = openInTab(stateOf('t0', ...full), { sql: 'x' })!;
    expect(elsewhere.tabs).toHaveLength(EDITOR_TABS_MAX);
    expect(elsewhere.tabs[3]).toMatchObject({ id: elsewhere.activeId, sql: 'x', title: 'Later' });
  });

  it('replaces the last tab with a fresh one on the same datasource', () => {
    const after = closeTab(stateOf('a', tab('a')), 'a');
    expect(after.tabs).toHaveLength(1);
    expect(after.activeId).not.toBe('a');
    expect(activeTab(after)).toMatchObject({ sql: '', datasourceId: 'ds' });
  });

  it('ignores an unknown tab', () => {
    const state = abc('a');
    expect(closeTab(state, 'x')).toBe(state);
    expect(activateTab(state, 'x')).toBe(state);
    expect(updateTab(state, 'x', { sql: 'no' })).toEqual(state);
  });

  it('activates and updates the named tab only', () => {
    expect(activateTab(abc('a'), 'c').activeId).toBe('c');
    const after = updateTab(abc('a'), 'b', { sql: 'changed' });
    expect(after.tabs).toEqual([tab('a'), tab('b', { sql: 'changed' }), tab('c')]);
  });

  it('trims and caps a title, and takes a blank one as the default', () => {
    const rename = (title: string) => activeTab(renameTab(stateOf('a', tab('a')), 'a', title)).title;
    expect(rename('  Orders  ')).toBe('Orders');
    expect(rename('x'.repeat(EDITOR_TAB_TITLE_MAX + 5))).toBe('x'.repeat(EDITOR_TAB_TITLE_MAX));
    expect(rename('   ')).toBeNull();
  });

  it('counts a tab as blank by its SQL and justification', () => {
    expect(isTabBlank(tab('a', { sql: ' \n', title: 'Named' }))).toBe(true);
    expect(isTabBlank(tab('a', { sql: '', justification: 'why' }))).toBe(false);
  });
});

describe('editorTabs storage', () => {
  it('round-trips the tabs per user', () => {
    const state = stateOf('b', tab('a', { title: 'Orders' }), tab('b', { sql: '' }));
    saveEditorTabs('u1', state);
    expect(loadEditorTabs('u1')).toEqual(state);
    expect(loadEditorTabs('u2')).toBeNull();
    expect(JSON.parse(sessionStorage.getItem(KEY)!)).toEqual({ version: 1, ...state });
  });

  it('removes the entry when there is nothing worth keeping', () => {
    saveEditorTabs('u1', stateOf('a', tab('a')));
    saveEditorTabs('u1', stateOf('a', tab('a', { sql: '  ' })));
    expect(sessionStorage.getItem(KEY)).toBeNull();
  });

  it('closes a tab from what is stored now', () => {
    saveEditorTabs('u1', abc('b'));
    closeStoredTab('u1', 'b');
    expect(loadEditorTabs('u1')).toEqual(stateOf('c', tab('a'), tab('c')));
    closeStoredTab('u1', 'a');
    closeStoredTab('u1', 'c');
    expect(sessionStorage.getItem(KEY)).toBeNull();
    closeStoredTab('u1', 'c');
    expect(sessionStorage.getItem(KEY)).toBeNull();
  });

  it('keeps which query a tab is sent in place of, and reads tabs stored without it', () => {
    // JSON leaves `undefined` out, as the build before this field did.
    const older = { ...tab('b'), resubmissionOf: undefined };
    store({ version: 1, activeId: 'a', tabs: [tab('a', { resubmissionOf: 'q-1' }), older] });
    expect(loadEditorTabs('u1')?.tabs.map((t) => t.resubmissionOf)).toEqual(['q-1', null]);
  });

  it('does nothing without a signed-in user', () => {
    saveEditorTabs(undefined, stateOf('a', tab('a')));
    closeStoredTab(undefined, 'a');
    expect(sessionStorage.length).toBe(0);
    expect(loadEditorTabs(undefined)).toBeNull();
  });

  it.each([
    ['null', null],
    ['another version', { version: 2, activeId: 'a', tabs: [tab('a')] }],
    ['tabs that are no array', { version: 1, activeId: 'a', tabs: { 0: tab('a') } }],
    ['no tab', { version: 1, activeId: 'a', tabs: [] }],
    ['malformed tabs only', { version: 1, activeId: 'a', tabs: [null, 'x', { id: 'a' }] }],
    ['a single blank tab', { version: 1, activeId: 'a', tabs: [tab('a', { sql: ' ' })] }],
  ])('restores nothing from %s', (_case, value) => {
    store(value);
    expect(loadEditorTabs('u1')).toBeNull();
  });

  it('restores nothing from malformed JSON', () => {
    sessionStorage.setItem(KEY, '{not json');
    expect(loadEditorTabs('u1')).toBeNull();
  });

  it('drops malformed tabs and repairs an active id that names none', () => {
    store({
      version: 1,
      activeId: 'bad-sql',
      tabs: [
        { ...tab('bad-sql'), sql: 1 },
        { ...tab('bad-reason'), justification: null },
        { ...tab(''), sql: 'no id' },
        { ...tab('a'), id: 7 },
        tab('b'),
        { ...tab('c'), title: 3, datasourceId: 7 },
      ],
    });
    expect(loadEditorTabs('u1')).toEqual(
      stateOf('b', tab('b'), tab('c', { title: null, datasourceId: null })),
    );
  });

  it('truncates to the cap', () => {
    const tabs = Array.from({ length: EDITOR_TABS_MAX + 2 }, (_, i) => tab(`t${i}`));
    store({ version: 1, activeId: `t${EDITOR_TABS_MAX + 1}`, tabs });
    const state = loadEditorTabs('u1');
    expect(state?.tabs).toHaveLength(EDITOR_TABS_MAX);
    expect(state?.activeId).toBe('t0');
  });

  it('survives storage that throws', () => {
    const fail = () => {
      throw new Error('denied');
    };
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(fail);
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(fail);
    vi.spyOn(Storage.prototype, 'removeItem').mockImplementation(fail);
    expect(loadEditorTabs('u1')).toBeNull();
    expect(() => saveEditorTabs('u1', stateOf('a', tab('a')))).not.toThrow();
    expect(() => saveEditorTabs('u1', emptyTabsState())).not.toThrow();
    expect(() => closeStoredTab('u1', 'a')).not.toThrow();
  });
});

describe('editorTabs legacy draft', () => {
  const draft = { datasourceId: 'ds', sql: 'select 1', justification: 'why' };
  const storeLegacy = (value: unknown) =>
    sessionStorage.setItem(LEGACY_KEY, typeof value === 'string' ? value : JSON.stringify(value));

  it('takes the draft of the previous build over once, as one tab', () => {
    storeLegacy(draft);
    const state = loadEditorTabs('u1');
    expect(state?.tabs).toHaveLength(1);
    expect(activeTab(state!)).toMatchObject({ ...draft, title: null });
    expect(sessionStorage.getItem(LEGACY_KEY)).toBeNull();
    // A second read (StrictMode, a dropped render) finds the same tab.
    expect(loadEditorTabs('u1')).toEqual(state);
  });

  it('prefers stored tabs and leaves the draft alone', () => {
    storeLegacy(draft);
    store({ version: 1, ...stateOf('a', tab('a')) });
    expect(loadEditorTabs('u1')?.activeId).toBe('a');
    expect(sessionStorage.getItem(LEGACY_KEY)).not.toBeNull();
  });

  it('ignores malformed, mistyped and blank drafts', () => {
    for (const bad of ['{not json', 'null', { sql: 1, justification: 'x' }, { sql: ' ', justification: '' }]) {
      storeLegacy(bad);
      expect(loadEditorTabs('u1')).toBeNull();
    }
    storeLegacy({ sql: 'x', justification: '', datasourceId: 7 });
    expect(activeTab(loadEditorTabs('u1')!)).toMatchObject({ datasourceId: null, sql: 'x' });
  });

  it('keeps the draft when the tabs cannot be written', () => {
    storeLegacy(draft);
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new Error('quota');
    });
    expect(activeTab(loadEditorTabs('u1')!)).toMatchObject(draft);
    expect(sessionStorage.getItem(LEGACY_KEY)).not.toBeNull();
  });

  it('does not bring the draft back once the tabs are saved blank', () => {
    storeLegacy(draft);
    saveEditorTabs('u1', emptyTabsState());
    expect(loadEditorTabs('u1')).toBeNull();
  });
});
