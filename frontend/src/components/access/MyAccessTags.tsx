import { Space, Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import { StatusTag } from '@/components/layout';
import type { MyAccessSource } from '@/types/api';
import { formatDurationCompact, remainingTtlMs } from '@/utils/accessTtl';

/** Read / Write / DDL as tags, in the tones the request page uses. */
export function CapabilityTags({
  access,
}: {
  access: Pick<MyAccessSource, 'can_read' | 'can_write' | 'can_ddl'>;
}) {
  const { t } = useTranslation();
  return (
    <Space size={4} wrap>
      {access.can_read && <Tag>{t('access.request.can_read')}</Tag>}
      {access.can_write && <StatusTag tone="warning">{t('access.request.can_write')}</StatusTag>}
      {access.can_ddl && <StatusTag tone="danger">{t('access.request.can_ddl')}</StatusTag>}
    </Space>
  );
}

/** Time left on a grant; the server omits `expires_at` when the grant never ends. */
export function ExpiryTag({ expiresAt }: { expiresAt?: string }) {
  const { t } = useTranslation();
  const ms = remainingTtlMs(expiresAt);
  if (ms === null) return <span className="muted">{t('myAccess.no_expiry')}</span>;
  if (ms <= 0) return <span className="muted">{t('access.ttl.expired')}</span>;
  return (
    <StatusTag tone="success">
      {t('access.ttl.remaining', { value: formatDurationCompact(ms) })}
    </StatusTag>
  );
}
