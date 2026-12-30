import { describe, expect, it, vi } from 'vitest';
import type { TFunction } from 'i18next';
import { createdSortColumn, onCreatedSort } from './createdSort';

const t = ((key: string) => key) as unknown as TFunction;

describe('createdSortColumn', () => {
  it('shows the order in effect and names the other one', () => {
    expect(createdSortColumn('createdAt,desc', t)).toMatchObject({
      sortOrder: 'descend',
      showSorterTooltip: { title: 'lists.sort.oldest' },
    });
    expect(createdSortColumn('createdAt,asc', t)).toMatchObject({
      sortOrder: 'ascend',
      showSorterTooltip: { title: 'lists.sort.newest' },
    });
  });
});

describe('onCreatedSort', () => {
  const change = (action: 'sort' | 'paginate', sorter: object) => {
    const setSort = vi.fn();
    onCreatedSort(setSort)({}, {}, sorter, { action, currentDataSource: [] });
    return setSort;
  };

  it('reports the order the user picked', () => {
    expect(change('sort', { order: 'ascend' })).toHaveBeenCalledWith('createdAt,asc');
    expect(change('sort', { order: 'descend' })).toHaveBeenCalledWith('createdAt,desc');
  });

  it('ignores paging', () => {
    expect(change('paginate', { order: 'ascend' })).not.toHaveBeenCalled();
    expect(change('sort', [])).not.toHaveBeenCalled();
  });
});
