import { Tag, Tooltip } from 'antd';
import { CheckCircleOutlined, MinusCircleOutlined } from '@ant-design/icons';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { DataTable, StatusTag } from '@/components/layout';
import { LoadError } from '@/components/common/LoadError';
import { useLoadFailure } from '@/hooks/useLoadFailure';
import { dataClassificationKeys, getDerivationPreview } from '@/api/dataClassifications';
import {
  dataClassificationLabel,
  maskingStrategyLabel,
} from '@/utils/enumLabels';
import type {
  ClassificationMaskingSuggestion,
  DataClassification,
  MaskingStrategy,
} from '@/types/api';

/**
 * Read-only summary of the stricter handling a datasource's classification tags imply: the
 * aggregated review posture (suggested, never auto-applied to the shared review plan) and the
 * per-column masking suggestions with an applied / not-applied indicator.
 */
export function ClassificationDerivationPanel({ dsId }: { dsId: string }) {
  const { t } = useTranslation();

  const derivationQuery = useQuery({
    queryKey: dataClassificationKeys.derivation(dsId),
    queryFn: () => getDerivationPreview(dsId),
  });

  const failure = useLoadFailure(derivationQuery);
  const derivation = derivationQuery.data;
  const drivenBy = derivation?.suggested_review_posture.driven_by ?? [];
  if (failure && drivenBy.length === 0) {
    return (
      <div className="u-mt-6">
        <LoadError
          title={t('datasources.settings.classification.derivation_load_error')}
          error={failure.error}
          onRetry={failure.retry}
          retrying={failure.retrying}
          testId="derivation-load-error"
        />
      </div>
    );
  }
  if (!derivationQuery.isPending && drivenBy.length === 0) {
    return null;
  }

  const posture = derivation?.suggested_review_posture;

  return (
    <div
      className="u-mt-6 u-bg-sunken u-rounded-md u-py-4 u-px-4"
    >
      <div className="u-fw-600 u-mb-1">
        {t('datasources.settings.classification.derivation_title')}
      </div>
      <div className="muted u-text-xs u-mb-3 u-max-w-text">
        {t('datasources.settings.classification.derivation_description')}
      </div>

      {posture && (
        <div className="u-mb-4">
          <div className="muted u-text-2xs u-mb-2">
            {t('datasources.settings.classification.review_posture_label')}
          </div>
          <div className="u-flex u-wrap u-gap-2 u-items-center">
            <PostureFlag on={posture.requires_ai_review} label={t('datasources.settings.classification.posture_ai_review')} />
            <PostureFlag on={posture.requires_human_approval} label={t('datasources.settings.classification.posture_human_approval')} />
            <Tag>
              {t('datasources.settings.classification.posture_min_approvals', {
                count: posture.min_approvals,
              })}
            </Tag>
            <span className="muted u-text-2xs">
              {t('datasources.settings.classification.driven_by')}:
            </span>
            {drivenBy.map((c: DataClassification) => (
              <StatusTag tone="danger" key={c}>
                {dataClassificationLabel(t, c)}
              </StatusTag>
            ))}
          </div>
        </div>
      )}

      <div className="muted u-text-2xs u-mb-2">
        {t('datasources.settings.classification.masking_suggestions_label')}
      </div>
      <DataTable<ClassificationMaskingSuggestion>
        rowKey={(r) => `${r.column_ref}:${r.classification}`}
        size="small"
        skeleton={derivationQuery.isPending}
        failure={failure}
        errorTitle={t('datasources.settings.classification.derivation_load_error')}
        dataSource={derivation?.masking_suggestions ?? []}
        pagination={false}
        emptyTitle={t('datasources.settings.classification.no_masking_suggestions')}
        columns={[
          {
            title: t('datasources.settings.classification.col_column'),
            dataIndex: 'column_ref',
            render: (v: string) => <span className="mono u-text-xs">{v}</span>,
          },
          {
            title: t('datasources.settings.classification.col_classification'),
            dataIndex: 'classification',
            width: 130,
            render: (v: DataClassification) => <Tag>{dataClassificationLabel(t, v)}</Tag>,
          },
          {
            title: t('datasources.settings.classification.col_strategy'),
            dataIndex: 'suggested_strategy',
            width: 160,
            render: (v: MaskingStrategy) => <Tag>{maskingStrategyLabel(t, v)}</Tag>,
          },
          {
            title: t('datasources.settings.classification.col_applied'),
            dataIndex: 'already_applied',
            width: 100,
            align: 'center',
            render: (applied: boolean) => {
              const label = applied
                ? t('datasources.settings.classification.applied')
                : t('datasources.settings.classification.not_applied');
              return (
                <Tooltip title={label}>
                  {applied ? (
                    <CheckCircleOutlined aria-label={label} className="u-fg-success" />
                  ) : (
                    <MinusCircleOutlined aria-label={label} className="muted" />
                  )}
                </Tooltip>
              );
            },
          },
        ]}
      />
    </div>
  );
}

function PostureFlag({ on, label }: { on: boolean; label: string }) {
  return (
    <Tag
      icon={on ? <CheckCircleOutlined /> : <MinusCircleOutlined />}
      color={on ? 'green' : 'default'}
    >
      {label}
    </Tag>
  );
}
