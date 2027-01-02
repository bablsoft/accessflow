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
  const phone = useMediaQuery('(max-width: 720px)');
  return (
    <div className="af-filter-bar" role="search">
      {phone && activeCount !== undefined ? (
        <FoldedFilters activeCount={activeCount}>{children}</FoldedFilters>
      ) : (
        children
      )}
    </div>
  );
}

/** `FilterInput` is told by its prop: importing it here would be circular. */
const isSearch = (child: ReactNode) =>
  isValidElement<{ search?: boolean }>(child) &&
  (child.type === FilterBarSearch || child.props.search === true);
const isCount = (child: ReactNode) => isValidElement(child) && child.type === FilterBarCount;

function FoldedFilters({ children, activeCount }: Required<FilterBarProps>) {
  const { t } = useTranslation();
  const [open, setOpen] = useState(false);
  const regionId = useId();
  const items = Children.toArray(children);

  return (
    <>
      {items.filter(isSearch)}
      <Button
        icon={<FilterOutlined aria-hidden />}
        aria-expanded={open}
        aria-controls={regionId}
        onClick={() => setOpen((shown) => !shown)}
      >
        {activeCount > 0 ? t('common.filters_active', { count: activeCount }) : t('common.filters')}
      </Button>
      {items.filter(isCount)}
      {/* Stays mounted, so `aria-controls` has a target and no filter loses what is typed in it. */}
      <div id={regionId} className="af-filter-bar-more" hidden={!open}>
        {items.filter((child) => !isSearch(child) && !isCount(child))}
      </div>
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
