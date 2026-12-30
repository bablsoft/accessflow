import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { App, ConfigProvider } from 'antd';
import { AxiosError, AxiosHeaders } from 'axios';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import '@/i18n';
import { useListUrlState } from '@/hooks/useListUrlState';
import { useDefaultView } from '@/hooks/useSavedViews';
import { usePreferencesStore } from '@/store/preferencesStore';
import type { SavedView, SaveSavedViewInput } from '@/types/api';
import { enumParam, instantParam, pageParam } from '@/utils/listUrlParams';

const api = vi.hoisted(() => ({
  listSavedViews: vi.fn(),
  createSavedView: vi.fn(),
  updateSavedView: vi.fn(),
  deleteSavedView: vi.fn(),
}));
vi.mock('@/api/savedViews', async () => ({
  ...(await vi.importActual<typeof import('@/api/savedViews')>('@/api/savedViews')),
  ...api,
}));

const { SavedViewsPicker } = await import('../SavedViewsPicker');

const SPEC = {
  status: enumParam(['OPEN', 'FAILED'] as const),
  from: instantParam(),
  page: pageParam(),
};
const COLUMNS = [
  { key: 'id', label: 'ID', locked: true },
  { key: 'risk', label: 'Risk' },
];
const FROM = 'from=2026-05-01T00:00:00.000Z';

/** The server: writes change it, and the next read shows them. */
let stored: SavedView[];
const onApply = vi.fn();

const view = (id: string, name: string, partial: Partial<SavedView> = {}): SavedView => ({
  id,
  list: 'queries',
  name,
  is_default: false,
  state: { v: 1, filters: { status: 'FAILED' }, hidden_columns: ['risk'] },
  created_at: '',
  updated_at: '',
  ...partial,
});

function List() {
  const listState = useListUrlState(SPEC);
  const ready = useDefaultView('queries', listState);
  return (
    <>
      <SavedViewsPicker listKey="queries" listState={listState} columns={COLUMNS} onApply={onApply} />
      <button type="button" onClick={() => listState.set({ status: 'OPEN' })}>
        open only
      </button>
      <output data-testid="url">{decodeURIComponent(useLocation().search)}</output>
      <output data-testid="ready">{String(ready)}</output>
    </>
  );
}

function mount(search = '') {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[`/list${search}`]}>
        {/* No animations: jsdom never ends one, and a dialog gives the focus back after its own. */}
        <ConfigProvider theme={{ token: { motion: false } }}>
          <App>
            <List />
          </App>
        </ConfigProvider>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

const url = () => screen.getByTestId('url').textContent;
const hidden = () => usePreferencesStore.getState().listColumns.queries;
const shown = () => document.querySelector('.af-saved-views .ant-select')!.textContent;
const ready = () => waitFor(() => expect(document.querySelector('.ant-select-loading, .ant-select-suffix .anticon-loading')).toBeNull());

async function pick(name: string) {
  fireEvent.mouseDown(screen.getByLabelText('Saved views'));
  const options = await waitFor(() => {
    const list = document.querySelector<HTMLElement>('.rc-virtual-list, .ant-select-dropdown');
    expect(list).not.toBeNull();
    return within(list!);
  });
  fireEvent.click(await options.findByTitle(name));
}
async function action(name: string | RegExp) {
  fireEvent.click(screen.getByLabelText('View actions'));
  fireEvent.click(await screen.findByRole('menuitem', { name }));
}
const dialog = () => screen.findByRole('dialog');
const submit = (modal: HTMLElement) => fireEvent.submit(modal.querySelector('form')!);

function refusal(status: number, detail: string): AxiosError {
  const config = { headers: new AxiosHeaders() };
  return new AxiosError('failed', 'ERR_BAD_REQUEST', config, null, {
    status,
    statusText: '',
    headers: {},
    config,
    data: { title: 'Conflict', detail },
  });
}

