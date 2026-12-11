import { useTranslation } from 'react-i18next';
import type { PendingReviewProgress } from '@/types/api';
import { queueApproverNames, queueProgressLabel } from '@/utils/reviewApprovers';

interface ReviewProgressCellProps {
  progress: PendingReviewProgress | null | undefined;
}

/** Approval progress of a review-queue row (#1363): the count, then who has approved so far. */
export function ReviewProgressCell({ progress }: ReviewProgressCellProps) {
  const { t, i18n } = useTranslation();
  if (progress == null) return <span className="muted">—</span>;
  const names = queueApproverNames(progress, t);
  return (
    <div data-testid="review-progress">
      <div className="u-text-xs">{queueProgressLabel(progress, t)}</div>
      {names.length > 0 && (
        <div className="muted u-text-xs" data-testid="review-progress-approvers">
          {t('reviews.progress_approved_by', {
            // Locale-aware separator: "Ann, Dee" in English, "Ann、Dee" in Chinese.
            names: new Intl.ListFormat(i18n.language, { style: 'short', type: 'unit' }).format(names),
          })}
        </div>
      )}
    </div>
  );
}
