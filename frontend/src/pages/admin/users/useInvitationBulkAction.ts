import { useState } from 'react';
import { App } from 'antd';
import axios from 'axios';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { bulkInvitationAction, invitationKeys } from '@/api/admin';
import { apiErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import type { BulkInvitationAction, UserInvitation } from '@/types/api';

export interface BulkInvitationOutcome {
  summary: string;
  failures: { id: string; email: string; error: string }[];
}

interface BulkRun {
  action: BulkInvitationAction;
  targets: UserInvitation[];
}

/** The server may have finished the batch although its answer did not arrive. */
export const isUncertain = (err: unknown) =>
  axios.isAxiosError(err) && (err.response?.status ?? 500) >= 500;

/**
 * Resends or revokes several invitations (#1493). Held by the page and not by the tab, which is
 * unmounted while the other one is open: a running batch must stay locked, because a second resend
 * breaks the links of the first, and its failures must still be there on return.
 */
export function useInvitationBulkAction() {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const queryClient = useQueryClient();
  const [outcome, setOutcome] = useState<BulkInvitationOutcome | null>(null);

  const mutation = useMutation({
    mutationFn: ({ action, targets }: BulkRun) =>
      bulkInvitationAction({ invitation_ids: targets.map((row) => row.id), action }),
    onMutate: () => setOutcome(null),
    onSuccess: (results, { action, targets }) => {
      const failures = results
        .filter((result) => result.status !== 'SUCCESS')
        .map((result) => ({
          id: result.invitation_id,
          email: targets.find((row) => row.id === result.invitation_id)?.email ?? '',
          error: result.error ?? t('errors.admin_generic'),
        }));
      const done = results.length - failures.length;
      if (failures.length === 0) {
        message.success(
          t(
            action === 'RESEND'
              ? 'admin.users.invitations.bulk_resent'
              : 'admin.users.invitations.bulk_revoked',
            { count: done },
          ),
        );
        return;
      }
      const summary = t(
        action === 'RESEND'
          ? 'admin.users.invitations.bulk_resend_summary'
          : 'admin.users.invitations.bulk_revoke_summary',
        { done, failed: failures.length },
      );
      setOutcome({ summary, failures });
      // The admin may be on the other tab or another page by now.
      message.warning(summary);
    },
    onError: (err, { action }) => {
      if (action === 'RESEND' && isUncertain(err)) {
        message.warning(t('admin.users.invitations.bulk_resend_uncertain'));
        return;
      }
      showApiError(message, err, (e) => apiErrorMessage(e, () => t('errors.admin_generic')));
    },
    onSettled: () => void queryClient.invalidateQueries({ queryKey: invitationKeys.all }),
  });

  return {
    pendingAction: mutation.isPending ? mutation.variables.action : null,
    outcome,
    dismiss: () => setOutcome(null),
    /** Resolves to the ids worth keeping selected. Never rejects: the failure is already shown. */
    run: async (action: BulkInvitationAction, targets: UserInvitation[]): Promise<string[]> => {
      try {
        const results = await mutation.mutateAsync({ action, targets });
        return results.filter((r) => r.status !== 'SUCCESS').map((r) => r.invitation_id);
      } catch (err) {
        // Repeating a resend that did go through would break the links it sent.
        return action === 'RESEND' && isUncertain(err) ? [] : targets.map((row) => row.id);
      }
    },
  };
}

export type InvitationBulkAction = ReturnType<typeof useInvitationBulkAction>;
