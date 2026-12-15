import { Tooltip } from 'antd';
import { useTranslation } from 'react-i18next';
import { Pill } from '@/components/common/Pill';
import type { AttestationItem } from '@/types/api';

/**
 * The operation scope of a snapshotted API connector grant (#1328): how many operations it allows,
 * and a warning badge for any the governed catalog had already removed when the campaign opened. A
 * removed operation can never be called again, so a grant naming one is stale. Renders nothing for
 * a datasource item.
 */
export function AttestationConnectorOperations({ item }: { item: AttestationItem }) {
  const { t } = useTranslation();
  if (item.connector_id == null) return null;
  const allowed = item.allowed_operations ?? [];
  const removed = item.removed_operations ?? [];

  return (
    <span className="u-inline-flex u-wrap u-items-center u-gap-2">
      {allowed.length === 0 ? (
        <span className="muted u-text-2xs">{t('attestation.operations.all')}</span>
      ) : (
        <Tooltip title={allowed.join(', ')}>
          <span className="muted u-text-2xs" tabIndex={0} data-testid="attestation-allowed-operations">
            {t('attestation.operations.allowed', { count: allowed.length })}
          </span>
        </Tooltip>
      )}
      {removed.length > 0 && (
        <Tooltip title={t('attestation.operations.removed_tooltip', { operations: removed.join(', ') })}>
          <Pill
            size="sm"
            tabIndex={0}
            fg="var(--status-warn)"
            bg="var(--status-warn-bg)"
            border="var(--status-warn-border)"
            data-testid="attestation-removed-operations"
          >
            {t('attestation.operations.removed_badge', { count: removed.length })}
          </Pill>
        </Tooltip>
      )}
    </span>
  );
}
