import { useId } from 'react';
import { Alert, Button, Select } from 'antd';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { datasourceKeys, listDatasources } from '@/api/datasources';
import { dbTypeLabel } from '@/utils/enumLabels';

// The largest page the API returns; also the list page's query, so the two share a cache entry.
const FIRST_PAGE = { size: 100 };

interface StartFromExistingProps {
  onSelect: (datasourceId: string) => void;
}

/** Starts the wizard from a copy of a datasource the organization already has. */
export function StartFromExisting({ onSelect }: StartFromExistingProps) {
  const { t } = useTranslation();
  const id = useId();
  const query = useQuery({
    queryKey: datasourceKeys.list(FIRST_PAGE),
    queryFn: () => listDatasources(FIRST_PAGE),
  });

  if (!query.data) {
    return query.isError ? (
      <Alert
        type="warning"
        showIcon
        title={t('datasources.list.error')}
        action={
          <Button size="small" onClick={() => void query.refetch()}>
            {t('common.retry')}
          </Button>
        }
      />
    ) : null;
  }
  const { content, total_elements: total } = query.data;
  if (content.length === 0) return null;

  return (
    <div className="u-flex u-col u-gap-2">
      <label htmlFor={id} className="u-fw-600">
        {t('datasources.create.start_from_existing')}
      </label>
      <Select
        id={id}
        className="u-w-full"
        value={null}
        showSearch={{ optionFilterProp: 'label' }}
        placeholder={t('datasources.create.start_from_existing_placeholder')}
        aria-describedby={`${id}-help`}
        options={content.map((ds) => ({
          value: ds.id,
          // A deleted datasource stays in the list as an inactive one.
          label: [
            ds.name,
            dbTypeLabel(t, ds.db_type),
            ...(ds.active ? [] : [t('datasources.list.status_inactive')]),
          ].join(' · '),
        }))}
        onChange={(value: string | null) => {
          if (value) onSelect(value);
        }}
      />
      <div id={`${id}-help`} className="muted u-text-xs">
        {t('datasources.create.start_from_existing_help')}
        {total > content.length && (
          <> {t('datasources.create.start_from_existing_truncated', { count: content.length })}</>
        )}
      </div>
    </div>
  );
}
