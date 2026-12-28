import { Alert } from 'antd';
import { useTranslation } from 'react-i18next';
import type { Datasource } from '@/types/api';

/** Says what a copy starts from and, before anything is saved, what it does not take over. */
export function DuplicateNotice({ source }: { source: Datasource }) {
  const { t } = useTranslation();
  return (
    <Alert
      type="info"
      showIcon
      closable={false}
      className="u-mb-4"
      title={t('datasources.create.duplicate_notice_title', { name: source.name })}
      description={
        <>
          {t('datasources.create.duplicate_notice_body')}{' '}
          <a href={`/datasources/${source.id}/settings`} target="_blank" rel="noopener noreferrer">
            {t('datasources.create.duplicate_notice_link')}
          </a>
        </>
      }
    />
  );
}
