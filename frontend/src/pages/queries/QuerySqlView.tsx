import { useState } from 'react';
import type { ReactNode } from 'react';
import { Segmented } from 'antd';
import { useTranslation } from 'react-i18next';
import { SqlBlock } from '@/components/common/SqlBlock';
import { SqlDiffView } from '@/components/editor/SqlDiffView';
import type { DbType } from '@/types/api';

type SqlView = 'submitted' | 'effective' | 'diff';

interface QuerySqlViewProps {
  sql: string;
  /** The statement as actually executed (#937); absent when no rewrite occurred. */
  effectiveSql?: string | null;
  dbType?: DbType;
  /** Caps the height of the submitted / effective block, which then scrolls; the diff is never capped. */
  maxHeight?: number;
  /** Rendered under the submitted / effective block — the cap's toggle. Hidden on the diff. */
  footer?: ReactNode;
}

/**
 * The query detail SQL card body. When the snapshot recorded an effective statement (row-security
 * predicates / soft-delete rewrite spliced in, bound values shown as `?`), offers the submitted
 * text, the effective text, and a side-by-side diff of the two.
 */
export function QuerySqlView({
  sql,
  effectiveSql,
  dbType,
  maxHeight,
  footer,
}: QuerySqlViewProps) {
  const { t } = useTranslation();
  const [view, setView] = useState<SqlView>('submitted');
  const blockStyle = maxHeight != null ? { maxHeight } : undefined;

  if (!effectiveSql) {
    return (
      <>
        <SqlBlock sql={sql} style={blockStyle} />
        {footer}
      </>
    );
  }

  return (
    <div data-testid="query-effective-sql">
      <Segmented<SqlView>
        size="small"
        value={view}
        onChange={setView}
        aria-label={t('queries.detail.effective_sql.view_aria')}
        options={[
          { value: 'submitted', label: t('queries.detail.effective_sql.view_submitted') },
          { value: 'effective', label: t('queries.detail.effective_sql.view_effective') },
          { value: 'diff', label: t('queries.detail.effective_sql.view_diff') },
        ]}
      />
      <div className="muted u-text-xs" style={{ margin: '8px 0' }}>
        {t('queries.detail.effective_sql.hint')}
      </div>
      {view === 'submitted' && <SqlBlock sql={sql} style={blockStyle} />}
      {view === 'effective' && <SqlBlock sql={effectiveSql} style={blockStyle} />}
      {view !== 'diff' && footer}
      {view === 'diff' && (
        <SqlDiffView
          oldValue={sql}
          newValue={effectiveSql}
          dbType={dbType}
          height={260}
          oldLabel={t('queries.detail.effective_sql.diff_submitted_label')}
          newLabel={t('queries.detail.effective_sql.diff_effective_label')}
        />
      )}
    </div>
  );
}
