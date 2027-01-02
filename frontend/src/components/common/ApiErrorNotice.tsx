import { useEffect, useState } from 'react';
import { Alert, Button } from 'antd';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { useGovernanceDomains } from '@/hooks/useGovernanceDomains';
import { apiErrorMessage, apiErrorTraceId, datasourceAccessDenial } from '@/utils/apiErrors';
import { errorNextSteps } from '@/utils/errorNextSteps';
import { TraceIdFooter } from './TraceIdFooter';

interface ApiErrorNoticeProps {
  error: unknown;
  /** Shown when the server sent no text of its own. */
  fallback: string;
  /** When it failed (epoch ms), for a notice that can be unmounted while a wait is running. */
  failedAt?: number;
  /** Sends the same request again. Without it the notice offers no Retry. */
  onRetry?: () => void;
  onDismiss: () => void;
  testId?: string;
}

/** Whole seconds until `deadline`, counting down to 0. */
function useSecondsUntil(deadline: number): number {
  const [now, setNow] = useState(() => Date.now());
  const seconds = Math.max(0, Math.ceil((deadline - now) / 1000));
  const waiting = seconds > 0;
  useEffect(() => {
    if (!waiting) return;
    const id = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(id);
  }, [waiting, deadline]);
  return seconds;
}

/**
 * A failed request the user has to act on: what the server said, and the next step when there is
 * one. It stays until it is dismissed or the host takes it away because the input changed. For a
 * row action, a toast (`showApiError`) is enough.
 */
export function ApiErrorNotice({
  error,
  fallback,
  failedAt,
  onRetry,
  onDismiss,
  testId = 'api-error-notice',
}: ApiErrorNoticeProps) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { accessRequests } = useGovernanceDomains();
  const [shownAt] = useState(() => Date.now());
  const steps = errorNextSteps(error, { accessRequests });
  const requestAccess = steps.find((step) => step.key === 'request_access');
  const retry = steps.find((step) => step.key === 'retry');
  const secondsLeft = useSecondsUntil((failedAt ?? shownAt) + (retry?.waitSeconds ?? 0) * 1000);

  const denial = datasourceAccessDenial(error);
  const askAdmin = () => {
    if (!denial || requestAccess) return null;
    return denial.requestable
      ? t('editor.access_denied_ask_admin_for_access')
      : t('editor.access_denied_ask_admin');
  };
  const hint = askAdmin();
  const traceId = apiErrorTraceId(error);
  const canRetry = !!retry && !!onRetry;

  return (
    <Alert
      type="error"
      showIcon
      role="alert"
      data-testid={testId}
      closable={{ onClose: onDismiss, 'aria-label': t('common.close') }}
      title={apiErrorMessage(error, () => fallback)}
      description={
        (hint || traceId || requestAccess || canRetry || secondsLeft > 0) && (
          <div className="u-flex u-col u-items-start u-gap-2">
            {hint && <span>{hint}</span>}
            {/* Off: inside an alert, every tick would be read out. */}
            {secondsLeft > 0 && (
              <span aria-live="off">{t('errors.retry_in', { seconds: secondsLeft })}</span>
            )}
            {requestAccess && (
              <Button size="small" onClick={() => navigate(requestAccess.to)}>
                {t('editor.request_access')}
              </Button>
            )}
            {canRetry && (
              <Button size="small" disabled={secondsLeft > 0} onClick={onRetry}>
                {t('common.retry')}
              </Button>
            )}
            {traceId && <TraceIdFooter traceId={traceId} />}
          </div>
        )
      }
    />
  );
}
