import type { TableColumnType, TableProps } from 'antd';
import type { TFunction } from 'i18next';
import type { CreatedSort } from '@/utils/listUrlParams';

type CreatedSortColumn = { sorter: true } & Pick<
  TableColumnType,
  'sortOrder' | 'sortDirections' | 'showSorterTooltip'
>;

/** Column props for a server-side newest/oldest sort. It switches between the two, never to none. */
export function createdSortColumn(sort: CreatedSort, t: TFunction): CreatedSortColumn {
  const newestFirst = sort === 'createdAt,desc';
  return {
    sorter: true,
    sortOrder: newestFirst ? 'descend' : 'ascend',
    sortDirections: ['descend', 'ascend', 'descend'],
    showSorterTooltip: { title: t(newestFirst ? 'lists.sort.oldest' : 'lists.sort.newest') },
  };
}

/** A table `onChange` that reports the sort the user picked and ignores paging. */
export function onCreatedSort<T>(
  setSort: (sort: CreatedSort) => void,
): NonNullable<TableProps<T>['onChange']> {
  return (_pagination, _filters, sorter, { action }) => {
    if (action !== 'sort' || Array.isArray(sorter)) return;
    setSort(sorter.order === 'ascend' ? 'createdAt,asc' : 'createdAt,desc');
  };
}
