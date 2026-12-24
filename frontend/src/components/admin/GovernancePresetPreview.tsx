import { useQuery } from '@tanstack/react-query';
import type { TFunction } from 'i18next';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { getSqlReviewRules, sqlReviewKeys } from '@/api/sqlReview';
import { StatusTag } from '@/components/layout';
import {
  governancePresetItemKindLabel,
  governancePresetItemStatusLabel,
  governancePresetSkipReasonLabel,
  roleLabel,
  routingActionLabel,
  sqlReviewSeverityLabel,
} from '@/utils/enumLabels';
import type { GovernancePresetItem, GovernancePresetReviewPlan } from '@/types/api';
import './governance-presets.css';

interface GovernancePresetPreviewProps {
  items: GovernancePresetItem[];
}

/** Every object of one preset, with the server's own answer on whether applying would create it. */
export function GovernancePresetPreview({ items }: GovernancePresetPreviewProps) {
  const { t } = useTranslation();
  // Names only. While they load, or if they fail to, the stable rule id stands in.
  const rulesQuery = useQuery({ queryKey: sqlReviewKeys.rules(), queryFn: getSqlReviewRules });
  const ruleName = (ruleId: string) =>
    rulesQuery.data?.find((rule) => rule.rule_id === ruleId)?.name ?? ruleId;

  return (
    <ul className="af-preset-items">
      {items.map((item) => {
        const description = t(`admin.governance_presets.items.${item.item_key}.description`, {
          defaultValue: '',
        });
        // The settings are the preset's. On a skipped item they are not in force, so listing them
        // would read as the current configuration.
        const details = item.status === 'SKIPPED' ? [] : detailLines(t, item, ruleName);
        return (
          <li key={item.item_key} className="af-preset-item">
            <div className="af-preset-item-head">
              <span className="u-text-xs u-fg-muted">
                {governancePresetItemKindLabel(t, item.kind)}
              </span>
              <StatusTag tone={item.status === 'SKIPPED' ? 'neutral' : 'success'} size="sm">
                {governancePresetItemStatusLabel(t, item.status)}
              </StatusTag>
            </div>
            <div className="u-fw-500">{item.name}</div>
            {description && <div className="u-text-sm u-fg-muted">{description}</div>}
            {item.status === 'SKIPPED' && (
              <div className="u-text-sm u-mt-1">
                {item.skip_reason && (
                  <>{governancePresetSkipReasonLabel(t, item.skip_reason)} </>
                )}
                <Link to={existingObjectPath(item)}>
                  {t('admin.governance_presets.view_existing')}
                </Link>
              </div>
            )}
            {details.length > 0 && (
              <ul className="af-preset-item-details">
                {details.map((line) => (
                  <li key={line}>{line}</li>
                ))}
              </ul>
            )}
          </li>
        );
      })}
    </ul>
  );
}

function existingObjectPath(item: GovernancePresetItem): string {
  switch (item.kind) {
    case 'REVIEW_PLAN':
      return item.existing_id
        ? `/admin/review-plans?planId=${encodeURIComponent(item.existing_id)}`
        : '/admin/review-plans';
    case 'ROUTING_POLICY':
      return '/admin/routing-policies';
    case 'SQL_REVIEW_RULESET':
      return '/admin/sql-review';
  }
}

function detailLines(
  t: TFunction,
  item: GovernancePresetItem,
  ruleName: (ruleId: string) => string,
): string[] {
  if (item.review_plan) return planLines(t, item.review_plan);
  if (item.routing_policy) {
    return [
      t('admin.governance_presets.detail_action', {
        action: routingActionLabel(t, item.routing_policy.action),
      }),
    ];
  }
  if (item.sql_review_ruleset) {
    return [
      ...item.sql_review_ruleset.rules.map((rule) =>
        t('admin.governance_presets.detail_rule', {
          rule: ruleName(rule.rule_id),
          severity: sqlReviewSeverityLabel(t, rule.severity),
        }),
      ),
      t('admin.governance_presets.detail_other_rules'),
    ];
  }
  return [];
}

function planLines(t: TFunction, plan: GovernancePresetReviewPlan): string[] {
  const lines = [
    plan.requires_human_approval
      ? t('admin.governance_presets.detail_approvals', { approvals: plan.min_approvals_required })
      : t('admin.governance_presets.detail_no_approval'),
  ];
  if (plan.requires_ai_review) lines.push(t('admin.governance_presets.detail_ai_review'));
  if (plan.auto_approve_reads) lines.push(t('admin.review_plans.label_auto_approve_reads'));
  const stages = [...new Set(plan.approvers.map((a) => a.stage))].sort((a, b) => a - b);
  for (const stage of stages) {
    const roles = plan.approvers.filter((a) => a.stage === stage).map((a) => roleLabel(t, a.role));
    lines.push(
      plan.requires_human_approval
        ? t('admin.governance_presets.detail_stage', { stage, roles: roles.join(', ') })
        : // The approvers of a plan that asks for none: something else can still force a review.
          t('admin.governance_presets.detail_fallback_approvers', { roles: roles.join(', ') }),
    );
  }
  lines.push(t('admin.governance_presets.detail_timeout', { hours: plan.approval_timeout_hours }));
  if (plan.escalation_after_hours != null) {
    lines.push(
      t('admin.governance_presets.detail_escalation', { hours: plan.escalation_after_hours }),
    );
  }
  if (plan.nudge_interval_hours != null) {
    lines.push(t('admin.governance_presets.detail_nudge', { hours: plan.nudge_interval_hours }));
  }
  return lines;
}
