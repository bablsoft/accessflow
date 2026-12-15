import { useTranslation } from 'react-i18next';
import { Pill } from '@/components/common/Pill';
import type { AttestationItem } from '@/types/api';
import { AttestationConnectorOperations } from './AttestationConnectorOperations';
import { AttestationRowLimitNote } from './AttestationRowLimitNote';

/**
 * The capability chips of a snapshotted grant. Shared by the reviewer worklist and the admin
 * campaign detail page, which carried byte-identical copies before #625 added a column to both.
 * Beneath them, the row limit that actually applies when it differs from the configured one (#1084),
 * or — for an API connector grant — its operation scope and any removed operations (#1328).
 */
export function AttestationCapabilities({ item }: { item: AttestationItem }) {
  const { t } = useTranslation();
  const caps: string[] = [];
  if (item.can_read) caps.push(t('attestation.detail.cap_read'));
  if (item.can_write) caps.push(t('attestation.detail.cap_write'));
  if (item.can_ddl) caps.push(t('attestation.detail.cap_ddl'));
  if (item.can_break_glass) caps.push(t('attestation.detail.cap_break_glass'));
  if (item.can_override_variables) caps.push(t('attestation.detail.cap_override_variables'));
  return (
    <div className="u-flex u-col u-gap-1">
      <span className="u-inline-flex u-wrap u-gap-2">
        {caps.map((c) => (
          <Pill key={c} size="sm">
            {c}
          </Pill>
        ))}
      </span>
      <AttestationRowLimitNote item={item} />
      <AttestationConnectorOperations item={item} />
    </div>
  );
}