describe('SavedViewsPicker', () => {
  beforeEach(() => {
    usePreferencesStore.setState({ listColumns: {} });
    onApply.mockReset();
    stored = [view('v-1', 'Failed'), view('v-2', 'Open', { state: { filters: { status: 'OPEN' } } })];
    api.listSavedViews.mockReset().mockImplementation(() => Promise.resolve([...stored]));
    api.createSavedView.mockReset().mockImplementation((_list: string, input: SaveSavedViewInput) => {
      const created = view('v-new', input.name, { ...input, state: input.state as SavedView['state'] });
      stored = [...stored, created];
      return Promise.resolve(created);
    });
    api.updateSavedView.mockReset().mockImplementation((id: string, input: SaveSavedViewInput) => {
      stored = stored.map((v) =>
        v.id === id ? { ...v, ...input, state: input.state as SavedView['state'] } : v,
      );
      return Promise.resolve(stored.find((v) => v.id === id));
    });
    api.deleteSavedView.mockReset().mockImplementation((id: string) => {
      stored = stored.filter((v) => v.id !== id);
      return Promise.resolve();
    });
  });

  it('applies a view: its filters and columns, on the first page, with the dates kept', async () => {
    mount(`?${FROM}&page=3`);
    await ready();
    expect(shown()).toBe('All');
    await pick('Failed');
    await waitFor(() => expect(url()).toBe(`?${FROM}&status=FAILED`));
    expect(hidden()).toEqual(['risk']);
    expect(shown()).toBe('Failed');
    expect(onApply).toHaveBeenCalledTimes(1);

    await pick('Open');
    await waitFor(() => expect(url()).toBe(`?${FROM}&status=OPEN`));
    expect(hidden()).toEqual([]);

    await pick('All');
    await waitFor(() => expect(url()).toBe(''));
    expect(shown()).toBe('All');
  });

  it('marks a changed view, restores it when picked again, and names none it cannot know', async () => {
    mount('?status=FAILED');
    act(() => usePreferencesStore.getState().setHiddenColumns('queries', ['risk']));
    await waitFor(() => expect(shown()).toBe('Failed'));
    act(() => usePreferencesStore.getState().setHiddenColumns('queries', []));
    await waitFor(() => expect(shown()).toBe('FailedModified'));
    await pick('Failed');
    await waitFor(() => expect(shown()).toBe('Failed'));
    expect(hidden()).toEqual(['risk']);
  });

  it('shows no view for filters that match none', async () => {
    mount('?status=FAILED');
    await ready();
    expect(shown()).toBe('Saved views');
    fireEvent.click(screen.getByLabelText('View actions'));
    expect((await screen.findAllByRole('menuitem')).map((i) => i.textContent)).toEqual([
      'Save as new view',
    ]);
  });

  it('saves what the list shows under a new name, as the default when asked', async () => {
    mount(`?status=OPEN&${FROM}&page=2`);
    act(() => usePreferencesStore.getState().setHiddenColumns('queries', ['risk']));
    await ready();
    await action('Save as new view');
    const modal = await dialog();
    fireEvent.change(within(modal).getByLabelText('Name'), { target: { value: '  Mine ' } });
    fireEvent.click(within(modal).getByLabelText('Make this my default'));
    submit(modal);
    await waitFor(() =>
      expect(api.createSavedView).toHaveBeenCalledWith('queries', {
        name: 'Mine',
        is_default: true,
        state: { v: 1, filters: { status: 'OPEN' }, hidden_columns: ['risk'] },
      }),
    );
    await waitFor(() => expect(shown()).toBe('Mine'));
    expect(await screen.findByText('View saved')).toBeInTheDocument();
  });

  it('requires a name of at most 80 characters', async () => {
    mount();
    await ready();
    await action('Save as new view');
    const modal = await dialog();
    fireEvent.change(within(modal).getByLabelText('Name'), { target: { value: '   ' } });
    submit(modal);
    expect(await within(modal).findByText('Enter a name')).toBeInTheDocument();
    fireEvent.change(within(modal).getByLabelText('Name'), { target: { value: 'x'.repeat(81) } });
    expect(
      await within(modal).findByText('The name can have at most 80 characters'),
    ).toBeInTheDocument();
    submit(modal);
    await act(async () => undefined);
    expect(api.createSavedView).not.toHaveBeenCalled();
  });

  it('shows the reason of the server for a refused name and keeps the dialog', async () => {
    api.createSavedView.mockRejectedValue(refusal(409, 'You already have a view with this name'));
    mount();
    await ready();
    await action('Save as new view');
    const modal = await dialog();
    fireEvent.change(within(modal).getByLabelText('Name'), { target: { value: 'Failed' } });
    submit(modal);
    expect(await screen.findByText('You already have a view with this name')).toBeInTheDocument();
    expect(within(modal).getByLabelText('Name')).toHaveValue('Failed');
  });

  it('updates a changed view with what the list shows', async () => {
    stored = [view('v-1', 'Failed', { is_default: true })];
    mount();
    await waitFor(() => expect(url()).toBe('?status=FAILED'));
    await waitFor(() => expect(shown()).toBe('Failed'));
    fireEvent.click(screen.getByText('open only'));
    await waitFor(() => expect(shown()).toBe('FailedModified'));
    await action('Update “Failed”');
    await waitFor(() =>
      expect(api.updateSavedView).toHaveBeenCalledWith('v-1', {
        name: 'Failed',
        is_default: true,
        state: { v: 1, filters: { status: 'OPEN' }, hidden_columns: ['risk'] },
      }),
    );
    await waitFor(() => expect(shown()).toBe('Failed'));
  });

  it('renames a view and sets the default without touching the stored state', async () => {
    const state = { v: 2, filters: { status: 'OPEN' }, added_later: [1] };
    stored = [view('v-1', 'Open', { state })];
    mount('?status=OPEN');
    await waitFor(() => expect(shown()).toBe('Open'));
    await action('Rename view');
    const modal = await dialog();
    expect(within(modal).getByLabelText('Name')).toHaveValue('Open');
    expect(within(modal).queryByLabelText('Make this my default')).toBeNull();
    fireEvent.change(within(modal).getByLabelText('Name'), { target: { value: 'Waiting' } });
    submit(modal);
    await waitFor(() => expect(shown()).toBe('Waiting'));
    expect(api.updateSavedView).toHaveBeenLastCalledWith('v-1', {
      name: 'Waiting',
      is_default: false,
      state,
    });

    await action('Set as default');
    await waitFor(() =>
      expect(api.updateSavedView).toHaveBeenLastCalledWith('v-1', {
        name: 'Waiting',
        is_default: true,
        state,
      }),
    );
    fireEvent.click(screen.getByLabelText('View actions'));
    expect(await screen.findByText('Remove default')).toBeInTheDocument();
  });

  it('renames the view the dialog was opened for, even when it is gone by then', async () => {
    api.updateSavedView.mockImplementation(() => {
      stored = [view('v-9', 'Same list')];
      return Promise.reject(refusal(404, 'The saved view was not found.'));
    });
    mount('?status=FAILED');
    act(() => usePreferencesStore.getState().setHiddenColumns('queries', ['risk']));
    await waitFor(() => expect(shown()).toBe('Failed'));
    await action('Rename view');
    const modal = await dialog();
    fireEvent.change(within(modal).getByLabelText('Name'), { target: { value: 'New name' } });
    submit(modal);
    await waitFor(() => expect(shown()).toBe('Same list'));
    submit(modal);
    await waitFor(() => expect(api.updateSavedView).toHaveBeenCalledTimes(2));
    expect(api.updateSavedView.mock.calls.map(([id]) => id as string)).toEqual(['v-1', 'v-1']);
    expect(api.createSavedView).not.toHaveBeenCalled();
  });

  it.each(['Rename view', 'Delete'])('returns the focus to the menu button after "%s"', async (name) => {
    mount('?status=OPEN');
    await waitFor(() => expect(shown()).toBe('Open'));
    await action(name);
    fireEvent.click(within(await dialog()).getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.getByLabelText('View actions')).toHaveFocus());
  });

  it('does not pick a view on Tab, and tells screen readers which one is the default', async () => {
    stored = [view('v-1', 'Failed', { is_default: true })];
    mount('?status=OPEN');
    await ready();
    const select = screen.getByLabelText('Saved views');
    fireEvent.mouseDown(select);
    expect(await screen.findByRole('option', { name: 'Failed, Default' })).toBeInTheDocument();
    fireEvent.keyDown(select, { key: 'Tab', keyCode: 9, which: 9 });
    expect(onApply).not.toHaveBeenCalled();
    expect(url()).toBe('?status=OPEN');
    fireEvent.keyDown(select, { key: 'Enter', keyCode: 13, which: 13 });
    expect(onApply).toHaveBeenCalledTimes(1);
  });

  it('acts on the view that was picked when two show the same list', async () => {
    stored = [view('v-1', 'First'), view('v-2', 'Second')];
    mount();
    await ready();
    await pick('Second');
    await waitFor(() => expect(shown()).toBe('Second'));
    await action('Delete');
    fireEvent.click(within(await dialog()).getByText('Delete'));
    await waitFor(() => expect(api.deleteSavedView.mock.calls[0]![0]).toBe('v-2'));
    // The filters stay, so the other view is now the one in use.
    await waitFor(() => expect(shown()).toBe('First'));
  });

  it('says so when a view cannot be deleted, and reads the views again', async () => {
    api.deleteSavedView.mockRejectedValue(refusal(404, 'There is no such view'));
    mount('?status=OPEN');
    await waitFor(() => expect(shown()).toBe('Open'));
    await action('Delete');
    fireEvent.click(within(await dialog()).getByText('Delete'));
    expect(await screen.findByText('There is no such view')).toBeInTheDocument();
    await waitFor(() => expect(api.listSavedViews).toHaveBeenCalledTimes(2));
  });

  it('offers a retry when the views cannot be loaded, without holding up the list', async () => {
    api.listSavedViews.mockRejectedValueOnce(new Error('down'));
    stored = [view('v-1', 'Failed', { is_default: true })];
    mount();
    expect(await screen.findByText('Your saved views could not be loaded')).toBeInTheDocument();
    expect(screen.getByTestId('ready')).toHaveTextContent('true');
    fireEvent.click(screen.getByText('Retry'));
    await waitFor(() => expect(shown()).toBe('All'));
    // The default came too late: what the user looks at is not replaced.
    expect(url()).toBe('');
  });
});
