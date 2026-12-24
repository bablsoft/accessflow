import { useState } from 'react';
import { Alert, App, Button, Skeleton, Tooltip } from 'antd';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { TFunction } from 'i18next';
import { useTranslation } from 'react-i18next';
import { Link, useNavigate } from 'react-router-dom';
import { setupProgressKeys } from '@/api/admin';
import {
  applyGovernancePreset,
  governancePresetKeys,
  listGovernancePresets,
} from '@/api/governancePresets';
import { reviewPlanKeys } from '@/api/reviewPlans';
import { routingPolicyKeys } from '@/api/routingPolicies';
import { sqlReviewKeys } from '@/api/sqlReview';
import { GovernancePresetPreview } from '@/components/admin/GovernancePresetPreview';
import { EmptyState } from '@/components/common/EmptyState';
import { PageHeader } from '@/components/common/PageHeader';
import { Page, PageBody, SurfaceCard } from '@/components/layout';
import { useAuthStore } from '@/store/authStore';
import { apiErrorMessage } from '@/utils/apiErrors';
import {
  governancePresetItemKindLabel,
  governancePresetLabel,
  permissionLabel,
} from '@/utils/enumLabels';
import {
  canManageGovernancePresets,
  GOVERNANCE_PRESET_PERMISSIONS,
  hasPermission,
} from '@/utils/permissions';
import { showApiError } from '@/utils/showApiError';
import type {
  GovernancePreset,
  GovernancePresetApplyResult,
  GovernancePresetItem,
  GovernancePresetKey,
} from '@/types/api';

/**
 * The quick-start governance presets (#1436). What each would create or skip is the server's
 * answer: this page never works it out, and applying sends the preset key only.
 */
export function GovernancePresetsPage() {
  const { t } = useTranslation();
  const { message, modal } = App.useApp();
  const queryClient = useQueryClient();
  const user = useAuthStore((s) => s.user);
  const allowed = canManageGovernancePresets(user);
  const [result, setResult] = useState<GovernancePresetApplyResult | null>(null);

  const presetsQuery = useQuery({
    queryKey: governancePresetKeys.list(),
    queryFn: listGovernancePresets,
    enabled: allowed,
    // The preview depends on review plans, policies, rulesets and datasources edited on other
    // pages, so a cached one can be wrong about what would be created.
    staleTime: 0,
  });

  const refreshAll = () => {
    for (const queryKey of [
      governancePresetKeys.all,
      reviewPlanKeys.all,
      routingPolicyKeys.all,
      sqlReviewKeys.all,
      setupProgressKeys.all,
    ]) {
      void queryClient.invalidateQueries({ queryKey });
    }
  };

  const applyMutation = useMutation({
    mutationFn: (key: GovernancePresetKey) => applyGovernancePreset(key),
    onSuccess: (applied) => {
      setResult(applied);
      refreshAll();
    },
    onError: (err) => {
      showApiError(message, err, (e) =>
        apiErrorMessage(e, () => t('admin.governance_presets.apply_error')),
      );
      // A conflict means someone else created one of the objects, so the preview and the lists its
      // links open are out of date.
      refreshAll();
    },
  });

  const hasDatasources = presetsQuery.data?.has_datasources ?? false;
  const canAddDatasource = !hasDatasources && hasPermission(user, 'DATASOURCE_MANAGE');

  const confirmApply = (preset: GovernancePreset) =>
    modal.confirm({
      title: t('admin.governance_presets.confirm_title', {
        name: governancePresetLabel(t, preset.key),
      }),
      content: (
        <>
          <p>{t('admin.governance_presets.confirm_intro')}</p>
          <ul>
            {preset.items
              .filter((item) => item.status === 'WILL_CREATE')
              .map((item) => (
                <li key={item.item_key}>{itemName(t, item)}</li>
              ))}
          </ul>
          <p>{t('admin.governance_presets.confirm_note')}</p>
        </>
      ),
      okText: t('admin.governance_presets.confirm_ok'),
      cancelText: t('common.cancel'),
      // onError reports a failure; closing the dialog then shows the refreshed preview.
      onOk: () =>
        applyMutation.mutateAsync(preset.key).then(
          () => undefined,
          () => undefined,
        ),
    });

  const renderBody = () => {
    if (!allowed) {
      return (
        <EmptyState
          title={t('admin.governance_presets.missing_permissions_title')}
          description={t('admin.governance_presets.missing_permissions', {
            permissions: GOVERNANCE_PRESET_PERMISSIONS.filter((p) => !hasPermission(user, p))
              .map((p) => permissionLabel(t, p))
              .join(', '),
          })}
        />
      );
    }
    // A failed background refetch keeps the data, and must not hide the result of an apply.
    if (presetsQuery.isError && !presetsQuery.data) {
      return (
        <EmptyState
          title={t('admin.governance_presets.load_error')}
          description={apiErrorMessage(presetsQuery.error, () =>
            t('admin.governance_presets.load_error'),
          )}
          action={
            <Button onClick={() => void presetsQuery.refetch()}>{t('common.retry')}</Button>
          }
        />
      );
    }
    if (!presetsQuery.data) return <Skeleton active paragraph={{ rows: 8 }} />;
    return (
      <>
        <p className="muted u-max-w-text">{t('admin.governance_presets.intro')}</p>
        {hasDatasources && (
          <Alert
            type="warning"
            showIcon
            className="u-mb-4"
            title={t('admin.governance_presets.existing_datasources_title')}
            description={t('admin.governance_presets.existing_datasources_warning')}
          />
        )}
        <div className="af-preset-grid">
          {presetsQuery.data.presets.map((preset) => {
            const allSkipped = preset.items.every((item) => item.status === 'SKIPPED');
            const applying = applyMutation.isPending && applyMutation.variables === preset.key;
            return (
              <SurfaceCard
                key={preset.key}
                padded
                title={
                  <h2 className="u-m-0 u-text-lg">{governancePresetLabel(t, preset.key)}</h2>
                }
              >
                <p className="u-mt-0">
                  {t(`admin.governance_presets.presets.${preset.key}.description` as const)}
                </p>
                <p className="u-text-sm u-fg-muted">
                  {t(`admin.governance_presets.presets.${preset.key}.best_for` as const)}
                </p>
                {result?.key === preset.key && (
                  <AppliedPanel result={result} offerDatasource={canAddDatasource} />
                )}
                <GovernancePresetPreview items={preset.items} />
                <Tooltip title={allSkipped ? t('admin.governance_presets.apply_disabled') : null}>
                  {/* A disabled button fires no pointer events, so the wrapper carries the tooltip. */}
                  <span className="u-inline-block u-mt-2">
                    <Button
                      type="primary"
                      disabled={allSkipped || (applyMutation.isPending && !applying)}
                      loading={applying}
                      aria-label={t('admin.governance_presets.apply_aria', {
                        name: governancePresetLabel(t, preset.key),
                      })}
                      onClick={() => confirmApply(preset)}
                    >
                      {t('admin.governance_presets.apply')}
                    </Button>
                  </span>
                </Tooltip>
              </SurfaceCard>
            );
          })}
        </div>
      </>
    );
  };

  return (
    <Page>
      <PageHeader
        docsAnchor="cfg-governance-presets"
        title={t('admin.governance_presets.title')}
        subtitle={t('admin.governance_presets.subtitle')}
      />
      <PageBody>{renderBody()}</PageBody>
    </Page>
  );
}

