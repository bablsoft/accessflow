import type { ReactNode } from 'react';
import { Alert } from 'antd';
import { CloseCircleOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { TraceIdFooter } from '@/components/common/TraceIdFooter';
import { connectionFailureReasonLabel } from '@/utils/enumLabels';
import type { ConnectionTestFailure } from '@/types/api';

/** Where a driver that cannot be loaded is managed. */
const DRIVER_LINKS = {
  DRIVER: { to: '/admin/connectors', label: 'datasources.create.test_failure_open_connectors' },
  UPLOADED_DRIVER: { to: '/admin/drivers', label: 'datasources.create.test_failure_open_drivers' },
} as const;

interface ConnectionFailureAlertProps {
  failure: ConnectionTestFailure;
  /** A control that helps fix the failure, shown inside the alert. */
  action?: ReactNode;
  onClose?: () => void;
}

/** Why a connection test failed: the cause as the title, the server's sentence as the body. */
export function ConnectionFailureAlert({
  failure,
  action,
  onClose,
}: ConnectionFailureAlertProps) {
  const { t } = useTranslation();
  const link =
    failure.kind === 'DRIVER' || failure.kind === 'UPLOADED_DRIVER'
      ? DRIVER_LINKS[failure.kind]
      : null;
  return (
    <Alert
      type="error"
      showIcon
      icon={<CloseCircleOutlined />}
      closable={onClose ? { onClose, 'aria-label': t('common.close') } : false}
      title={
        failure.reason
          ? connectionFailureReasonLabel(t, failure.reason)
          : t('datasources.create.test_failure')
      }
      description={
        <div className="u-flex u-col u-gap-2">
          {failure.detail && <span>{failure.detail}</span>}
          {failure.traceId && <TraceIdFooter traceId={failure.traceId} />}
          {(action || link) && (
            <div className="u-flex u-wrap u-items-center u-gap-3">
              {action}
              {link && <Link to={link.to}>{t(link.label)}</Link>}
            </div>
          )}
        </div>
      }
    />
  );
}
