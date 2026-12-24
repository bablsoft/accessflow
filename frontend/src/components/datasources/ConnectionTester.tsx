import { useEffect, useRef, useState, type ReactNode } from 'react';
import { Alert, Button, Spin } from 'antd';
import { CheckCircleOutlined, ThunderboltOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { ConnectionTestFailure, ConnectionTestResult, DriverStatus } from '@/types/api';
import { ConnectionFailureAlert } from './ConnectionFailureAlert';

const RESOLVING_DRIVER_DELAY_MS = 800;

interface ConnectionTesterProps {
  driverStatus: DriverStatus;
  pending: boolean;
  result: ConnectionTestResult | null;
  failure: ConnectionTestFailure | null;
  /** A control shown inside the failure alert. */
  action?: ReactNode;
  onRunTest: () => void;
  buttonLabel?: string;
  successLabel?: (latencyMs: number) => string;
}

export function ConnectionTester({
  driverStatus,
  pending,
  result,
  failure,
  action,
  onRunTest,
  buttonLabel,
  successLabel,
}: ConnectionTesterProps) {
  const { t } = useTranslation();
  const [showResolving, setShowResolving] = useState(false);
  const timeoutRef = useRef<number | null>(null);

  useEffect(() => {
    if (pending && driverStatus === 'AVAILABLE') {
      timeoutRef.current = window.setTimeout(() => setShowResolving(true), RESOLVING_DRIVER_DELAY_MS);
    } else {
      setShowResolving(false);
      if (timeoutRef.current != null) {
        window.clearTimeout(timeoutRef.current);
        timeoutRef.current = null;
      }
    }
    return () => {
      if (timeoutRef.current != null) {
        window.clearTimeout(timeoutRef.current);
        timeoutRef.current = null;
      }
    };
  }, [pending, driverStatus]);

  const shownFailure: ConnectionTestFailure | null =
    failure ??
    (result != null && !result.ok
      ? { kind: 'OTHER', reason: null, detail: result.message ?? '', traceId: null }
      : null);

  return (
    <div className="u-flex u-col u-gap-3">
      <div>
        <Button
          type="primary"
          icon={<ThunderboltOutlined />}
          onClick={onRunTest}
          loading={pending}
          disabled={pending}
        >
          {showResolving
            ? t('datasources.create.test_resolving_driver')
            : (buttonLabel ?? t('datasources.create.test_button'))}
        </Button>
      </div>
      {pending && showResolving && (
        <div className="muted u-text-xs u-flex u-gap-2 u-items-center">
          <Spin size="small" />
          {t('datasources.create.test_resolving_driver_hint')}
        </div>
      )}
      {!pending && result?.ok && (
        <Alert
          type="success"
          showIcon
          icon={<CheckCircleOutlined />}
          title={
            successLabel
              ? successLabel(result.latency_ms)
              : t('datasources.create.test_success', { ms: result.latency_ms })
          }
        />
      )}
      {!pending && shownFailure && (
        <ConnectionFailureAlert failure={shownFailure} action={action} />
      )}
    </div>
  );
}
