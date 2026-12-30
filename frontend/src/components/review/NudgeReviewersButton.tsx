import { useEffect, useState } from 'react';
import { App, Button, Tooltip } from 'antd';
import { BellOutlined } from '@ant-design/icons';
import { useMutation, useQueryClient, type QueryKey } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { apiRequestKeys, nudgeApiRequest } from '@/api/apiRequests';
import { deploymentKeys, nudgeDeploymentRequest } from '@/api/deploymentRequests';
import { nudgeQuery, queryKeys } from '@/api/queries';
import { formatDurationCompact, remainingTtlMs } from '@/utils/accessTtl';
import { apiErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';

/** The tooltip counts down in minutes, so it never needs to be older than one. */
const MAX_TICK_MS = 60_000;

export type NudgeableKind = 'query' | 'api' | 'deployment';

interface NudgeReviewersButtonProps {
  kind: NudgeableKind;
  id: string;
  /** `nudge_available_at` of the detail read: absent unless the viewer may nudge at all. */
  availableAt: string | null | undefined;
  size?: 'small' | 'middle';
  /** Names the request in the accessible name, where a page shows one button per row. */
  requestName?: string;
}

function nudge(kind: NudgeableKind, id: string): Promise<void> {
  switch (kind) {
    case 'query':
      return nudgeQuery(id);
    case 'api':
      return nudgeApiRequest(id);
    case 'deployment':
      return nudgeDeploymentRequest(id);
  }
}

function detailKey(kind: NudgeableKind, id: string): QueryKey {
  switch (kind) {
    case 'query':
      return queryKeys.detail(id);
    case 'api':
      return apiRequestKeys.detail(id);
    case 'deployment':
      return deploymentKeys.detail(id);
  }
}

/** Lets a submitter remind their reviewers (#1455). The server decides who may, and when again. */
export function NudgeReviewersButton({ availableAt, ...props }: NudgeReviewersButtonProps) {
  if (!availableAt) return null;
  // Keyed, so a new cooldown is measured from a fresh clock reading.
  return <NudgeButton key={`${props.id}:${availableAt}`} availableAt={availableAt} {...props} />;
}

function NudgeButton({
  kind,
  id,
  availableAt,
  size,
  requestName,
}: NudgeReviewersButtonProps & { availableAt: string }) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const [now, setNow] = useState(() => Date.now());
  const remaining = remainingTtlMs(availableAt, now) ?? 0;
  const waiting = remaining > 0;

  useEffect(() => {
    if (!waiting) return;
    const timer = setTimeout(() => setNow(Date.now()), Math.min(remaining, MAX_TICK_MS));
    return () => clearTimeout(timer);
  }, [waiting, remaining, now]);

  const mutation = useMutation({
    mutationFn: () => nudge(kind, id),
    onSuccess: () => {
      message.success(t('common.nudge_reviewers_success'));
    },
    onError: (err) =>
      showApiError(message, err, (e) =>
        apiErrorMessage(e, () => t('common.nudge_reviewers_error')),
      ),
    // After a refusal too: a 409 or 429 means this copy of the request is out of date. Returned, so
    // the button stays busy until the new cooldown is here.
    onSettled: () => queryClient.invalidateQueries({ queryKey: detailKey(kind, id) }),
  });

  return (
    <Tooltip
      title={
        waiting
          ? t('common.nudge_reviewers_available_in', { duration: formatDurationCompact(remaining) })
          : null
      }
    >
      {/* A disabled button fires no pointer events, so the wrapper carries the tooltip. */}
      <span className="u-inline-block">
        <Button
          size={size}
          icon={<BellOutlined />}
          disabled={waiting}
          loading={mutation.isPending}
          aria-label={
            requestName ? t('common.nudge_reviewers_aria', { name: requestName }) : undefined
          }
          onClick={() => mutation.mutate()}
        >
          {t('common.nudge_reviewers')}
        </Button>
      </span>
    </Tooltip>
  );
}