/** A preset's plan and ruleset share a name, so a list of names alone would show it twice. */
function itemName(t: TFunction, item: Pick<GovernancePresetItem, 'kind' | 'name'>): string {
  return `${item.name} (${governancePresetItemKindLabel(t, item.kind)})`;
}

/** What the apply call reported, which can differ from the preview the admin confirmed. */
function AppliedPanel({
  result,
  offerDatasource,
}: {
  result: GovernancePresetApplyResult;
  offerDatasource: boolean;
}) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const created = result.items.filter((item) => item.status === 'CREATED');
  const skipped = result.items.filter((item) => item.status === 'SKIPPED');
  return (
    <Alert
      type={created.length > 0 ? 'success' : 'info'}
      showIcon
      className="u-mb-3"
      title={
        created.length > 0
          ? t('admin.governance_presets.applied_title', {
              name: governancePresetLabel(t, result.key),
            })
          : t('admin.governance_presets.applied_nothing')
      }
      description={
        <>
          {created.length > 0 && (
            <ul className="u-mt-1 u-mb-2">
              {created.map((item) => (
                <li key={item.item_key}>{itemName(t, item)}</li>
              ))}
            </ul>
          )}
          {created.length > 0 && skipped.length > 0 && (
            <p>
              {t('admin.governance_presets.applied_skipped', {
                skipped: skipped.map((item) => itemName(t, item)).join(', '),
              })}
            </p>
          )}
          <div className="u-flex u-wrap u-gap-3">
            <Link to="/admin/review-plans">{t('nav.review_plans')}</Link>
            <Link to="/admin/routing-policies">{t('nav.routing_policies')}</Link>
            <Link to="/admin/sql-review">{t('nav.sql_review')}</Link>
          </div>
          {offerDatasource && (
            <Button type="primary" className="u-mt-3" onClick={() => navigate('/datasources/new')}>
              {t('admin.governance_presets.applied_add_datasource')}
            </Button>
          )}
        </>
      }
    />
  );
}

export default GovernancePresetsPage;
