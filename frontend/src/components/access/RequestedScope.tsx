import { Button, Space, Tag } from 'antd';
import { useId, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { StatusTag } from '@/components/layout';

const VISIBLE_NAMES = 3;
/** Table names are long and unbroken; let them wrap instead of spilling into the next column. */
const WRAPPING_TAG = { whiteSpace: 'normal', overflowWrap: 'anywhere' } as const;

export function ScopeList({ label, names }: { label: string; names: string[] }) {
  const { t } = useTranslation();
  const listId = useId();
  const [expanded, setExpanded] = useState(false);
  const hidden = names.length - VISIBLE_NAMES;

  return (
    <div>
      <div className="muted u-text-xs">{label}</div>
      <Space id={listId} size={4} wrap>
        {(expanded ? names : names.slice(0, VISIBLE_NAMES)).map((name, index) => (
          <Tag key={`${index}-${name}`} className="mono" style={WRAPPING_TAG}>
            {name}
          </Tag>
        ))}
        {hidden > 0 && (
          <Button
            key="toggle"
            type="link"
            size="small"
            aria-expanded={expanded}
            aria-controls={listId}
            onClick={() => setExpanded((open) => !open)}
          >
            {expanded ? t('access.queue.scope_less') : t('access.queue.scope_more', { count: hidden })}
          </Button>
        )}
      </Space>
    </div>
  );
}

/**
 * The table scope a datasource request asks for. The two allow-lists add up: every table in a
 * listed schema, plus every listed table. Only when both are empty is the whole database asked for.
 */
export function RequestedScope({
  schemas,
  tables,
}: {
  schemas: string[] | null | undefined;
  tables: string[] | null | undefined;
}) {
  const { t } = useTranslation();
  const schemaNames = schemas ?? [];
  const tableNames = tables ?? [];

  if (schemaNames.length === 0 && tableNames.length === 0) {
    return <StatusTag tone="warning">{t('access.queue.scope_all')}</StatusTag>;
  }

  return (
    <Space orientation="vertical" size={4}>
      {schemaNames.length > 0 && (
        <ScopeList label={t('access.queue.scope_schemas')} names={schemaNames} />
      )}
      {tableNames.length > 0 && (
        <ScopeList label={t('access.queue.scope_tables')} names={tableNames} />
      )}
    </Space>
  );
}
