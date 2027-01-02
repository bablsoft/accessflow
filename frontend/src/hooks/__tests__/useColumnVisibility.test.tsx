import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, renderHook } from '@testing-library/react';
import type { TableColumnsType } from 'antd';
import { matchMediaAt } from '@/mocks/matchMedia';
import { usePreferencesStore } from '@/store/preferencesStore';
import { useColumnVisibility } from '../useColumnVisibility';

const COLUMNS: TableColumnsType<object> = [
  { key: 'id', title: 'ID' },
  { key: 'risk', title: 'Risk' },
  { key: 'created_at', title: () => 'Created' },
];
const LOCKED = ['id'];

const setup = () => renderHook(() => useColumnVisibility('queries', COLUMNS, LOCKED));
const keys = (columns: TableColumnsType<object>) => columns.map(({ key }) => key);

describe('useColumnVisibility', () => {
  beforeEach(() => usePreferencesStore.setState({ listColumns: {} }));

  it('shows every column by default and describes them for the chooser', () => {
    const { result } = setup();
    expect(keys(result.current.visible)).toEqual(['id', 'risk', 'created_at']);
    expect(result.current.options).toEqual([
      { key: 'id', label: 'ID', locked: true },
      { key: 'risk', label: 'Risk', locked: false },
      { key: 'created_at', label: 'created_at', locked: false },
    ]);
  });

  it('leaves out the hidden columns of its own list', () => {
    const { result } = setup();
    act(() => usePreferencesStore.getState().setHiddenColumns('audit_log', ['created_at']));
    act(() => usePreferencesStore.getState().setHiddenColumns('queries', ['risk']));
    expect(keys(result.current.visible)).toEqual(['id', 'created_at']);
  });

  it('shows a locked column whose key is stored, and ignores an unknown key', () => {
    usePreferencesStore.setState({ listColumns: { queries: ['id', 'fromTheFuture'] } });
    expect(keys(setup().result.current.visible)).toEqual(['id', 'risk', 'created_at']);
  });

  it('marks the columns a small screen drops, and only there', () => {
    const columns: TableColumnsType<object> = [
      { key: 'id', title: 'ID' },
      { key: 'risk', title: 'Risk', responsive: ['md'] },
    ];
    const offScreen = () =>
      renderHook(() => useColumnVisibility('queries', columns, LOCKED))
        .result.current.options.filter((option) => option.offScreen)
        .map(({ key }) => key);
    expect(offScreen()).toEqual([]);
    const media = vi.spyOn(window, 'matchMedia').mockImplementation(matchMediaAt(375));
    expect(offScreen()).toEqual(['risk']);
    media.mockRestore();
  });
});
