import type { ReactNode } from 'react';
import { Alert } from 'antd';
import { CloseCircleOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { TraceIdFooter } from '@/components/common/TraceIdFooter';
import { connectionFailureReasonLabel } from '@/utils/enumLabels';
import type { ConnectionTestFailure } from '@/types/api';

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
          {(action || failure.kind === 'DRIVER') && (
            <div className="u-flex u-wrap u-items-center u-gap-3">
              {action}
              {failure.kind === 'DRIVER' && (
                <Link to="/admin/connectors">
                  {t('datasources.create.test_failure_open_connectors')}
                </Link>
              )}
            </div>
          )}
        </div>
      }
    />
  );
}
