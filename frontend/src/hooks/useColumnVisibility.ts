import { useMemo } from 'react';
import type { TableColumnsType } from 'antd';
import { usePreferencesStore } from '@/store/preferencesStore';
import type { ListKey } from '@/types/api';

export interface ColumnOption {
  key: string;
  label: string;
  /** Always shown; the chooser lists it but does not let it go. */
  locked?: boolean;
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
  return useMemo(
    () => ({
      visible: columns.filter(
        ({ key }) => locked.includes(String(key)) || !hidden.includes(String(key)),
      ),
      options: columns.map(({ key, title }) => ({
        key: String(key),
        label: typeof title === 'string' ? title : String(key),
        locked: locked.includes(String(key)),
      })),
    }),
    [columns, hidden, locked],
  );
}
