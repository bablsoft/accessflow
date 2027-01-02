import { Children, isValidElement, useId, useState, type ReactNode } from 'react';
import { Button, Input } from 'antd';
import type { InputProps } from 'antd';
import { FilterOutlined, SearchOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { useMediaQuery } from '@/hooks/useMediaQuery';
import './layout.css';

interface FilterBarProps {
  children: ReactNode;
  /**
   * How many filters besides the search differ from their default. Passing it folds them behind a
   * **Filters** button on a phone, which shows the number.
   */
  activeCount?: number;
}

/** The filter row under a page header. Filters wrap; `FilterBar.Count` sits at the far end. */
export function FilterBar({ children, activeCount }: FilterBarProps) {
  return (
    <div className="af-filter-bar" role="search">
      {activeCount === undefined ? (
        children
      ) : (
        <FoldableFilters activeCount={activeCount}>{children}</FoldableFilters>
      )}
    </div>
  );
}

/** `FilterInput` is told by its prop: importing it here would be circular. */
const isSearch = (child: ReactNode) =>
  isValidElement<{ search?: boolean }>(child) &&
  (child.type === FilterBarSearch || child.props.search === true);
const isCount = (child: ReactNode) => isValidElement(child) && child.type === FilterBarCount;

/**
 * One flat, keyed list at every width: turning the phone only reorders and hides the items, so a
 * saved view being changed or a text not committed yet survives it.
 */
function FoldableFilters({ children, activeCount }: Required<FilterBarProps>) {
  const { t } = useTranslation();
  const phone = useMediaQuery('(max-width: 720px)');
  const [open, setOpen] = useState(false);
  const id = useId();
  const items = Children.toArray(children).map((child, index) => ({
    child,
    id: `${id}${index}`,
    key: isValidElement(child) ? child.key : index,
    folds: !isSearch(child) && !isCount(child),
  }));
  const row = (item: (typeof items)[number]) => (
    <div
      key={item.key}
      id={item.id}
      className={item.folds ? 'af-filter-bar-item af-filter-bar-item--folds' : 'af-filter-bar-item'}
      hidden={phone && item.folds && !open}
    >
      {item.child}
    </div>
  );
  if (!phone) return <>{items.map(row)}</>;

  const folding = items.filter((item) => item.folds);
  return (
    <>
      {[
        ...items.filter((item) => isSearch(item.child)).map(row),
        <Button
          key="toggle"
          icon={<FilterOutlined aria-hidden />}
          aria-expanded={open}
          aria-controls={folding.map((item) => item.id).join(' ')}
          onClick={() => setOpen((shown) => !shown)}
        >
          {activeCount > 0
            ? t('common.filters_active', { count: activeCount })
            : t('common.filters')}
        </Button>,
        ...items.filter((item) => isCount(item.child)).map(row),
        ...folding.map(row),
      ]}
    </>
  );
}

function FilterBarSearch(props: InputProps) {
  return (
    <Input
      allowClear
      prefix={<SearchOutlined aria-hidden />}
      {...props}
      className={['af-filter-bar-search', props.className].filter(Boolean).join(' ')}
    />
  );
}

function FilterBarCount({ children }: { children: ReactNode }) {
  return (
    <span className="af-filter-bar-count" aria-live="polite">
      {children}
    </span>
  );
}

FilterBar.Search = FilterBarSearch;
FilterBar.Count = FilterBarCount;
