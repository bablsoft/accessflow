import { useMemo } from 'react';
import { Grid } from 'antd';
import type { TableColumnsType } from 'antd';
import { usePreferencesStore } from '@/store/preferencesStore';
import type { ListKey } from '@/types/api';

export interface ColumnOption {
  key: string;
  label: string;
  /** Always shown; the chooser lists it but does not let it go. */
  locked?: boolean;
  /** Dropped at this screen width by the column's `responsive`, whatever the user chose. */
  offScreen?: boolean;
}

const NONE: string[] = [];

/**
 * Splits a table's columns into the ones to show and the entries of its `ColumnChooser`. Every
 * column needs a stable `key` and a text title. A stored key that no column has is ignored, and a
 * locked column shows even when its key is stored.
 */
export function useColumnVisibility<T>(
  list: ListKey,
  columns: TableColumnsType<T>,
  locked: readonly string[],
): { visible: TableColumnsType<T>; options: ColumnOption[] } {
  const hidden = usePreferencesStore((s) => s.listColumns[list] ?? NONE);
  const screens = Grid.useBreakpoint();
  return useMemo(
    () => ({
      visible: columns.filter(
        ({ key }) => locked.includes(String(key)) || !hidden.includes(String(key)),
      ),
      options: columns.map(({ key, title, responsive }) => ({
        key: String(key),
        label: typeof title === 'string' ? title : String(key),
        locked: locked.includes(String(key)),
        ...(responsive && !responsive.some((size) => screens[size]) && { offScreen: true }),
      })),
    }),
    [columns, hidden, locked, screens],
  );
}
