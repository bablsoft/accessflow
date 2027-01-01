import { describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { App, ConfigProvider } from 'antd';
import { useState } from 'react';
import '@/i18n';
import { EditorTabStrip } from './EditorTabStrip';
import {
  activateTab,
  addTab,
  closeTab,
  EDITOR_TABS_MAX,
  renameTab,
  type EditorTab,
  type EditorTabsState,
} from './editorTabs';

const tab = (id: string, over: Partial<EditorTab> = {}): EditorTab => ({
  id,
  title: null,
  datasourceId: 'ds',
  sql: '',
  justification: '',
  resubmissionOf: null,
  ...over,
});

const onClose = vi.fn();
const onRename = vi.fn();

function Harness({ initial }: { initial: EditorTabsState }) {
  const [state, setState] = useState(initial);
  return (
    // Without motion, which jsdom never ends, a dialog is gone once it is closed.
    <ConfigProvider theme={{ token: { motion: false } }}><App>
      <EditorTabStrip
        id="strip"
        panelId="panel"
        tabs={state.tabs}
        activeId={state.activeId}
        datasourceName={(t) => `Datasource of ${t.id}`}
        onActivate={(id) => setState((s) => activateTab(s, id))}
        onAdd={() => setState((s) => addTab(s))}
        onClose={(id) => {
          onClose(id);
          setState((s) => closeTab(s, id));
        }}
        onRename={(id, title) => {
          onRename(id, title);
          setState((s) => renameTab(s, id, title));
        }}
      />
    </App></ConfigProvider>
  );
}

function setup(tabs: EditorTab[], activeId = tabs[0]!.id) {
  onClose.mockReset();
  onRename.mockReset();
  return render(<Harness initial={{ tabs, activeId }} />);
}

const getTab = (name: string) => screen.getByRole('tab', { name });
const names = () => screen.getAllByRole('tab').map((t) => t.textContent?.trim());
const active = () => screen.getByRole('tab', { selected: true });

describe('EditorTabStrip', () => {
  it('names tabs, their close buttons and their panel', () => {
    setup([tab('a'), tab('b', { title: 'Orders', sql: 'select 1' })]);
    expect(getTab('Query 1')).toHaveAttribute('aria-posinset', '1');
    expect(getTab('Query 1')).toHaveAttribute('aria-setsize', '2');
    // The dot is not colour alone.
    expect(getTab('Orders has a query')).toBeInTheDocument();
    expect(screen.getByTitle('Datasource of b')).toBeInTheDocument();
    // Fails when an AntD upgrade changes the nodes these names are put on.
    expect(screen.getByRole('button', { name: 'Close Query 1' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Close Orders' })).toBeInTheDocument();
    for (const t of screen.getAllByRole('tab')) expect(t).toHaveAttribute('aria-controls', 'panel');
    expect(getTab('Query 1').id).toBe('strip-tab-a');
    // Sixteen e2e specs take the first combobox of the page for the datasource picker.
    expect(screen.queryByRole('combobox')).toBeNull();
  });

  it('activates a tab by click and by keyboard', () => {
    setup([tab('a'), tab('b')]);
    fireEvent.click(getTab('Query 2'));
    expect(active()).toHaveTextContent('Query 2');
    act(() => getTab('Query 2').focus());
    // The focused tab still reads as its own name, without AntD's English "Tab 2 of 2".
    expect(getTab('Query 2')).toHaveFocus();
    fireEvent.keyDown(getTab('Query 2'), { code: 'ArrowLeft', key: 'ArrowLeft' });
    expect(getTab('Query 1')).toHaveFocus();
    expect(active()).toHaveTextContent('Query 2');
    fireEvent.keyDown(getTab('Query 1'), { code: 'Enter', key: 'Enter' });
    expect(active()).toHaveTextContent('Query 1');
  });

  it('adds tabs up to the limit, then says why it cannot', async () => {
    setup(Array.from({ length: EDITOR_TABS_MAX - 1 }, (_, i) => tab(`t${i}`)));
    const add = screen.getByTestId('editor-tab-add');
    expect(add).toHaveAccessibleName('New tab');
    fireEvent.click(add);
    expect(screen.getAllByRole('tab')).toHaveLength(EDITOR_TABS_MAX);
    expect(add).toBeDisabled();
    // A disabled button cannot keep the focus.
    expect(active()).toHaveFocus();
    fireEvent.pointerEnter(add);
    fireEvent.mouseEnter(add);
    expect(await screen.findByText(/You can have up to 10 tabs open/)).toBeInTheDocument();
  });

  it('closes a blank tab at once and puts the focus on the active one', () => {
    setup([tab('a'), tab('b')]);
    fireEvent.click(screen.getByRole('button', { name: 'Close Query 1' }));
    expect(onClose).toHaveBeenCalledWith('a');
    expect(names()).toEqual(['Query 1']);
    expect(active()).toHaveFocus();
  });

  it('asks before it closes a tab with content', async () => {
    setup([tab('a', { title: 'Orders', sql: 'select 1' }), tab('b', { justification: 'why' })]);
    const second = getTab('Query 2');
    fireEvent.click(screen.getByRole('button', { name: 'Close Orders' }));
    let dialog = await screen.findByRole('dialog');
    expect(dialog).toHaveTextContent('Close “Orders”?');
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(onClose).not.toHaveBeenCalled();

    act(() => second.focus());
    fireEvent.keyDown(second, { code: 'Delete', key: 'Delete' });
    dialog = await screen.findByRole('dialog');
    fireEvent.click(within(dialog).getByRole('button', { name: 'Close tab' }));
    await waitFor(() => expect(onClose).toHaveBeenCalledWith('b'));
    await waitFor(() => expect(active()).toHaveFocus());
  });

  it('renames with F2, and takes Space, arrows and Backspace as text', () => {
    setup([tab('a'), tab('b')]);
    fireEvent.keyDown(getTab('Query 1'), { key: 'F2' });
    const input = screen.getByRole('textbox', { name: 'Tab name' });
    expect(input).toHaveFocus();
    expect(input).toHaveAttribute('maxlength', '40');
    for (const key of ['Backspace', 'Delete', 'ArrowRight', 'Home']) {
      fireEvent.keyDown(input, { key, code: key });
    }
    expect(fireEvent.keyDown(input, { key: ' ', code: 'Space' })).toBe(true);
    expect(onClose).not.toHaveBeenCalled();
    expect(input).toHaveFocus();

    fireEvent.change(input, { target: { value: 'Late orders' } });
    fireEvent.keyDown(input, { key: 'Enter', code: 'Enter' });
    expect(onRename).toHaveBeenCalledExactlyOnceWith('a', 'Late orders');
    expect(names()).toEqual(['Late orders', 'Query 2']);
    expect(active()).toHaveFocus();
  });

  it('goes back to the tab that was renamed, also when another one is active', () => {
    setup([tab('a'), tab('b')]);
    fireEvent.keyDown(getTab('Query 2'), { key: 'F2' });
    fireEvent.keyDown(screen.getByRole('textbox'), { key: 'Escape' });
    expect(getTab('Query 2')).toHaveFocus();
    expect(active()).toHaveTextContent('Query 1');
  });

  it('renames on a double click and keeps the name on blur', () => {
    setup([tab('a'), tab('b')]);
    fireEvent.doubleClick(screen.getByText('Query 2'));
    const input = screen.getByRole('textbox');
    fireEvent.change(input, { target: { value: 'Totals' } });
    act(() => input.blur());
    expect(onRename).toHaveBeenCalledExactlyOnceWith('b', 'Totals');
    expect(screen.queryByRole('textbox')).toBeNull();
  });

  it('gives a rename up on Escape, and keeps no default name as a title', () => {
    setup([tab('a')]);
    fireEvent.keyDown(getTab('Query 1'), { key: 'F2' });
    fireEvent.change(screen.getByRole('textbox'), { target: { value: 'no' } });
    fireEvent.keyDown(screen.getByRole('textbox'), { key: 'Escape' });
    expect(names()).toEqual(['Query 1']);
    expect(active()).toHaveFocus();

    fireEvent.keyDown(getTab('Query 1'), { key: 'F2' });
    fireEvent.keyDown(screen.getByRole('textbox'), { key: 'Enter', code: 'Enter' });
    expect(onRename).not.toHaveBeenCalled();
  });

  it('ignores F2 outside a tab', () => {
    setup([tab('a')]);
    fireEvent.keyDown(screen.getByTestId('editor-tab-add'), { key: 'F2' });
    fireEvent.keyDown(screen.getByRole('button', { name: 'Close Query 1' }), { key: 'F2' });
    expect(screen.queryByRole('textbox')).toBeNull();
  });
});
