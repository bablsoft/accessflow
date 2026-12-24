import { useState } from 'react';
import { Alert, Button, Radio, Skeleton } from 'antd';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { setupProgressKeys } from '@/api/admin';
import {
  applyGovernancePreset,
  governancePresetKeys,
  listGovernancePresets,
} from '@/api/governancePresets';
import { GovernancePresetPreview } from '@/components/admin/GovernancePresetPreview';
import { apiErrorTraceId, setupErrorMessage } from '@/utils/apiErrors';
import { governancePresetLabel } from '@/utils/enumLabels';
import type { GovernancePresetKey } from '@/types/api';

interface SetupPresetStepProps {
  /** Moves the wizard on, after an apply or a skip. */
  onDone: () => void;
  /** Feeds the wizard's shared error banner; `null` clears it. */
  onError: (error: { message: string; traceId?: string } | null) => void;
}

/** The wizard's optional governance preset choice (#1437). A failure here never blocks setup. */
export function SetupPresetStep({ onDone, onError }: SetupPresetStepProps) {
  const { t } = useTranslation();
  const queryClient = useQueryClient();
  const [selected, setSelected] = useState<GovernancePresetKey | null>(null);

  const presetsQuery = useQuery({
    queryKey: governancePresetKeys.list(),
    queryFn: listGovernancePresets,
  });

  const applyMutation = useMutation({
    mutationFn: (key: GovernancePresetKey) => applyGovernancePreset(key),
    onMutate: () => onError(null),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: setupProgressKeys.all });
      onDone();
    },
    onError: (err) => onError({ message: setupErrorMessage(err), traceId: apiErrorTraceId(err) }),
    // Also after a failure: a lost response may still have created the objects.
    onSettled: () => void queryClient.invalidateQueries({ queryKey: governancePresetKeys.all }),
  });

  const applying = applyMutation.isPending;

  const skip = () => {
    onError(null);
    onDone();
  };

  return (
    <div>
      {presetsQuery.data ? (
        <Radio.Group
          className="af-preset-choices"
          aria-label={t('auth.setup.preset.title')}
          value={selected}
          disabled={applying}
          onChange={(e) => setSelected(e.target.value as GovernancePresetKey)}
        >
          {presetsQuery.data.presets.map((preset) => (
            <div key={preset.key} className="af-preset-choice">
              <Radio value={preset.key}>
                <span className="u-fw-500">{governancePresetLabel(t, preset.key)}</span>
                <span className="af-preset-choice-description">
                  {t(`admin.governance_presets.presets.${preset.key}.description` as const)}
                </span>
              </Radio>
              {/* Outside the radio: the preview can hold links, which a label must not. */}
              {selected === preset.key && <GovernancePresetPreview items={preset.items} />}
            </div>
          ))}
        </Radio.Group>
      ) : presetsQuery.isError ? (
        <Alert
          type="error"
          showIcon
          title={t('admin.governance_presets.load_error')}
          description={setupErrorMessage(presetsQuery.error)}
          action={
            <Button size="small" onClick={() => void presetsQuery.refetch()}>
              {t('common.retry')}
            </Button>
          }
        />
      ) : (
        <Skeleton active paragraph={{ rows: 6 }} />
      )}

      <p className="u-text-sm u-fg-muted">{t('auth.setup.preset.ai_note')}</p>
      <p className="u-text-sm u-fg-muted">{t('auth.setup.preset.later_hint')}</p>

      <div className="u-flex u-gap-2 u-mt-5">
        <Button block onClick={skip} disabled={applying}>
          {t('auth.setup.preset.skip')}
        </Button>
        <Button
          type="primary"
          block
          disabled={!selected}
          loading={applying}
          onClick={() => selected && applyMutation.mutate(selected)}
        >
          {t('auth.setup.preset.apply')}
        </Button>
      </div>
    </div>
  );
}
