import type { ReactNode } from 'react';
import { Button, Skeleton } from 'antd';
import { useTranslation } from 'react-i18next';
import type { LoadFailure } from '@/hooks/useLoadFailure';
import { EmptyState } from './EmptyState';
import { LoadError } from './LoadError';
import './common.css';

export interface ListEmptyProps {
  /** A filter is active, so no rows means "no match" rather than "nothing here yet". */
  filtered?: boolean;
  onClearFilters?: () => void;
  emptyTitle?: string;
  emptyDescription?: string;
  /** The next step. Pass it only for a user who may take it. */
  emptyAction?: ReactNode;
  emptyIcon?: ReactNode;
  size?: 'md' | 'sm';
}

/** A list without rows: "no match" with **Clear filters**, or the list's own empty state. */
export function ListEmpty({
  filtered = false,
  onClearFilters,
  emptyTitle,
  emptyDescription,
  emptyAction,
  emptyIcon,
  size,
}: ListEmptyProps) {
  const { t } = useTranslation();
  if (filtered) {
    return (
      <EmptyState
        size={size}
        title={t('common.no_match_title')}
        description={t('common.no_match_description')}
        action={
          onClearFilters && <Button onClick={onClearFilters}>{t('common.clear_filters')}</Button>
        }
      />
    );
  }
  if (!emptyTitle) return null;
  return (
    <EmptyState
      size={size}
      icon={emptyIcon}
      title={emptyTitle}
      description={emptyDescription}
      action={emptyAction}
    />
  );
}

export interface ListStateProps extends ListEmptyProps {
  loading?: boolean;
  /** Replaces the default skeleton, for a list that is not a table. */
  skeleton?: ReactNode;
  /** From `useLoadFailure`. */
  failure?: LoadFailure | null;
  errorTitle?: string;
  empty: boolean;
  children: ReactNode;
}

/**
 * Decides what a list shows: its rows, a skeleton, "nothing here yet", "no match" or "could not
 * load". A failed read comes first, because reading again without data is `loading` too. Rows
 * already loaded stay below the error, and so does "no match" when a filter hides them; otherwise
 * only the error shows. `DataTable` does this itself: use `ListState` for card grids and other lists.
 */
export function ListState({
  loading = false,
  skeleton,
  failure,
  errorTitle,
  empty,
  children,
  ...emptyProps
}: ListStateProps) {
  const { t } = useTranslation();
  const body = () => {
    if (failure && !(failure.loaded && (!empty || emptyProps.filtered))) return null;
    if (loading) {
      return (
        <div className="af-list-loading" aria-busy="true">
          {skeleton ?? <Skeleton active paragraph={{ rows: 8 }} />}
        </div>
      );
    }
    return empty ? <ListEmpty {...emptyProps} /> : children;
  };
  return (
    <>
      {failure && (
        <div className="af-list-error">
          <LoadError
            title={errorTitle ?? t('common.load_error_title')}
            error={failure.error}
            onRetry={failure.retry}
            retrying={failure.retrying}
            testId="list-load-error"
          />
        </div>
      )}
      {body()}
    </>
  );
}
