import { useTranslation } from 'react-i18next';
import { Pill } from '@/components/common/Pill';
import type { AttestationItem } from '@/types/api';

/** The datasource or API connector (#1328) whose grant an attestation item reviews. */
export function AttestationResourceCell({ item }: { item: AttestationItem }) {
  const { t } = useTranslation();
  if (item.connector_id != null) {
    return (
      <span className="u-inline-flex u-items-center u-gap-2">
        <span className="mono u-text-xs">{item.connector_name ?? item.connector_id}</span>
        <Pill size="sm">{t('attestation.resource.connector_tag')}</Pill>
      </span>
    );
  }
  return <span className="mono u-text-xs">{item.datasource_name ?? '—'}</span>;
}
