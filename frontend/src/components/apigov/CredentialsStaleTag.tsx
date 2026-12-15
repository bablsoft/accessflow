import { Tooltip } from 'antd';
import { useTranslation } from 'react-i18next';
import { StatusTag } from '@/components/layout';
import { credentialAgeDays } from '@/utils/connectorCredentials';
import { fmtDate } from '@/utils/dateFormat';
import type { ApiConnector } from '@/types/api';

interface CredentialsStaleTagProps {
  connector: Pick<ApiConnector, 'credentials_stale' | 'credentials_rotated_at'>;
}

/** Warning tag shown while a connector's stored secrets are past the max age (#1019). */
export function CredentialsStaleTag({ connector }: CredentialsStaleTagProps) {
  const { t } = useTranslation();
  if (!connector.credentials_stale) return null;
  const rotatedAt = connector.credentials_rotated_at;
  const days = credentialAgeDays(rotatedAt);
  const tip =
    rotatedAt && days !== null
      ? t('apiGov.connectors.credentialFields.staleTooltip', { date: fmtDate(rotatedAt), days })
      : t('apiGov.connectors.credentialFields.staleTooltipUnknown');
  return (
    <Tooltip title={tip}>
      <StatusTag tone="warning" size="sm" withDot aria-label={tip}>
        {t('apiGov.connectors.credentialFields.stale')}
      </StatusTag>
    </Tooltip>
  );
}
