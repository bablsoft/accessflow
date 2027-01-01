import { Alert } from 'antd';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { StatusPill } from '@/components/common/StatusPill';
import type { ResubmissionSource } from '@/types/api';
import { apiErrorMessage } from '@/utils/apiErrors';
import { reviewDecisionTypeLabel } from '@/utils/enumLabels';
import { latestFeedback } from '@/utils/resubmission';
import { decisionWho, type ApproverDecision } from '@/utils/reviewApprovers';

interface ResubmissionBannerProps {
  source: ResubmissionSource;
  /** Every decision on the original, oldest first. */
  decisions: readonly ApproverDecision[] | null | undefined;
  originalPath: string;
  /** What could not be carried over, if anything. */
  warning?: string;
  onDismiss: () => void;
}

/** Above an editor that was filled in from a declined request: what is being resubmitted, and what to change. */
export function ResubmissionBanner({
  source,
  decisions,
  originalPath,
  warning,
  onDismiss,
}: ResubmissionBannerProps) {
  const { t } = useTranslation();
  const feedback = latestFeedback(decisions);
  const comment = feedback?.comment?.trim();
  return (
    <Alert
      showIcon
      type={warning ? 'warning' : 'info'}
      data-testid="resubmission-banner"
      closable={{ onClose: onDismiss, 'aria-label': t('resubmission.dismiss') }}
      title={
        <span className="u-inline-flex u-items-center u-gap-2 u-wrap">
          {t('resubmission.banner_title')}
          <StatusPill status={source.status} size="sm" />
        </span>
      }
      description={
        <div className="u-flex u-col u-gap-1">
          {feedback && (
            <div>
              <strong>{reviewDecisionTypeLabel(t, feedback.decision)}</strong>
              {` · ${decisionWho(feedback, t)}`}
              {comment && <div className="u-pre-wrap u-break-word">{comment}</div>}
            </div>
          )}
          {warning && <div>{warning}</div>}
          <div>
            {t('resubmission.banner_hint')}{' '}
            {/* A new tab: leaving the editor would drop what has been typed into it. */}
            <Link
              to={originalPath}
              target="_blank"
              rel="noreferrer"
              aria-label={t('resubmission.view_original_aria')}
            >
              {t('resubmission.view_original')}
            </Link>
          </div>
        </div>
      }
    />
  );
}

/** Why `?resubmit=` filled nothing in: the server's reason, or that this request cannot be. */
export function ResubmissionUnavailable({
  error,
  onClose,
}: {
  error?: unknown;
  /** For a page that shows the notice again after it was unmounted. */
  onClose?: () => void;
}) {
  const { t } = useTranslation();
  return (
    <Alert
      showIcon
      closable={{ onClose, 'aria-label': t('common.close') }}
      type="error"
      data-testid="resubmission-unavailable"
      title={t('resubmission.unavailable_title')}
      description={
        error
          ? apiErrorMessage(error, () => t('resubmission.load_failed'))
          : t('resubmission.unavailable_body')
      }
    />
  );
}
