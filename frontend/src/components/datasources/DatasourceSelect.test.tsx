import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import type { Datasource } from '@/types/api';
import '@/i18n';

const shortcuts = vi.hoisted(() => ({
  ready: true,
  favorites: [] as string[],
  recent: [] as string[],
  isFavorite: (id: string): boolean => shortcuts.favorites.includes(id),
  toggleFavorite: vi.fn(),
  recordUse: vi.fn(),
}));
vi.mock('@/hooks/useDatasourceShortcuts', () => ({ useDatasourceShortcuts: () => shortcuts }));

const { DatasourceSelect } = await import('./DatasourceSelect');

const ds = (id: string, name: string) => ({ id, name }) as Datasource;
const datasources = [ds('z', 'zebra'), ds('o', 'orders'), ds('l', 'ledger')];

const onChange = vi.fn();
const open = (value: string | undefined = 'z') => {
  render(
    <DatasourceSelect
      aria-label="Datasource"
      placeholder="Pick one"
      value={value}
      onChange={onChange}
      datasources={datasources}
    />,
  );
  const combobox = screen.getByRole('combobox', { name: 'Datasource' });
  fireEvent.mouseDown(combobox);
  return combobox;
};
/** Group headers and options, top to bottom. */
const listed = () =>
  [...document.querySelectorAll('.ant-select-item')].map((item) => item.textContent);

describe('DatasourceSelect (#1499)', () => {
  beforeEach(() => {
    Object.assign(shortcuts, { ready: true, favorites: [], recent: [] });
    shortcuts.toggleFavorite.mockReset();
    onChange.mockReset();
  });

  it('is the plain list, in the order given, without shortcuts', () => {
    open();
    expect(listed()).toEqual(['zebra', 'orders', 'ledger']);
    expect(document.querySelector('.ant-select-item-group')).toBeNull();
  });

  it('groups favourites, recents and the rest, each datasource once', () => {
    Object.assign(shortcuts, { favorites: ['o'], recent: ['o', 'z', 'gone'] });
    open();
    expect(listed()).toEqual([
      'Favourites', 'orders', 'Recent', 'zebra', 'All datasources', 'ledger',
    ]);
    fireEvent.click(screen.getByText('ledger'));
    expect(onChange.mock.calls[0]![0]).toBe('l');
  });

  it('leaves out an empty group', () => {
    Object.assign(shortcuts, { recent: ['l'] });
    open();
    expect(listed()).toEqual(['Recent', 'ledger', 'All datasources', 'orders', 'zebra']);
  });

  it('stays flat when every stored id is unknown', () => {
    Object.assign(shortcuts, { favorites: ['gone'] });
    open();
    expect(listed()).toEqual(['zebra', 'orders', 'ledger']);
  });

  it.each([[[] as string[]], [['o']]])('filters by name with favourites %j', (favorites) => {
    Object.assign(shortcuts, { favorites });
    fireEvent.change(open(), { target: { value: 'LEDG' } });
    expect(listed().filter((text) => text !== 'All datasources')).toEqual(['ledger']);
  });

  it('does not match the name of a group', () => {
    Object.assign(shortcuts, { recent: ['z', 'l'] });
    fireEvent.change(open(), { target: { value: 'rec' } });
    expect(listed()).toEqual([]);
  });

  it('offers a star for the selected datasource, after the picker', () => {
    Object.assign(shortcuts, { favorites: ['z'] });
    const combobox = open();
    const star = screen.getByRole('button', { name: 'Remove zebra from favourites', pressed: true });
    expect(combobox.compareDocumentPosition(star)).toBe(Node.DOCUMENT_POSITION_FOLLOWING);
    fireEvent.click(star);
    expect(shortcuts.toggleFavorite).toHaveBeenCalledExactlyOnceWith('z');
  });

  it('offers no star while the preferences are not known', () => {
    shortcuts.ready = false;
    open();
    expect(screen.queryByTestId('datasource-favorite-toggle')).toBeNull();
    expect(listed()).toEqual(['zebra', 'orders', 'ledger']);
  });

  it('offers no star without a selection', () => {
    render(
      <DatasourceSelect placeholder="Pick one" value={undefined} onChange={onChange} datasources={datasources} />,
    );
    expect(screen.getByText('Pick one')).toBeInTheDocument();
    expect(screen.queryByTestId('datasource-favorite-toggle')).toBeNull();
  });
});
